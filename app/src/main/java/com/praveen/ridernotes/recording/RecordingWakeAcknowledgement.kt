package com.praveen.ridernotes.recording

import android.content.Context
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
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
                tone?.startTone(ToneGenerator.TONE_PROP_ACK, 300) == true
            }.getOrDefault(false)
            val activeTone = tone
            if (activeTone != null) main.postDelayed({
                if (tone === activeTone) releaseTone()
            }, 350L)
            onReady(if (started) 350L else 0L,
                "$reason · ${if (started) "fallback tone started" else "fallback unavailable"} · ${route.description()}")
        }
        watchdog = Runnable { finish(false, "Recording wake cue timed out") }
            .also { main.postDelayed(it, 1_200L) }
        prompt.playResource(
            R.raw.cue_hands_free_wake_beep,
            onFinished = { finish(true, "Recording wake cue played") },
            onFailure = { finish(false, "Recording wake cue failed") }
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
