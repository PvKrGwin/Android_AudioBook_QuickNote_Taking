package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.WakeListeningPreferences
import java.util.Locale
import kotlin.math.log10

/** A second check on an already recognized wake. Never opens a command window itself. */
internal class SpeakerWakeLevel(private val minimumDbfs: Int) {
    val live = Meter()
    @Volatile var detail = "Phone wake minimum $minimumDbfs dBFS · waiting for a match"
        private set

    /** A phone microphone can serve Bluetooth media. Require a positive speaker
     * selection at the decision, even if the player is paused or idle. */
    fun accepts(level: Double?, phoneInput: Boolean, speakerSelected: Boolean): Boolean {
        if (!phoneInput || !speakerSelected) {
            detail = "Phone wake minimum $minimumDbfs dBFS · bypassed outside confirmed phone speaker"
            return true
        }
        val value = level?.takeIf { it.isFinite() }
        val pass = value != null && value >= minimumDbfs
        val observed = value?.let { String.format(Locale.ROOT, "%.2f dBFS", it) } ?: "unavailable"
        detail = "Phone wake minimum $minimumDbfs dBFS · measured $observed · " +
            if (pass) "passed" else "ignored"
        return pass
    }

    /** Only short-frame powers are kept. Real PCM arrives in arbitrary read sizes.
     * Each native match starts a new stream, including when its level is rejected. */
    class Meter {
        private val power = DoubleArray(HISTORY)
        private var frames = 0L
        private var partial = 0
        private var sum = 0.0

        fun reset() {
            frames = 0L
            partial = 0
            sum = 0.0
        }

        fun observe(samples: ShortArray, count: Int) {
            for (i in 0 until count) append(samples[i] / 32768.0)
        }

        private fun append(sample: Double) {
            sum += sample * sample
            if (++partial == FRAME) {
                power[(frames % HISTORY).toInt()] = sum / FRAME
                frames++
                sum = 0.0
                partial = 0
            }
        }

        /** Compute before a boosted, filtered or worker-owned clip is discarded.
         * Word positions are relative to the original input, never callback time. */
        fun measureOriginal(samples: FloatArray, timing: TimedWakeWords? = null): Double? {
            reset()
            for (sample in samples) append(sample.toDouble())
            return finish(timing)
        }

        fun finish(timing: TimedWakeWords? = null): Double? = try {
            val end = frames * FRAME + partial
            val oldest = (frames - HISTORY).coerceAtLeast(0L)
            // Token times can disappear after automatic decoder silence resets.
            // In that case use only the last 1.5 s of this same microphone stream.
            var from = maxOf(oldest, frames - 75L)
            var until = frames
            if (timing != null && timing.words.isNotEmpty()) {
                val origin = end - timing.samples
                val start = origin + timing.words.first().from
                val stop = origin + timing.words.last().until
                if (start >= oldest * FRAME && stop <= end && stop - start >= REQUIRED * FRAME) {
                    from = start / FRAME
                    until = minOf(frames, (stop + FRAME - 1) / FRAME)
                }
            }
            sustainedPower(from, until)?.let { 10.0 * log10(it.coerceAtLeast(1e-12)) }
        } finally { reset() }

        /** Five 20 ms frames in one 300 ms interval must reach the threshold.
         * The fifth-highest frame resists clicks and ignores quiet padding. */
        private fun sustainedPower(from: Long, until: Long): Double? {
            if (until - from < REQUIRED) return null
            var best = 0.0
            val strongest = DoubleArray(REQUIRED)
            for (start in from..(until - REQUIRED)) {
                strongest.fill(0.0)
                for (i in start until minOf(start + NEIGHBOURHOOD, until)) {
                    val value = power[(i % HISTORY).toInt()]
                    if (!value.isFinite()) return null
                    if (value <= strongest[0]) continue
                    var j = 0
                    while (j + 1 < REQUIRED && strongest[j + 1] < value) {
                        strongest[j] = strongest[j + 1]
                        j++
                    }
                    strongest[j] = value
                }
                best = maxOf(best, strongest[0])
                if (start + NEIGHBOURHOOD >= until) break
            }
            return best
        }
    }

    companion object {
        private const val FRAME = 320 // 20 ms at 16 kHz
        private const val HISTORY = 200 // 4 seconds of 20 ms frames
        private const val NEIGHBOURHOOD = 15
        private const val REQUIRED = 5

        fun create(options: WakeListeningPreferences.Options, bluetoothWake: Boolean,
                   routeSupported: Boolean): SpeakerWakeLevel? =
            if (options.filterSpeakerWakeLevel && !bluetoothWake && routeSupported)
                SpeakerWakeLevel(options.minimumSpeakerWakeDbfs) else null
    }
}
