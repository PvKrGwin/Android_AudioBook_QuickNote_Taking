package com.praveen.ridernotes.recording

import android.content.Context
import com.praveen.ridernotes.voice.RecentVoiceSamples
import com.praveen.ridernotes.voice.ScribCommandProbe
import com.praveen.ridernotes.voice.VoiceCommand
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

/**
 * Only active during an explicitly started hands-free recording. Uses the existing
 * recording PCM, never opens another microphone, and never saves separate audio.
 * Long dictation and continuous background audio are not submitted. A short
 * isolated utterance can be checked if the primary keyword spotter missed it.
 */
internal class RecordingStopFallback(
    context: Context,
    private val onMatch: (VoiceCommand, String) -> Unit,
    private val onDiagnostic: (String) -> Unit,
    private val primaryAvailable: () -> Boolean = { true },
    private val commandWindowGeneration: () -> Long? = { null },
    private val awaitingRewindDuration: () -> Boolean = { false },
    private val awaitingContinuation: () -> Boolean = { false },
    private val onContinuationReply: (RecordingContinuationReply, String, Long) -> Unit = { _, _, _ -> },
    private val acceptsResult: () -> Boolean = { true },
    private val voiceRange: HandsFreeVoiceRange = HandsFreeVoiceRange.ANY
) : AutoCloseable {
    private data class Candidate(val samples: FloatArray, val commandGeneration: Long?)
    private val history = RecentVoiceSamples(16000 * 4)
    private val submissions = RecordingStopFallbackGate<Candidate>()
    private val submittedCommandGeneration = AtomicReference<Long?>(null)
    private val closed = AtomicBoolean(false)
    private var speechStart = -1L
    private var lastSpeechEnd = -1L
    private var overlong = false
    private var quiet = 0
    private var speechCommandGeneration: Long? = null
    private var observedCommandGeneration: Long? = null
    private var commandWindowStartSample = 0L
    private val appContext = context.applicationContext
    private val probeLock = Any()
    private var probeGeneration = 0L
    @Volatile private var probe = createProbe(probeGeneration)

    private fun createProbe(generation: Long): ScribCommandProbe = ScribCommandProbe(appContext) { text ->
        synchronized(probeLock) {
            // A timed-out utterance cannot authorize a command during the cue
            // or after a later wake, even when it includes a complete address.
            if (closed.get() || generation != probeGeneration) return@ScribCommandProbe
            if (text == "Scrib: decoding…") {
                if (acceptsResult()) onDiagnostic("Scrib fallback · checking short utterance for recording-end command")
            } else {
                val capturedGeneration = submittedCommandGeneration.getAndSet(null)
                submissions.onProbeFinished()
                if (!acceptsResult()) return@ScribCommandProbe
                val currentGeneration = commandWindowGeneration()
                if (awaitingContinuation()) {
                    if (capturedGeneration != null && capturedGeneration == currentGeneration && isDecodedScribText(text)) {
                        onDiagnostic("Scrib fallback continuation words: $text")
                        onContinuationReply(parseRecordingContinuationReply(text), text, capturedGeneration)
                    }
                    return@ScribCommandProbe
                }
                val command = recordingEndCommandFromTranscript(text, capturedGeneration, currentGeneration,
                    awaitingRewindDuration = awaitingRewindDuration(), includeDurationRequests = true)
                if (command != null) {
                    if (command != VoiceCommand.RequestRewindDuration) close()
                    onDiagnostic("Scrib fallback · recording-end command recognized: $text")
                    onMatch(command, text)
                } else if (capturedGeneration != null && capturedGeneration == currentGeneration &&
                    isDecodedScribText(text)) {
                    // This was an explicitly opened command window. Keep actual
                    // unrecognized words visible so the user can diagnose speech.
                    onDiagnostic("Scrib fallback words: $text\nNo complete recording-end command recognized")
                } else {
                    // Do not display or store unrelated dictation.
                    onDiagnostic("Scrib fallback · no recording-end command in last checked utterance")
                }
            }
        }
    }

    fun accept(samples: ShortArray, count: Int) {
        if (closed.get() || count <= 0) return
        val currentGeneration = commandWindowGeneration()
        if (currentGeneration != observedCommandGeneration) {
            observedCommandGeneration = currentGeneration
            commandWindowStartSample = history.sampleCount
        }
        val wave = FloatArray(count) { samples[it] / 32768f }
        history.append(wave)
        val end = history.sampleCount
        val rms = sqrt(wave.sumOf { (it * it).toDouble() } / count)
        if (rms >= 0.008) {
            // A new utterance invalidates a candidate still waiting for the local spotter.
            // Keep the existing VAD boundary; do not merge it into the next utterance.
            submissions.onSpeechResumed()
            if (speechStart < 0L) {
                speechStart = end - count
                speechCommandGeneration = currentGeneration
            } else if (speechCommandGeneration != currentGeneration) {
                // Audio spanning different windows never acquires bare-command authority.
                speechCommandGeneration = null
            }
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
            val minimum = if (speechCommandGeneration != null) MIN_ARMED_SPEECH else MIN_SPEECH
            if (!overlong && duration in minimum..MAX_SPEECH) {
                offer(
                    // Pre-roll for an authorized bare command cannot reach back
                    // across the cue to unrelated audio from before its window.
                    Candidate(history.since((speechStart - PRE_ROLL).coerceAtLeast(
                        if (speechCommandGeneration != null) commandWindowStartSample else 0L
                    )), speechCommandGeneration),
                    nowMs = now
                )
            }
            speechStart = -1L
            lastSpeechEnd = -1L
            overlong = false
            quiet = 0
            speechCommandGeneration = null
        }
        // The service feeds the local detector before this fallback on every PCM frame.
        // Waiting on quiet frames gives that detector trailing audio before Scrib is used.
        submissions.takeReady(nowMs = now, primaryAvailable = primaryAvailable())?.let { candidate ->
            if (!closed.get()) {
                submittedCommandGeneration.set(candidate.commandGeneration)
                probe.submit(candidate.samples)
            }
        }
    }

    /**
     * Called on the PCM thread before skipping our own cue. Keep a complete
     * pre-cue addressed command available to Scrib if local keyword decoding
     * split its wake prefix from the command. Only full addressed text can match.
     */
    fun prepareForCue() {
        val duration = lastSpeechEnd - speechStart
        if (speechStart >= 0L && !overlong && duration in MIN_SPEECH..MAX_SPEECH) {
            offer(Candidate(history.since((speechStart - PRE_ROLL).coerceAtLeast(0L)), null),
                nowMs = history.sampleCount * 1_000L / 16_000L)
        }
        speechStart = -1L
        lastSpeechEnd = -1L
        overlong = false
        quiet = 0
        speechCommandGeneration = null
    }

    /** Filter both ordinary and pre-cue utterances before Scrib submission.
     * Rejected speech cannot occupy the decoder or start its cooldown. */
    private fun offer(candidate: Candidate, nowMs: Long) {
        if (voiceRange != HandsFreeVoiceRange.ANY) {
            val decision = HandsFreePitchFilter.evaluate(candidate.samples, voiceRange)
            if (!decision.accepted) {
                candidate.samples.fill(0f)
                onDiagnostic("Scrib fallback · ${decision.detail}")
                return
            }
        }
        if (!submissions.offer(candidate, nowMs)) candidate.samples.fill(0f)
    }

    /** PCM-thread timeout boundary: remove all old audio and invalidate its callback. */
    fun discardForTimeout() {
        synchronized(probeLock) {
            if (closed.get()) return
            probeGeneration++
            val previous = probe
            probe = createProbe(probeGeneration)
            previous.close()
            submittedCommandGeneration.set(null)
            submissions.reset()
        }
        history.clear()
        speechStart = -1L
        lastSpeechEnd = -1L
        overlong = false
        quiet = 0
        speechCommandGeneration = null
        observedCommandGeneration = null
        commandWindowStartSample = 0L
    }

    override fun close() {
        synchronized(probeLock) {
            if (closed.compareAndSet(false, true)) {
                probeGeneration++
                submissions.close()
                submittedCommandGeneration.set(null)
                probe.close()
            }
        }
    }

    private companion object {
        const val MIN_SPEECH = 5600L
        const val MIN_ARMED_SPEECH = 1600L
        const val MAX_SPEECH = 38400L
        const val PRE_ROLL = 2560L
        const val QUIET = 7680
    }
}

// Addressed text carries its wake prefix; the caller separately checks probe
// lifetime and cue suppression. Bare text also needs the same open wake window.
internal fun isHandsFreeStopTranscript(
    text: String,
    capturedCommandGeneration: Long? = null,
    currentCommandGeneration: Long? = null
): Boolean = recordingEndCommandFromTranscript(text, capturedCommandGeneration, currentCommandGeneration) == VoiceCommand.Stop

