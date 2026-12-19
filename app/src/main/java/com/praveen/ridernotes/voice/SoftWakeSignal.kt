package com.praveen.ridernotes.voice

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

/** Optional processing of a bounded 16 kHz candidate. This never identifies
 * a word or speaker. The caller still needs the original recognition checks. */
internal object SoftWakeSignal {
    private const val FRAME = 320 // 20 ms

    /** One gain for the whole clip. Keep timing and relative levels intact,
     * never modify live PCM and never try to boost an ordinary loud phrase. */
    fun boosted(audio: FloatArray): FloatArray? {
        val levels = levels(audio) ?: return null
        val peak = levels.maxOrNull() ?: return null
        if (peak < -58.0 || peak >= -40.0) return null
        val active = activeFrames(levels, -60.0)
        if (active.size < 10 || !speechLike(audio, levels, active, 4)) return null
        // Aim for -32 dBFS frame RMS, limited to 18 dB and no clipping.
        val gain = 10.0.pow(minOf(18.0, -32.0 - peak) / 20.0).toFloat()
        if (audio.any { abs(it) * gain > .95f }) return null
        return FloatArray(audio.size) { audio[it] * gain }
    }

    /** Only an already admitted command may use this 100–180 ms rescue.
     * Keep genuine pre/post-roll for the speaker model, never duplicate audio.
     * No wake, enrollment sample, inline shortcut or diagnostic supplies a gate. */
    fun shortCommand(audio: FloatArray, admittedDbfs: Double): FloatArray? {
        if (admittedDbfs !in -60.0..-20.0) return null
        val levels = levels(audio) ?: return null
        val active = activeFrames(levels, admittedDbfs)
        if (active.size !in 5..9 || active.last() - active.first() >= 25 ||
            !speechLike(audio, levels, active, 2)) return null
        val start = (active.first() * FRAME - 960).coerceAtLeast(0)
        val end = ((active.last() + 1) * FRAME + 960).coerceAtMost(audio.size)
        if (end - start < 3_200) return null
        return audio.copyOfRange(start, end)
    }

    private fun levels(audio: FloatArray): DoubleArray? {
        if (audio.size !in 3_200..64_000 || audio.any { !it.isFinite() || abs(it) >= .995f }) return null
        return DoubleArray(audio.size / FRAME) { frame ->
            val start = frame * FRAME
            var sum = 0.0
            var power = 0.0
            for (i in start until start + FRAME) {
                val value = audio[i].toDouble()
                sum += value
                power += value * value
            }
            // Remove DC only from the measurement.
            val mean = sum / FRAME
            10.0 * log10((power / FRAME - mean * mean).coerceAtLeast(1e-12))
        }
    }

    private fun activeFrames(levels: DoubleArray, minimum: Double): List<Int> {
        val ordered = levels.sortedArray()
        val floor = ordered[ordered.lastIndex / 10]
        val gate = maxOf(minimum, floor + 9.0, ordered.last() - 18.0)
        return levels.indices.filter { levels[it] >= gate }
    }

    // Demand modulation and voiced structure. Constant hum, a lone click,
    // broadband hiss and a sound barely above the room floor are poor bets.
    private fun speechLike(audio: FloatArray, levels: DoubleArray, active: List<Int>, needed: Int): Boolean {
        val sorted = active.map { levels[it] }.sorted()
        if (sorted[sorted.lastIndex * 4 / 5] - sorted[sorted.lastIndex / 5] < 2.0) return false
        var voiced = 0
        for (frame in active) {
            if (periodic(audio, frame * FRAME) && ++voiced >= needed) return true
        }
        return false
    }

    // Centered autocorrelation, roughly 80–400 Hz. This is a quality screen,
    // not a pitch match. Only a handful of frames need to be periodic.
    private fun periodic(audio: FloatArray, start: Int): Boolean {
        var sum = 0.0
        for (i in start until start + FRAME) sum += audio[i]
        val mean = sum / FRAME
        for (lag in 40..200 step 3) {
            var xy = 0.0
            var xx = 0.0
            var yy = 0.0
            for (i in start until start + FRAME - lag) {
                val x = audio[i] - mean
                val y = audio[i + lag] - mean
                xy += x * y
                xx += x * x
                yy += y * y
            }
            if (xy > 0.0 && xy * xy >= .45 * xx * yy) return true
        }
        return false
    }
}
