package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.RecentVoiceSamples
import kotlin.math.sqrt

/**
 * Reader-thread-only, bounded PCM retention for the one-phrase Chit-Chat Back shortcut.
 * A keyword is only a trigger to finish capturing: it must never execute the default
 * rewind before a following number has arrived and the whole utterance is checked.
 */
internal class InlineBackCommandCapture(private val sampleRate: Int = 16_000) {
    sealed interface Result {
        data class Audio(val samples: FloatArray) : Result
        data object TooLong : Result
    }

    private val history = RecentVoiceSamples(sampleRate * 6)
    private val preRoll = sampleRate / 5
    private val maxPreRoll = sampleRate * 3L
    private val endpointSilence = sampleRate * 750 / 1_000
    private val minAfterMatch = sampleRate * 800 / 1_000
    private val maxAfterMatch = sampleRate * 3L
    private var speechStart = -1L
    private var lastSpeechEnd = -1L
    private var quiet = 0L
    private var capturedFrom = -1L
    private var matchedAt = -1L
    private var finished = false
    private var closed = false

    val isCapturing: Boolean get() = matchedAt >= 0L && !finished && !closed

    /** Feed idle PCM too, so the recognized prefix and any already-spoken number survive. */
    fun accept(samples: ShortArray, count: Int): Result? {
        if (closed || finished || count <= 0) return null
        require(count <= samples.size)
        val wave = FloatArray(count) { samples[it] / 32768f }
        history.append(wave)
        val end = history.sampleCount
        val rms = sqrt(wave.sumOf { (it * it).toDouble() } / count)
        if (rms >= .006) {
            if (speechStart < 0L || (!isCapturing && quiet >= sampleRate)) {
                speechStart = end - count
            }
            lastSpeechEnd = end
            quiet = 0L
        } else {
            quiet += count
        }
        if (!isCapturing) return null

        // Never submit a truncated six-second tail as a complete command.
        if (end - matchedAt > maxAfterMatch ||
            lastSpeechEnd - capturedFrom > sampleRate * 5L) {
            finished = true
            return Result.TooLong
        }
        if (end - matchedAt >= minAfterMatch && quiet >= endpointSilence) {
            finished = true
            return Result.Audio(history.since(capturedFrom))
        }
        return null
    }

    /** Arm synchronously on the PCM thread immediately when the short keyword matches. */
    fun begin(): Boolean {
        if (closed || finished || isCapturing || history.sampleCount == 0L) return false
        val end = history.sampleCount
        val earliest = (end - maxPreRoll).coerceAtLeast(0L)
        // A known utterance beginning outside the retained lead-in must not be
        // silently replaced with its tail and parsed as a complete short command.
        if (speechStart >= 0L && speechStart < earliest) return false
        capturedFrom = if (speechStart >= 0L) {
            (speechStart - preRoll).coerceIn(earliest, end)
        } else earliest
        matchedAt = end
        // Keep existing quiet/last-speech state: the keyword may be reported only after
        // the complete phrase has ended. A new loud chunk must not be required.
        return true
    }

    fun reset() {
        history.clear()
        speechStart = -1L
        lastSpeechEnd = -1L
        quiet = 0L
        capturedFrom = -1L
        matchedAt = -1L
        finished = false
    }

    fun close() {
        closed = true
        reset()
    }
}
