package com.praveen.ridernotes.recording

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import androidx.annotation.RawRes
import com.praveen.ridernotes.R
import com.praveen.ridernotes.voice.VoiceCommandFeedback

/** Main-thread wake cue; recording continues on its existing microphone. */
internal class RecordingWakeAcknowledgement(
    context: Context,
    private val onInternalAudioChanged: (Boolean) -> Unit = {},
    private val onMusicTone: (Long) -> Unit = {}
) {
    private val main = Handler(Looper.getMainLooper())
    private val route = VoiceCueAudioRoute(context)
    private val prompt = RecordingAnnouncement(context, commandCue = true, audioUsage = route::usage,
        onInternalAudioChanged = onInternalAudioChanged)
    private val requiredWake = RequiredWakeAcknowledgement(context, onInternalAudioChanged)
    private val completion = WakeCueGate()
    private var watchdog: Runnable? = null
    private var tone: ToneGenerator? = null
    private var toneAudioActive = false
    private var toneCompletion: Runnable? = null
    private var cueSequence = 0L

    fun play(
        generation: Long,
        isCurrent: () -> Boolean,
        onFailure: (diagnostic: String) -> Unit,
        onReady: (tailMs: Long, diagnostic: String) -> Unit
    ) {
        cancel()
        val sequence = cueSequence
        requiredWake.play(
            isCurrent = { cueSequence == sequence && isCurrent() },
            onResult = { played, details ->
                if (cueSequence == sequence && isCurrent()) {
                    if (played) onReady(0L, "Recording wake $generation · $details")
                    else onFailure(details)
                }
            }
        )
    }

    fun playRewindAmount(
        generation: Long,
        isCurrent: () -> Boolean,
        onReady: (tailMs: Long, diagnostic: String) -> Unit
    ) = playCue(
        generation, R.raw.cue_hands_free_rewind_amount, 4_500L,
        "Recording Back amount cue", ToneGenerator.TONE_PROP_ACK, isCurrent, onReady
    )

    fun playContinuation(
        generation: Long,
        retry: Boolean,
        isCurrent: () -> Boolean,
        onReady: (tailMs: Long, diagnostic: String) -> Unit
    ) = playCue(
        generation,
        if (retry) R.raw.cue_voice_command_unclear else R.raw.cue_hands_free_recording_ending,
        8_000L, "Recording continuation question", ToneGenerator.TONE_PROP_ACK, isCurrent
    ) { _, questionDetails ->
        if (isCurrent()) playCue(
            generation, R.raw.cue_hands_free_wake_beep, 1_200L,
            "Recording continuation beep", ToneGenerator.TONE_PROP_ACK, isCurrent
        ) { tailMs, beepDetails -> onReady(tailMs, "$questionDetails · $beepDetails") }
    }

    fun playContinued(
        generation: Long,
        isCurrent: () -> Boolean,
        onReady: (tailMs: Long, diagnostic: String) -> Unit
    ) = playCue(
        generation, R.raw.cue_hands_free_recording_continued, 4_500L,
        "Recording continued acknowledgement", ToneGenerator.TONE_PROP_ACK, isCurrent, onReady
    )

    fun playSuspended(
        generation: Long,
        isCurrent: () -> Boolean,
        onReady: (tailMs: Long, diagnostic: String) -> Unit
    ) = playCue(
        generation, VoiceCommandFeedback.Cue.WAKE_SUSPENDED.resourceId, 2_000L,
        "Recording wake timeout tone", ToneGenerator.TONE_PROP_NACK, isCurrent, onReady
    )

    private fun playCue(
        generation: Long,
        @RawRes resource: Int,
        timeoutMs: Long,
        label: String,
        fallbackTone: Int,
        isCurrent: () -> Boolean,
        onReady: (tailMs: Long, diagnostic: String) -> Unit
    ) {
        cancel()
        if (!isCurrent()) return
        val sequence = cueSequence
        completion.begin(generation)
        fun finish(played: Boolean, reason: String) {
            if (cueSequence != sequence || !completion.complete(generation)) return
            watchdog?.let(main::removeCallbacks)
            watchdog = null
            if (!isCurrent()) {
                prompt.cancel()
                return
            }
            if (played) {
                onReady(80L, "$reason · ${route.description()}")
                return
            }
            prompt.cancel()
            val started = runCatching {
                val stream = route.stream()
                val fallback = ToneGenerator(stream, 100)
                tone = fallback
                toneAudioActive = true
                runCatching { onInternalAudioChanged(true) }
                if (cueSequence != sequence || tone !== fallback || !isCurrent()) return@runCatching false
                if (stream == AudioManager.STREAM_MUSIC) runCatching { onMusicTone(350L) }
                if (cueSequence != sequence || tone !== fallback || !isCurrent()) return@runCatching false
                fallback.startTone(fallbackTone, 300)
            }.getOrDefault(false)
            if (cueSequence != sequence) return
            if (!started || !isCurrent()) {
                releaseTone()
                if (cueSequence == sequence && isCurrent()) {
                    onReady(0L, "$reason · fallback unavailable · ${route.description()}")
                }
                return
            }
            val activeTone = tone
            toneCompletion = Runnable {
                if (cueSequence != sequence || tone !== activeTone) return@Runnable
                toneCompletion = null
                releaseTone()
                // The original 350 ms tone/tail interval has already elapsed.
                // Balance audio activity before a continuation starts its cue.
                if (cueSequence == sequence && isCurrent()) {
                    onReady(0L, "$reason · fallback tone played · ${route.description()}")
                }
            }.also { main.postDelayed(it, 350L) }
        }
        watchdog = Runnable { finish(false, "$label timed out") }
            .also { main.postDelayed(it, timeoutMs) }
        prompt.playResource(
            resource,
            onFinished = { finish(true, "$label played") },
            onFailure = { finish(false, "$label failed") }
        )
    }

    fun cancel() {
        cueSequence++
        requiredWake.cancel()
        completion.cancel()
        watchdog?.let(main::removeCallbacks)
        watchdog = null
        toneCompletion?.let(main::removeCallbacks)
        toneCompletion = null
        prompt.cancel()
        releaseTone()
    }

    private fun releaseTone() {
        val released = tone
        tone = null
        val reported = toneAudioActive
        toneAudioActive = false
        runCatching { released?.release() }
        if (reported) runCatching { onInternalAudioChanged(false) }
    }
}
