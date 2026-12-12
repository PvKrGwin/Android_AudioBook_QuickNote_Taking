package com.praveen.ridernotes.recording

import android.content.Context
import android.os.SystemClock
import com.praveen.ridernotes.voice.RecentVoiceSamples
import com.praveen.ridernotes.voice.ScribCommandProbe
import com.praveen.ridernotes.voice.VoiceCommand
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Only active during an explicitly started hands-free recording. Uses the existing
 * recording PCM, never opens another microphone, and never saves separate audio.
 * Long dictation and continuous background audio are not submitted. A short
 * isolated utterance can be checked if the primary keyword spotter missed it.
 */
internal class RecordingStopFallback(
    context: Context,
    private val onMatch: () -> Unit,
    private val onDiagnostic: (String) -> Unit
) : AutoCloseable {
    private val history = RecentVoiceSamples(16000 * 4)
    private val pending = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private var speechStart = -1L
    private var lastSpeechEnd = -1L
    private var overlong = false
    private var quiet = 0
    private var lastSubmittedAt = -5000L
    private val probe = ScribCommandProbe(context) { text ->
        if (!closed.get()) {
            if (text == "Scrib: decoding…") {
                onDiagnostic("Recording · checking short utterance for stop")
            } else {
                pending.set(false)
                if (isHandsFreeStopTranscript(text)) {
                    onDiagnostic("Recording · exact stop command recognized")
                    onMatch()
                } else {
                    // Do not display or store unrelated dictation.
                    onDiagnostic("Recording · no stop command in last checked utterance")
                }
            }
        }
    }

    fun accept(samples: ShortArray, count: Int) {
        if (closed.get() || count <= 0) return
        val wave = FloatArray(count) { samples[it] / 32768f }
        history.append(wave)
        val end = history.sampleCount
        val rms = sqrt(wave.sumOf { (it * it).toDouble() } / count)
        if (rms >= 0.008) {
            if (speechStart < 0L) speechStart = end - count
            lastSpeechEnd = end
            quiet = 0
            if (lastSpeechEnd - speechStart > MAX_SPEECH) overlong = true
            return
        }
        if (speechStart < 0L) return
        quiet += count
        if (quiet < QUIET) return
        val duration = lastSpeechEnd - speechStart
        val now = SystemClock.elapsedRealtime()
        if (!overlong && duration in MIN_SPEECH..MAX_SPEECH &&
            now - lastSubmittedAt >= 3000L && pending.compareAndSet(false, true)) {
            lastSubmittedAt = now
            probe.submit(history.since((speechStart - PRE_ROLL).coerceAtLeast(0L)))
        }
        speechStart = -1L
        lastSpeechEnd = -1L
        overlong = false
        quiet = 0
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) probe.close()
    }

    private companion object {
        const val MIN_SPEECH = 5600L
        const val MAX_SPEECH = 38400L
        const val PRE_ROLL = 2560L
        const val QUIET = 7680
    }
}

// Use the existing strict addressed-command parser. A bare "stop" or a
// longer sentence mentioning the phrase must not terminate a recording.
internal fun isHandsFreeStopTranscript(text: String): Boolean =
    VoiceCommand.parse(text) == VoiceCommand.Stop
