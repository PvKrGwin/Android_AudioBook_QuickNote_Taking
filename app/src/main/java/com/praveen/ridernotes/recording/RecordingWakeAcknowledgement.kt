package com.praveen.ridernotes.recording

import android.content.Context
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import androidx.annotation.RawRes
import com.praveen.ridernotes.R

/** Main-thread wake cue; recording continues on its existing microphone. */
internal class RecordingWakeAcknowledgement(context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val route = VoiceCueAudioRoute(context)
    private val prompt = RecordingAnnouncement(context, commandCue = true, audioUsage = route::usage)
    private val completion = WakeCueGate()
    private var watchdog: Runnable? = null
    private var tone: ToneGenerator? = null

    fun play(
        generation: Long,
        isCurrent: () -> Boolean,
        onReady: (tailMs: Long, diagnostic: String) -> Unit
    ) = playCue(
        generation, R.raw.cue_hands_free_wake_beep, 1_200L,
        "Recording wake cue", ToneGenerator.TONE_PROP_ACK, isCurrent, onReady
    )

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
        generation, R.raw.cue_hands_free_wake_suspended, 4_500L,
        "Recording wake suspension cue", ToneGenerator.TONE_PROP_NACK, isCurrent, onReady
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
        completion.begin(generation)
        fun finish(played: Boolean, reason: String) {
            if (!completion.complete(generation)) return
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
                tone = ToneGenerator(route.stream(), 100)
                tone?.startTone(fallbackTone, 300) == true
            }.getOrDefault(false)
            val activeTone = tone
            if (activeTone != null) main.postDelayed({
                if (tone === activeTone) releaseTone()
            }, 350L)
            onReady(if (started) 350L else 0L,
                "$reason · ${if (started) "fallback tone started" else "fallback unavailable"} · ${route.description()}")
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
        completion.cancel()
        watchdog?.let(main::removeCallbacks)
        watchdog = null
        prompt.cancel()
        releaseTone()
    }

    private fun releaseTone() {
        runCatching { tone?.release() }
        tone = null
    }
}
