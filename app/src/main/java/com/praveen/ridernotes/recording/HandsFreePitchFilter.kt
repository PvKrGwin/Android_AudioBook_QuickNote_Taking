package com.praveen.ridernotes.recording

import kotlin.math.roundToInt

internal enum class HandsFreeVoiceRange { ANY, LOWER, HIGHER }

/** A preference for the pitch of one candidate utterance. Pitch cannot establish
 * a person's identity or gender. Uncertain audio leaves the normal checks in charge. */
internal object HandsFreePitchFilter {
    data class Decision(val accepted: Boolean, val detail: String)

    private const val WINDOW = 640 // 40 ms of normalized 16 kHz mono PCM
    private const val HOP = 256
    private const val MAX_FRAMES = 72
    private const val MIN_VOICED = 4
    private const val FRAME = WINDOW / 4
    private const val MIN_LAG = 5
    private const val MAX_LAG = 65
    private const val MIN_PERIODICITY = 0.64
    private const val LOWER_HZ = 150.0
    private const val HIGHER_HZ = 170.0

    fun evaluate(samples: FloatArray, range: HandsFreeVoiceRange): Decision {
        if (range == HandsFreeVoiceRange.ANY) return Decision(true, "Pitch filter off")
        val last = samples.size - WINDOW
        if (last < (MIN_VOICED - 1) * HOP) return uncertain("too short")
        // Bound work even for long clips, and do not retain the input or any profile.
        val count = minOf(MAX_FRAMES, 1 + last / HOP)
        val frame = DoubleArray(FRAME)
        val scores = DoubleArray(MAX_LAG + 2)
        val energy = DoubleArray(count)
        val pitch = DoubleArray(count)
        var peak = 0.0
        for (index in 0 until count) {
            var pos = (index.toLong() * last / (count - 1)).toInt()
            var sum = 0.0
            // Average groups of four to smooth the waveform before decimation to 4 kHz.
            for (i in frame.indices) {
                val v = (samples[pos] + samples[pos + 1] + samples[pos + 2] + samples[pos + 3]) * 0.25
                frame[i] = v
                sum += v
                pos += 4
            }
            if (!sum.isFinite()) return uncertain("invalid samples")
            val mean = sum / FRAME
            var power = 0.0
            for (i in frame.indices) {
                frame[i] -= mean
                power += frame[i] * frame[i]
            }
            if (power < FRAME * 1e-6) continue
            energy[index] = power
            peak = maxOf(peak, power)
            pitch[index] = estimateHz(frame, scores)
        }

        var active = 0
        var voiced = 0
        var lower = 0
        var higher = 0
        for (index in 0 until count) {
            // Drop leading/trailing silence and very faint background voices.
            if (energy[index] == 0.0 || energy[index] * 64 < peak) continue
            active++
            val hz = pitch[index]
            if (hz == 0.0) continue
            pitch[voiced++] = hz
            if (hz <= LOWER_HZ) lower++
            if (hz >= HIGHER_HZ) higher++
        }
        if (voiced < MIN_VOICED || voiced * 3 < active) return uncertain("insufficient voiced audio")
        // Require a majority across the clip. Significant evidence on both sides
        // may be overlapping guidance and speech, so leave it to the recognizer.
        val detected = when {
            lower >= MIN_VOICED && lower * 2 >= voiced && higher * 8 < voiced -> HandsFreeVoiceRange.LOWER
            higher >= MIN_VOICED && higher * 2 >= voiced && lower * 8 < voiced -> HandsFreeVoiceRange.HIGHER
            else -> return uncertain("mixed or overlapping pitch ranges")
        }
        pitch.sort(0, voiced)
        val median = ((pitch[(voiced - 1) / 2] + pitch[voiced / 2]) / 2).roundToInt()
        val accepted = range == detected
        val result = if (accepted) "matched" else "ignored"
        return Decision(accepted, "Pitch filter · $median Hz · $voiced voiced frames · $result")
    }

    private fun uncertain(reason: String) = Decision(true, "Pitch filter · $reason · passed through")

    private fun estimateHz(frame: DoubleArray, scores: DoubleArray): Double {
        // Normalized square difference gives 1 for a perfect periodic match.
        for (lag in MIN_LAG - 1..MAX_LAG + 1) {
            var dot = 0.0
            var norm = 0.0
            for (i in lag until FRAME) {
                val a = frame[i]
                val b = frame[i - lag]
                dot += a * b
                norm += a * a + b * b
            }
            scores[lag] = if (norm > 0.0) 2 * dot / norm else 0.0
        }
        fun peak(i: Int) = scores[i] > scores[i - 1] && scores[i] >= scores[i + 1]
        var best = 0.0
        for (lag in MIN_LAG..MAX_LAG) if (peak(lag)) best = maxOf(best, scores[lag])
        if (best < MIN_PERIODICITY) return 0.0
        // The earliest strong peak avoids counting multiple periods. A weak
        // half-period caused by a loud second harmonic loses to the full one.
        for (lag in MIN_LAG..MAX_LAG) {
            if (!peak(lag) || scores[lag] < maxOf(MIN_PERIODICITY, best * 0.92)) continue
            val left = scores[lag - 1]
            val mid = scores[lag]
            val right = scores[lag + 1]
            val offset = 0.5 * (left - right) / (left - 2 * mid + right)
            val hz = 4000.0 / (lag + offset)
            return if (hz in 78.0..335.0) hz else 0.0
        }
        return 0.0
    }
}
