package com.praveen.ridernotes.input

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import androidx.annotation.MainThread
import com.praveen.ridernotes.R

/** Short cues owned by the Bluetooth accessibility service and used on its main thread. */
internal class ScreenTransitionChimes {
    private var soundPool: SoundPool? = null
    private var screenOnSoundId = 0
    private var screenOffSoundId = 0
    private val readySounds = mutableSetOf<Int>()

    @MainThread
    fun preload(context: Context) {
        if (soundPool != null) return
        val pool = runCatching {
            SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setLegacyStreamType(AudioManager.STREAM_MUSIC)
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
    fun play(screenOn: Boolean): Boolean {
        val pool = soundPool ?: return false
        val soundId = if (screenOn) screenOnSoundId else screenOffSoundId
        if (soundId !in readySounds) return false

        // The samples contain the cue levels. The media stream applies the device volume.
        return runCatching { pool.play(soundId, 1f, 1f, 1, 0, 1f) != 0 }.getOrDefault(false)
    }

    @MainThread
    fun release() {
        val pool = soundPool ?: return
        soundPool = null
        readySounds.clear()
        runCatching { pool.setOnLoadCompleteListener(null) }
        runCatching { pool.release() }
    }
}
