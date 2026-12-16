package com.praveen.ridernotes.recording

import kotlin.math.abs
import kotlin.math.sqrt

/** Diagnostic only. Compare delays on one verified 16 kHz pair. A positive
 * delay means the right channel heard the sound later. Two sources can
 * share a delay, and moving the phone can change it for one source. */
internal object WakeWordDirection {
    private const val FRAME = 320 // 20 ms
    private const val LIMIT = 16

    fun lag(left: FloatArray, right: FloatArray, maxLagSamples: Int): Double? {
        if (maxLagSamples !in 1..LIMIT || left.size != right.size || left.size !in 1_600..64_000 ||
            left.any { it !in -1f..1f } || right.any { it !in -1f..1f }) return null

        val margin = maxLagSamples + 1
        val scores = DoubleArray(2 * margin + 1)
        val votes = mutableListOf<Double>()
        var active = 0
        for (start in (margin + 1)..(left.size - FRAME - margin) step FRAME) {
            // First differences reduce hum and DC. Every frame has equal weight.
            var xx = 0.0
            for (i in start until start + FRAME) {
                val x = left[i].toDouble() - left[i - 1]
                xx += x * x
            }
            if (xx < FRAME * 1e-8) continue
            active++
            for (k in scores.indices) {
                var xy = 0.0
                var yy = 0.0
                for (i in start until start + FRAME) {
                    val j = i + k - margin
                    val y = right[j].toDouble() - right[j - 1]
                    xy += (left[i].toDouble() - left[i - 1]) * y
                    yy += y * y
                }
                scores[k] = if (yy < FRAME * 1e-8) 0.0 else abs(xy) / sqrt(xx * yy)
            }
            val peak = scores.indices.maxByOrNull { scores[it] } ?: continue
            val best = scores[peak]
            // Reject dual mono, out-of-bounds delays and competing peaks.
            if (scores[margin] >= .9995 || peak == 0 || peak == scores.lastIndex || best < .45 ||
                scores.indices.any { abs(it - peak) > 1 && scores[it] >= .75 * best }) continue
            val a = scores[peak - 1]
            val c = scores[peak + 1]
            val curvature = 2 * best - a - c
            if (curvature < .05) continue
            val offset = .5 * (c - a) / curvature
            votes.add((peak - margin + offset).coerceIn(-maxLagSamples.toDouble(), maxLagSamples.toDouble()))
        }
        if (votes.size < 4) return null
        votes.sort()
        val median = votes[votes.size / 2]
        return median.takeIf { votes.count { abs(it - median) <= .75 } >= .75 * active }
    }

    fun compare(lags: List<Double?>): String {
        val valid = lags.filterNotNull()
        if (valid.size < 2 || valid.size != lags.size || valid.any { !it.isFinite() || abs(it) > LIMIT })
            return "Direction unclear"
        val spread = valid.maxOrNull()!! - valid.minOrNull()!!
        return when {
            spread <= .75 -> "Similar direction"
            spread >= 2.0 -> "Different directions"
            else -> "Direction unclear"
        }
    }
}
