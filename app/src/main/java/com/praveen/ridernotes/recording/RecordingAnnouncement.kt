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
internal class RecordingAnnouncement(context: Context) {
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
    fun play(cue: Cue, onFinished: () -> Unit, onFailure: () -> Unit) {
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
        val prepareTimeout = if (cue == Cue.INDIVIDUAL) INDIVIDUAL_PREPARE_TIMEOUT_MS else PREPARE_TIMEOUT_MS
        main.postDelayed(playback.timeout, prepareTimeout)
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            player.setOnPreparedListener {
                if (active !== playback) return@setOnPreparedListener
                try {
                    val timeout = (it.duration.toLong() + OUTPUT_GRACE_MS)
                        .coerceIn(OUTPUT_GRACE_MS, MAX_CUE_PLAYBACK_MS)
                    it.start()
                    main.removeCallbacks(playback.timeout)
                    main.postDelayed(playback.timeout, timeout)
                } catch (_: RuntimeException) {
                    finish(playback, playback.onFailure)
                }
            }
            player.setOnCompletionListener { finish(playback, playback.onFinished) }
            player.setOnErrorListener { _, _, _ ->
                finish(playback, playback.onFailure)
                true
            }
            requireNotNull(app.resources.openRawResourceFd(cue.resourceId)).use { source ->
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
        playback.player.release()
        notify?.invoke()
    }

    private inner class Playback(
        val player: MediaPlayer,
        val onFinished: () -> Unit,
        val onFailure: () -> Unit
    ) {
        val timeout = Runnable { finish(this, onFailure) }
    }

    private companion object {
        const val PREPARE_TIMEOUT_MS = 800L
        const val INDIVIDUAL_PREPARE_TIMEOUT_MS = 1_500L
        const val OUTPUT_GRACE_MS = 350L
        const val MAX_CUE_PLAYBACK_MS = 4_000L
    }
}
