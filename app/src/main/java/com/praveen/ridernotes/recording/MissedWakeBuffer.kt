package com.praveen.ridernotes.recording

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Independent, memory-only history for an explicit missed-wake report. Times
 * are elapsed milliseconds at the end of each 16 kHz mono read. */
internal class MissedWakeBuffer {
    private val ring = ShortArray(80_000)
    private var next = 0
    private var used = 0
    private var lastMs = -1L
    private var missingSamples = 0L

    @Synchronized
    fun observe(samples: ShortArray, count: Int, nowMs: Long) {
        if (nowMs < lastMs) reset()
        if (nowMs < 0L) return
        val end = count.coerceIn(0, samples.size)
        if (end == 0) return // An empty read must never renew old audio.
        val n = minOf(end, ring.size)
        if (lastMs >= 0L) {
            val elapsed = nowMs - lastMs
            // Count the incoming read's duration before deciding a gap exists.
            // Multiple short stalls must not accumulate into stale history.
            if (elapsed > n / 16L + MAX_GAP_MS) reset()
            else {
                missingSamples = (missingSamples + elapsed * 16L - n).coerceAtLeast(0L)
                if (missingSamples > MAX_GAP_MS * 16L) reset()
            }
        }
        val first = minOf(n, ring.size - next)
        samples.copyInto(ring, next, end - n, end - n + first)
        if (n > first) samples.copyInto(ring, 0, end - n + first, end)
        next = (next + n) % ring.size
        used = minOf(used + n, ring.size)
        lastMs = nowMs
    }

    /** A tap consumes its history exactly once. A quiet or silent microphone
     * is valid diagnostic evidence, so only duration and freshness gate it. */
    @Synchronized
    fun take(nowMs: Long): ShortArray? {
        try {
            if (used < 3_200 || nowMs < lastMs || nowMs - lastMs > MAX_GAP_MS) return null
            val start = (ring.size + next - used) % ring.size
            val first = minOf(used, ring.size - start)
            return ShortArray(used).also {
                ring.copyInto(it, 0, start, start + first)
                if (first < used) ring.copyInto(it, first, 0, used - first)
            }
        } finally { reset() }
    }

    @Synchronized
    fun reset() {
        ring.fill(0)
        next = 0
        used = 0
        lastMs = -1L
        missingSamples = 0L
    }

    private companion object {
        const val MAX_GAP_MS = 320L // Eight ordinary 40 ms reads.
    }
}

/** Worker-side description of an unaligned tap. A sustained rise can be
 * narration or road noise. Never treat it as a wake or speaker decision.
 * The complete supplied PCM remains intact for optional export. */
internal object MissedWakeSignal {
    private const val FRAME = 320 // 20 ms
    private data class Rise(val first: Int, val end: Int, val score: Double)

    private fun db(power: Double) = 10 * log10((power / (32768.0 * 32768.0)).coerceAtLeast(1e-12))

    private fun percentile(values: List<Double>, quantile: Double) =
        values.sorted()[(values.lastIndex * quantile).roundToInt()]

    private fun rises(powers: List<Double>): List<Rise> {
        if (powers.size < 10) return emptyList()
        val floor = db(percentile(powers, .20))
        val gate = maxOf(-70.0, floor + 6.0)
        val levels = powers.map(::db)
        // Drop isolated impulses. Bridge up to 240 ms between syllables.
        val active = levels.indices.filter { i ->
            levels[i] >= gate && ((i > 0 && levels[i - 1] >= gate) ||
                (i < levels.lastIndex && levels[i + 1] >= gate))
        }
        val result = mutableListOf<Rise>()
        var index = 0
        while (index < active.size) {
            val start = index++
            while (index < active.size && active[index] - active[index - 1] <= 13) index++
            val first = active[start]
            val end = active[index - 1] + 1
            val count = index - start
            // Require at least 200 ms of sustained evidence, disallow a
            // diffuse series of transients or a long change of noise level.
            if (count < 10 || end - first > 125 || count < (end - first) * .4) continue
            val median = percentile(active.subList(start, index).map { levels[it] }, .50)
            val score = (median - floor) * sqrt(minOf(count, 40).toDouble())
            result += Rise(first, end, score)
        }
        return result.sortedByDescending { it.score }
    }

    fun measure(pcm: ShortArray): JSONObject {
        val limitations = JSONArray().put("unknown_tap_delay").put("mixed_microphone")
        val result = JSONObject().put("sampleRateHz", 16_000).put("durationMs", pcm.size / 16.0)
            .put("limitations", limitations).put("regionSource", "unresolved")
            .put("acousticsSource", "unavailable")
        if (pcm.isEmpty()) return result
        var total = 0.0
        var peak = 0
        var clipped = 0
        val powers = DoubleArray(pcm.size / FRAME)
        for (i in pcm.indices) {
            val amplitude = abs(pcm[i].toInt())
            val power = amplitude.toDouble() * amplitude
            if (i / FRAME < powers.size) powers[i / FRAME] += power / FRAME
            total += power
            peak = maxOf(peak, amplitude)
            if (amplitude >= 32_605) clipped++
        }
        result.put("rmsDbfs", db(total / pcm.size)).put("peakDbfs", db(peak.toDouble() * peak))
            .put("clippedFraction", clipped.toDouble() / pcm.size)
        if (powers.isEmpty()) return result
        val candidates = rises(powers.asList())
        result.put("regionCount", candidates.size)
        val best = candidates.firstOrNull()
        val ambiguous = candidates.size > 1 && candidates[1].score >= candidates[0].score * .8
        if (best == null || ambiguous) {
            limitations.put(if (ambiguous) "multiple_similar_rises" else "no_distinct_rise")
            result.put("signalDbfs", db(percentile(powers.asList(), .90)))
                .put("signalWindowMs", powers.size * 20)
            if (powers.size >= 25) result.put("noiseFloorDbfs", db(percentile(powers.asList(), .20)))
                .put("noiseSource", "full_clip_p20").put("noiseWindowMs", powers.size * 20)
            return result
        }
        if (candidates.size > 1) limitations.put("multiple_rises")
        val from = maxOf(0, best.first - 5)
        val end = minOf(powers.size, best.end + 5)
        val until = if (end == powers.size) pcm.size else end * FRAME
        result.put("regionSource", "estimated_level_rise")
            .put("regionStartMs", from * 20).put("regionEndMs", until / 16.0)
        val region = pcm.copyOfRange(from * FRAME, until)
        val description = try { WakeAudioAnalysis.measureCommand(region) } finally { region.fill(0) }
        for (key in listOf("signalDbfs", "signalWindowMs", "acousticsSource", "acoustics")) {
            if (description.has(key)) result.put(key, description.get(key))
        }
        val noise = powers.filterIndexed { i, _ -> i !in from until end }
        if (noise.size >= 25) {
            val floor = percentile(noise, .20)
            val signal = percentile(powers.asList().subList(from, end), .90)
            result.put("noiseFloorDbfs", db(floor)).put("noiseWindowMs", noise.size * 20)
                .put("noiseSource", "outside_estimate_p20")
            if (floor > 0 && signal > floor) {
                result.put("snrEstimateDb", 10 * log10((signal - floor) / floor))
            }
        } else limitations.put("insufficient_background")
        return result
    }
}
