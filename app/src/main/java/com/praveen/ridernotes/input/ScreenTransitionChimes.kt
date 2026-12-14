package com.praveen.ridernotes.input

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import com.praveen.ridernotes.R
import com.praveen.ridernotes.recording.HandsFreeAudioActivityMonitor

/** Short cues owned by the Bluetooth accessibility service and used on its main thread. */
internal class ScreenTransitionChimes {
    private data class PlayingCue(val lease: HandsFreeAudioActivityMonitor.AppAudioLease, val finish: Runnable)
    private val handler = Handler(Looper.getMainLooper())
    private var soundPool: SoundPool? = null
    private var screenOnSoundId = 0
    private var screenOffSoundId = 0
    private val readySounds = mutableSetOf<Int>()
    private val playingCues = mutableMapOf<Int, PlayingCue>()

    @MainThread
    fun preload(context: Context) {
        if (soundPool != null) return
        val pool = runCatching {
            SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .build()
        }.getOrNull() ?: return

        soundPool = pool
        runCatching {
            pool.setOnLoadCompleteListener { source, soundId, status ->
                if (source === soundPool && status == 0) readySounds.add(soundId)
            }
            screenOnSoundId = pool.load(context, R.raw.cue_bluetooth_screen_on, 1)
            screenOffSoundId = pool.load(context, R.raw.cue_bluetooth_screen_off, 1)
        }.onFailure { release() }
    }

    @MainThread
    fun play(screenOn: Boolean, canPlay: () -> Boolean = { true }): Boolean {
        if (!canPlay()) return true
        val pool = soundPool ?: return false
        val soundId = if (screenOn) screenOnSoundId else screenOffSoundId
        if (soundId !in readySounds) return false

        // Navigation usage retains media-route volume while identifying an own
        // sonification separately from external music/audiobook playback.
        val lease = HandsFreeAudioActivityMonitor.beginAppCue(CUE_WINDOW_MS)
        // Beginning a lease refreshes call/media evidence and may end the session
        // or release this SoundPool. Cancellation is handled, not a fallback beep.
        if (!lease.isCurrent() || pool !== soundPool || !canPlay()) {
            lease.close()
            return true
        }
        val stream = runCatching { pool.play(soundId, 1f, 1f, 1, 0, 1f) }.getOrDefault(0)
        if (stream == 0) {
            val cancelled = !lease.isCurrent() || pool !== soundPool || !canPlay()
            lease.close()
            return cancelled
        }
        val finish = Runnable {
            val current = playingCues[stream] ?: return@Runnable
            if (current.lease !== lease) return@Runnable
            playingCues.remove(stream)
            runCatching { pool.stop(stream) }
            lease.close()
        }
        playingCues.put(stream, PlayingCue(lease, finish))?.let { previous ->
            handler.removeCallbacks(previous.finish)
            previous.lease.close()
        }
        handler.postDelayed(finish, CUE_WINDOW_MS)
        return true
    }

    @MainThread
    fun release() {
        val pool = soundPool
        soundPool = null
        readySounds.clear()
        val active = playingCues.values.toList()
        playingCues.clear()
        active.forEach { handler.removeCallbacks(it.finish) }
        runCatching { pool?.setOnLoadCompleteListener(null) }
        runCatching { pool?.release() }
        active.forEach { it.lease.close() }
    }

    private companion object {
        // Both bundled WAVs are 48,000 frames at 48 kHz: exactly one second.
        const val CUE_WINDOW_MS = 1_250L
    }
}
