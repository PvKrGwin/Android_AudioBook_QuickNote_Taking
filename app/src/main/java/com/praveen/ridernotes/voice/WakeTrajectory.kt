package com.praveen.ridernotes.voice

import com.praveen.ridernotes.recording.WakeSpectralFilter
import kotlin.math.*

/** Version 1 of the encrypted observation. Every 16 ms store nine relative
 * band magnitudes, relative level, pitch and periodicity. No phase or PCM. */
internal data class WakeTrajectory(val frames: List<List<Int>>) {
    fun validate() {
        require(frames.size in MIN_FRAMES..MAX_FRAMES)
        require(frames.all { row -> row.size == WIDTH && row.all { it in 0..255 } })
    }

    companion object {
        const val MIN_FRAMES = 13
        const val MAX_FRAMES = 250
        const val WIDTH = 12
    }
}

/** Short 16 kHz mono trials only. Alignment localizes a candidate for replay.
 * Neither its score nor its amplified audio can establish speaker identity. */
internal object WakeTrajectoryDsp {
    private const val SIZE = 512
    private const val HOP = SIZE / 2
    private const val LEVEL = 9
    private const val PITCH = 10
    private const val PERIOD = 11
    private const val BYTE = 255.0
    private val window = DoubleArray(SIZE) { sin(PI * (it + .5) / SIZE) }
    // FFT spacing is 31.25 Hz. Use finer bands around the first harmonics.
    private val band = IntArray(HOP + 1) { bin ->
        intArrayOf(8, 12, 16, 24, 32, 48, 80, 128, 257).indexOfFirst { bin < it }
    }

    internal class Match internal constructor(
        val score: Double, val start: Int, val endExclusive: Int,
        internal val masks: Array<DoubleArray>, internal val samples: Int
    )

    private fun offset(frame: Int) = frame * HOP - HOP / 2
    private fun frameCount(samples: Int) = (samples + HOP - 1) / HOP

    fun extract(audio: FloatArray): WakeTrajectory? {
        if (audio.size !in 3_200..64_000 || audio.any { !it.isFinite() || abs(it) > 1f }) return null
        val rows = Array(frameCount(audio.size)) { IntArray(WakeTrajectory.WIDTH) }
        val levels = DoubleArray(rows.size)
        val real = DoubleArray(SIZE)
        val imag = DoubleArray(SIZE)
        val reduced = DoubleArray(SIZE / 4)
        val power = DoubleArray(LEVEL)
        for ((frame, row) in rows.withIndex()) {
            val from = offset(frame)
            val lo = maxOf(0, from)
            val hi = minOf(audio.size, from + SIZE)
            var mean = 0.0
            for (i in lo until hi) mean += audio[i]
            mean /= (hi - lo)
            reduced.fill(0.0)
            var energy = 0.0
            for (i in 0 until SIZE) {
                val j = from + i
                val x = if (j in audio.indices) audio[j] - mean else 0.0
                reduced[i / 4] += x * .25
                real[i] = x * window[i]
                energy += real[i] * real[i]
            }
            levels[frame] = 10.0 * log10(maxOf(1e-12, energy / HOP))
            if (levels[frame] < -85.0) continue
            periodicity(reduced, row)
            imag.fill(0.0)
            WakeSpectralFilter.transform(real, imag, inverse = false)
            power.fill(0.0)
            for (i in 1..HOP) power[band[i]] += real[i] * real[i] + imag[i] * imag[i]
            val total = power.sum().coerceAtLeast(1e-16)
            for (b in power.indices) row[b] = (BYTE * sqrt(power[b] / total)).roundToInt()
        }
        val peak = levels.maxOrNull() ?: return null
        if (levels.count { it >= maxOf(-80.0, peak - 42.0) } < 6) return null
        for (f in rows.indices) {
            rows[f][LEVEL] = (BYTE * (1.0 + (levels[f] - peak) / 42.0).coerceIn(0.0, 1.0)).roundToInt()
        }
        return WakeTrajectory(rows.map { it.toList() })
    }

    /** Coarse periodicity on a 4 kHz signal. Unvoiced consonants contribute
     * spectrum and envelope but have no pitch penalty. */
    private fun periodicity(x: DoubleArray, row: IntArray) {
        var best = .0
        var period = 0
        for (lag in 10..50) {
            var xy = .0
            var power = .0
            for (i in lag until x.size) {
                val a = x[i]
                val b = x[i - lag]
                xy += a * b
                power += a * a + b * b
            }
            val correlation = 2 * xy / maxOf(1e-12, power)
            // Prefer shorter periods when their multiples fit equally well.
            if (correlation > best + .015) {
                best = correlation
                period = lag
            }
        }
        row[PERIOD] = (BYTE * best.coerceIn(0.0, 1.0)).roundToInt()
        if (best >= .55) row[PITCH] = 1 + (254 * ln(50.0 / period) / ln(5.0)).roundToInt()
    }

    fun match(audio: FloatArray, templates: List<WakeTrajectory>): Match? {
        val query = extract(audio) ?: return null
        return match(query, audio.size, templates)
    }

    /** Reuse one extraction when comparing several phrases from the same route.
     * Each call takes the enrollment samples of just one phrase. */
    fun match(query: WakeTrajectory, sampleCount: Int, templates: List<WakeTrajectory>): Match? {
        if (sampleCount !in 3_200..64_000 || query.frames.size != frameCount(sampleCount) ||
            templates.size !in 1..5) return null
        query.validate()
        val x = query.frames.map { it.toIntArray() }
        val paths = templates.mapNotNull {
            it.validate()
            align(x, it.frames.map { row -> row.toIntArray() })
        }
        if (paths.isEmpty()) return null
        // Favor agreement on one interval. Unrelated high-scoring fragments
        // elsewhere in the buffer must not corroborate this alignment.
        val support = paths.map { a ->
            val scores = paths.map { b ->
                val intersection = maxOf(0, minOf(a.end, b.end) - maxOf(a.start, b.start))
                val union = maxOf(a.end, b.end) - minOf(a.start, b.start)
                b.score * sqrt(intersection.toDouble() / union)
            }.sortedDescending()
            scores.getOrNull(templates.size / 2) ?: 0.0
        }
        val winner = paths.indices.maxByOrNull { support[it] + .001 * paths[it].score } ?: return null
        val path = paths[winner]
        val masks = Array(path.end - path.start) { f ->
            val live = x[path.start + f]
            val ref = path.rows[f]
            // Retain every original frequency. Add gain where the expected
            // envelope and band activity agree with this frame of the phrase.
            val confidence = exp(-3.0 * cost(live, ref)) * minOf(live[LEVEL], ref[LEVEL]) / BYTE
            DoubleArray(LEVEL) { b -> confidence * sqrt(minOf(live[b], ref[b]) / BYTE) }
        }
        return Match(support[winner], path.start * HOP, minOf(sampleCount, path.end * HOP), masks, sampleCount)
    }

    private fun cost(x: IntArray, y: IntArray): Double {
        if (x[LEVEL] == 0 || y[LEVEL] == 0) return if (x[LEVEL] == y[LEVEL]) .0 else .7
        var distance = 0
        for (i in 0 until LEVEL) {
            val diff = x[i] - y[i]
            distance += diff * diff
        }
        val pitch = if (x[PITCH] == 0 || y[PITCH] == 0) .0
            else minOf(1.0, abs(x[PITCH] - y[PITCH]) / 96.0)
        return .65 * distance / (2 * BYTE * BYTE) + .15 * abs(x[LEVEL] - y[LEVEL]) / BYTE +
            .10 * abs(x[PERIOD] - y[PERIOD]) / BYTE + .10 * pitch
    }

    private class Path(val start: Int, val end: Int, val score: Double, val rows: List<IntArray>)

    /** Subsequence DTW. The entire template must fit, while unrelated sound
     * before and after is free. Steps consume (1,1), (2,1) or (1,2) frames,
     * so a single loud syllable cannot stand in for the whole phrase. Each
     * template frame has the same weight whichever step consumed it. */
    private fun align(x: List<IntArray>, ref: List<IntArray>): Path? {
        if (ref.size > 2 * x.size) return null
        val width = x.size + 1
        val steps = ByteArray(width * (ref.size + 1))
        val total = Array(3) { DoubleArray(width) }
        val distances = Array(2) { DoubleArray(width) }
        for (i in 1..ref.size) {
            val now = total[i % 3]
            val prev = total[(i - 1) % 3]
            val d = distances[i % 2]
            now[0] = Double.POSITIVE_INFINITY
            for (j in 1..x.size) {
                d[j] = cost(x[j - 1], ref[i - 1])
                var value = prev[j - 1] + d[j]
                var step = 1
                if (j >= 2) {
                    val slower = prev[j - 2] + .5 * (d[j] + d[j - 1]) + .035
                    if (slower < value) { value = slower; step = 2 }
                }
                if (i >= 2) {
                    val faster = total[(i - 2) % 3][j - 1] + d[j] + distances[(i - 1) % 2][j] + .035
                    if (faster < value) { value = faster; step = 3 }
                }
                now[j] = value
                steps[i * width + j] = step.toByte()
            }
        }
        val last = total[ref.size % 3]
        val end = (1..x.size).minByOrNull { last[it] } ?: return null
        if (!last[end].isFinite()) return null
        var i = ref.size
        var j = end
        val rows = ArrayList<IntArray>()
        while (i > 0) {
            val step = steps[i * width + j].toInt()
            rows.add(ref[i - 1])
            if (step == 2) rows.add(ref[i - 1])
            j -= if (step == 2) 2 else 1
            i -= if (step == 3) 2 else 1
        }
        rows.reverse()
        return Path(j, end, exp(-2.5 * last[end] / ref.size), rows)
    }

    /** Synthesize only the extra signal using a sine window with 50% overlap.
     * Use one headroom factor across the phrase to avoid pumping or clipping.
     * Audio outside the selected interval remains sample-exact. */
    fun enhance(audio: FloatArray, match: Match, gainDb: Double): FloatArray {
        val out = audio.copyOf()
        if (audio.size != match.samples || !gainDb.isFinite() || gainDb <= 0 ||
            audio.any { !it.isFinite() || abs(it) > .95f }) return out
        val extra = 10.0.pow(minOf(18.0, gainDb) / 20) - 1.0
        val delta = DoubleArray(match.endExclusive - match.start)
        val real = DoubleArray(SIZE)
        val imag = DoubleArray(SIZE)
        val masks = match.masks
        for (f in masks.indices) {
            val from = offset(f)
            for (i in 0 until SIZE) {
                val j = from + i
                real[i] = if (j in delta.indices) audio[match.start + j] * window[i] else .0
            }
            imag.fill(.0)
            WakeSpectralFilter.transform(real, imag, inverse = false)
            val smoothed = DoubleArray(LEVEL) { b ->
                .5 * masks[f][b] + .25 * (masks[maxOf(0, f - 1)][b] + masks[minOf(masks.lastIndex, f + 1)][b])
            }
            for (i in 0 until SIZE) {
                val k = minOf(i, SIZE - i)
                val boost = if (k == 0) .0 else extra * smoothed[band[k]]
                real[i] *= boost
                imag[i] *= boost
            }
            WakeSpectralFilter.transform(real, imag, inverse = true)
            for (i in 0 until SIZE) {
                val j = from + i
                if (j in delta.indices) delta[j] += window[i] * real[i] / SIZE
            }
        }
        var scale = 1.0
        for (i in delta.indices) {
            // Taper both boundaries, including a partial final hop.
            delta[i] *= minOf(1.0, minOf(i, delta.lastIndex - i).toDouble() / HOP)
            val x = audio[match.start + i].toDouble()
            if (delta[i] > 0) scale = minOf(scale, (.95 - x) / delta[i])
            if (delta[i] < 0) scale = minOf(scale, (-.95 - x) / delta[i])
        }
        for (i in delta.indices) out[match.start + i] += (scale * delta[i]).toFloat()
        return out
    }
}
