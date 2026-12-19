package com.praveen.ridernotes.recording

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Short, synchronous 16 kHz mic pairs only. A positive lag means the right
 * microphone heard the wave later. Distinct peaks are candidate directions,
 * which can include reflections. A pair cannot resolve equal-delay sources.
 */
internal object WakeBeamformer {
    data class Beam(val lagSamples: Double, val samples: FloatArray)

    private const val FRAME = 512 // 32 ms
    private const val LIMIT = 16 // up to ~34 cm of propagation distance

    fun beams(left: FloatArray, right: FloatArray, maxLagSamples: Int): List<Beam> {
        if (maxLagSamples < 1 || left.size != right.size || left.size !in 3_200..64_000 ||
            left.any { !it.isFinite() || it !in -1f..1f } ||
            right.any { !it.isFinite() || it !in -1f..1f }) return emptyList()

        val bound = minOf(maxLagSamples, LIMIT)
        val margin = bound + 1 // one neighbouring lag for sub-sample interpolation
        val width = 2 * margin + 1
        val scores = DoubleArray(width)
        val support = IntArray(width)
        // Per-lag fraction of shared energy 2xy / (xx + yy). This is
        // bounded even with a very weak second channel and does not infer
        // distance from volume. One short row per 32 ms, no retained PCM.
        val energy = Array((left.size + FRAME - 1) / FRAME) { DoubleArray(width) }
        val x = DoubleArray(FRAME)
        val y = DoubleArray(FRAME + 2 * margin)
        var count = 0
        try {
            // First differences reduce the contribution of DC, low hum and
            // broad vowel peaks. Each usable frame has one vote regardless
            // of its volume, so a single loud transient cannot dominate.
            for (start in 1..(left.size - y.size) step FRAME) {
                var xx = 0.0
                var yy = 0.0
                for (i in y.indices) {
                    val j = start + i
                    val d = right[j].toDouble() - right[j - 1]
                    y[i] = d
                    if (i < FRAME) yy += d * d
                }
                for (i in x.indices) {
                    val j = start + margin + i
                    val d = left[j].toDouble() - left[j - 1]
                    x[i] = d
                    xx += d * d
                }
                // Ignore flat/quantization-only windows on either channel.
                if (xx < FRAME * 1e-9 || yy < FRAME * 1e-9) continue
                count++
                for (k in scores.indices) {
                    if (k > 0) {
                        val remove = y[k - 1]
                        val add = y[k + FRAME - 1]
                        yy += add * add - remove * remove
                    }
                    if (yy < FRAME * 1e-9) continue
                    var xy = 0.0
                    for (i in x.indices) xy += x[i] * y[i + k]
                    val correlation = xy / sqrt(xx * yy)
                    energy[(start - 1) / FRAME][k] = 2 * xy / (xx + yy)
                    scores[k] += correlation
                    if (correlation >= .16) support[k]++
                    if (correlation <= -.16) support[k]--
                }
            }
        } finally {
            x.fill(0.0)
            y.fill(0.0)
        }
        if (count < 4) return emptyList()
        for (i in scores.indices) scores[i] = scores[i] / count
        // Reject gain-scaled or inverted dual mono as well as identical PCM.
        if (abs(scores[margin]) >= .9995) return emptyList()
        val search = 1 until scores.lastIndex
        val strongest = search.maxByOrNull { abs(scores[it]) } ?: return emptyList()
        val polarity = if (scores[strongest] < 0.0) -1.0 else 1.0
        val minimum = maxOf(.14, .24 * abs(scores[strongest]))
        // A short wake can be outvoted by a nearly continuous TV track.
        // Keep a second peak that repeatedly dominated independent frames
        // even if its share of the entire three-second clip was small.
        val wins = IntArray(width)
        for (frame in energy) {
            val k = search.maxByOrNull { frame[it] * polarity } ?: continue
            val peak = frame[k] * polarity
            if (peak >= .60 && peak > frame[k - 1] * polarity && peak > frame[k + 1] * polarity &&
                frame.indices.none { abs(it - k) > 1 && abs(frame[it]) >= .75 * peak }) wins[k]++
        }
        val peaks = search.filter { k ->
            val center = scores[k] * polarity
            val repeated = wins[k] >= 6 && center >= .04
            (repeated || (center >= minimum && support[k] * polarity >= maxOf(3.0, .20 * count))) &&
                center >= scores[k - 1] * polarity && center > scores[k + 1] * polarity
        }.sortedByDescending { maxOf(scores[it] * polarity, wins[it].toDouble() / count) }
        val result = mutableListOf<Beam>()
        val bins = mutableListOf<Int>()
        for (k in peaks) {
            val a = scores[k - 1] * polarity
            val b = scores[k] * polarity
            val c = scores[k + 1] * polarity
            val curvature = 2 * b - a - c
            if (curvature < .015) continue
            val offset = (.5 * (c - a) / curvature).coerceIn(-.5, .5)
            val lag = (k - margin + offset).coerceIn(-bound.toDouble(), bound.toDouble())
            if (result.any { abs(it.lagSamples - lag) < 2.0 }) continue
            val shift = floor(lag).toInt()
            val fraction = lag - shift
            val samples = FloatArray(left.size) { i ->
                val j = i + shift
                if (j < 0 || j >= right.lastIndex) left[i] else {
                    val aligned = right[j] * (1.0 - fraction) + right[j + 1] * fraction
                    ((left[i] + polarity * aligned) * .5).toFloat()
                }
            }
            result.add(Beam(lag, samples))
            bins.add(k)
            // When one lag explains nearly the entire waveform, secondary
            // peaks are usually sidelobes of the same periodic speech.
            if (result.size == 2 || (b >= .90 && wins.indices.none { it != k && wins[it] >= 6 })) break
        }
        if (result.size == 2) {
            for (i in result.indices)
                softenInterference(result[i].samples, energy, bins[i], bins[1 - i], polarity)
        }
        return result
    }

    /** Reduce only frames clearly dominated by the other delay. Ambiguous
     * overlaps retain the original delay-and-sum beam. Interpolate between
     * frame centres to avoid clicks, retaining the original time axis. */
    private fun softenInterference(samples: FloatArray, energy: Array<DoubleArray>,
                                   target: Int, other: Int, polarity: Double) {
        var previous = 1f
        var from = 0
        for ((index, frame) in energy.withIndex()) {
            val competing = frame[other] * polarity
            val margin = competing - frame[target] * polarity
            val dominance = minOf((competing - .50) / .30, (margin - .25) / .55).coerceIn(0.0, 1.0)
            val gain = (1.0 - .84 * dominance).toFloat()
            val until = minOf(index * FRAME + FRAME / 2, samples.size)
            val length = (until - from).coerceAtLeast(1)
            for (i in from until until) samples[i] *= previous + (gain - previous) * (i - from) / length
            from = until
            previous = gain
        }
        for (i in from until samples.size) samples[i] *= previous
    }
}
