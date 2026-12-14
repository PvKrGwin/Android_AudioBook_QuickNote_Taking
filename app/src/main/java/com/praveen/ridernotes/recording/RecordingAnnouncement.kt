package com.praveen.ridernotes.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.annotation.RawRes
import com.praveen.ridernotes.R

/** Plays local speech cues without waiting for a phone text-to-speech engine. */
internal class RecordingAnnouncement(
    context: Context,
    private val commandCue: Boolean = false,
    private val audioUsage: () -> Int = { AudioAttributes.USAGE_MEDIA },
    private val onInternalAudioChanged: (Boolean) -> Unit = {}
) {
    enum class Cue(@RawRes val resourceId: Int) {
        INDIVIDUAL(R.raw.cue_start_individual),
        MEDIA(R.raw.cue_start_media),
        TOPIC(R.raw.cue_start_topic),
        ENDED(R.raw.cue_recording_ended),
        LOW_BATTERY(R.raw.cue_recording_low_battery),
        STORAGE_FULL(R.raw.cue_recording_storage_full),
        STORAGE_STOPPED(R.raw.cue_recording_storage_stopped),
        METADATA_STORAGE(R.raw.cue_recording_metadata_storage)
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var active: Playback? = null

    @MainThread
    fun play(cue: Cue, onFinished: () -> Unit) = play(cue, onFinished, onFinished)

    @MainThread
    fun play(cue: Cue, onFinished: () -> Unit, onFailure: () -> Unit) =
        playResource(cue.resourceId, onFinished, onFailure, standaloneStart = cue == Cue.INDIVIDUAL)

    @MainThread
    fun playResource(@RawRes resourceId: Int, onFinished: () -> Unit) =
        playResource(resourceId, onFinished, onFinished)

    @MainThread
    fun playResource(@RawRes resourceId: Int, onFinished: () -> Unit, onFailure: () -> Unit) =
        playResource(resourceId, onFinished, onFailure, standaloneStart = false)

    private fun playResource(
        @RawRes resourceId: Int,
        onFinished: () -> Unit,
        onFailure: () -> Unit,
        standaloneStart: Boolean
    ) {
        cancel()
        val player = try {
            MediaPlayer()
        } catch (_: RuntimeException) {
            onFailure()
            return
        }
        val playback = Playback(player, onFinished, onFailure)
        active = playback
        // Standalone startup requires the cue, so allow a cold audio route time to prepare.
        val prepareTimeout = when {
            standaloneStart -> INDIVIDUAL_PREPARE_TIMEOUT_MS
            commandCue -> 2500L
            else -> PREPARE_TIMEOUT_MS
        }
        main.postDelayed(playback.timeout, prepareTimeout)
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(audioUsage())
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            // Prompt gain belongs to this player; never raise a shared stream.
            player.setVolume(1f, 1f)
            player.setOnPreparedListener {
                if (active !== playback) return@setOnPreparedListener
                try {
                    val timeout = if (standaloneStart) {
                        val durationMs = runCatching { it.duration.toLong() }
                            .getOrDefault(INDIVIDUAL_CLIP_DURATION_MS)
                        durationMs.coerceIn(INDIVIDUAL_CLIP_DURATION_MS, MAX_CUE_PLAYBACK_MS) +
                            INDIVIDUAL_OUTPUT_GRACE_MS
                    } else {
                        (it.duration.toLong() + if (commandCue) 1500L else OUTPUT_GRACE_MS)
                            .coerceIn(OUTPUT_GRACE_MS, if (commandCue) 8000L else MAX_CUE_PLAYBACK_MS)
                    }
                    playback.internalAudioActive = true
                    runCatching { onInternalAudioChanged(true) }
                    // A monitor callback may end the session and cancel this cue.
                    if (active !== playback) return@setOnPreparedListener
                    it.start()
                    playback.standalonePlaybackStarted = standaloneStart
                    main.removeCallbacks(playback.timeout)
                    main.postDelayed(playback.timeout, timeout)
                } catch (_: RuntimeException) {
                    finish(playback, playback.onFailure)
                }
            }
            player.setOnCompletionListener { finish(playback, playback.onFinished) }
            player.setOnErrorListener { _, _, _ ->
                // After a successful standalone start, leave the full cue and
                // output grace before handing off to recording on an output error.
                if (!playback.standalonePlaybackStarted) finish(playback, playback.onFailure)
                true
            }
            requireNotNull(app.resources.openRawResourceFd(resourceId)).use { source ->
                player.setDataSource(source.fileDescriptor, source.startOffset, source.length)
            }
            player.prepareAsync()
        } catch (_: Exception) {
            finish(playback, playback.onFailure)
        }
    }

    @MainThread
    fun cancel() {
        active?.let { finish(it, null) }
    }

    private fun finish(playback: Playback, notify: (() -> Unit)?) {
        if (playback !== active) return
        active = null
        main.removeCallbacks(playback.timeout)
        runCatching { playback.player.release() }
        if (playback.internalAudioActive) {
            playback.internalAudioActive = false
            // End before a completion can synchronously start another cue. The
            // activity monitor owns the bounded post-release drain allowance.
            runCatching { onInternalAudioChanged(false) }
        }
        notify?.invoke()
    }

    private inner class Playback(
        val player: MediaPlayer,
        val onFinished: () -> Unit,
        val onFailure: () -> Unit
    ) {
        var standalonePlaybackStarted = false
        var internalAudioActive = false
        val timeout = Runnable {
            // After a successful standalone start, allow the full clip and output
            // grace even if Android never delivers the completion event.
            finish(this, if (standalonePlaybackStarted) onFinished else onFailure)
        }
    }

    private companion object {
        const val PREPARE_TIMEOUT_MS = 800L
        const val INDIVIDUAL_PREPARE_TIMEOUT_MS = 1_500L
        const val OUTPUT_GRACE_MS = 350L
        // Rounded up from cue_start_individual.wav for devices missing duration metadata.
        const val INDIVIDUAL_CLIP_DURATION_MS = 1_900L
        const val INDIVIDUAL_OUTPUT_GRACE_MS = 1_500L
        const val MAX_CUE_PLAYBACK_MS = 4_000L
    }
}

