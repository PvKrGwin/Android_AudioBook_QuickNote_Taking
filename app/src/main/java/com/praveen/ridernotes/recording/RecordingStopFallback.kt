package com.praveen.ridernotes.recording

import android.content.Context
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
    private val onMatch: (String) -> Unit,
    private val onDiagnostic: (String) -> Unit,
    private val primaryAvailable: () -> Boolean = { true }
) : AutoCloseable {
    private val history = RecentVoiceSamples(16000 * 4)
    private val submissions = RecordingStopFallbackGate<FloatArray>()
    private val closed = AtomicBoolean(false)
    private var speechStart = -1L
    private var lastSpeechEnd = -1L
    private var overlong = false
    private var quiet = 0
    private val probe = ScribCommandProbe(context) { text ->
        if (!closed.get()) {
            if (text == "Scrib: decoding…") {
                onDiagnostic("Scrib fallback · checking short utterance for stop")
            } else {
                submissions.onProbeFinished()
                if (isHandsFreeStopTranscript(text)) {
                    close()
                    onDiagnostic("Scrib fallback · exact stop command recognized")
                    onMatch(text)
                } else {
                    // Do not display or store unrelated dictation.
                    onDiagnostic("Scrib fallback · no stop command in last checked utterance")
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
            // A new utterance invalidates a candidate still waiting for the local spotter.
            // Keep the existing VAD boundary; do not merge it into the next utterance.
            submissions.onSpeechResumed()
            if (speechStart < 0L) speechStart = end - count
            lastSpeechEnd = end
            quiet = 0
            if (lastSpeechEnd - speechStart > MAX_SPEECH) overlong = true
            return
        }
        // Use processed audio time, so a busy decoder still receives the full quiet
        // tail before the fallback is released; elapsed wall time alone cannot guarantee it.
        val now = end * 1_000L / 16_000L
        if (speechStart >= 0L) {
            quiet += count
            if (quiet < QUIET) return
            val duration = lastSpeechEnd - speechStart
            if (!overlong && duration in MIN_SPEECH..MAX_SPEECH) {
                submissions.offer(
                    history.since((speechStart - PRE_ROLL).coerceAtLeast(0L)),
                    nowMs = now
                )
            }
            speechStart = -1L
            lastSpeechEnd = -1L
            overlong = false
            quiet = 0
        }
        // The service feeds the local detector before this fallback on every PCM frame.
        // Waiting on quiet frames gives that detector trailing audio before Scrib is used.
        submissions.takeReady(nowMs = now, primaryAvailable = primaryAvailable())?.let { candidate ->
            if (!closed.get()) probe.submit(candidate)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            submissions.close()
            probe.close()
        }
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

