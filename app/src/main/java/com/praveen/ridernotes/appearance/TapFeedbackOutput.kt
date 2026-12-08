package com.praveen.ridernotes.appearance

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.SoundEffectConstants
import android.view.View
import androidx.annotation.MainThread
import com.praveen.ridernotes.R
import com.praveen.ridernotes.recording.RecordingController

/** One local tick sample shared by the controls in the current app window. */
internal class TapFeedbackOutput(context: Context) {
    private val app = context.applicationContext
    private var pool: SoundPool? = null
    private var fallbackTone: ToneGenerator? = null
    private var sampleId = 0
    private var sampleReady = false
    private var closed = false

    @MainThread
    fun preload() {
        if (closed || pool != null) return
        val soundPool = runCatching {
            SoundPool.Builder()
                .setMaxStreams(3)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .build()
        }.getOrNull() ?: return
        pool = soundPool
        runCatching {
            soundPool.setOnLoadCompleteListener { loadedPool, id, status ->
                if (loadedPool === pool && id == sampleId) sampleReady = status == 0
            }
            sampleId = soundPool.load(app, R.raw.ui_tap_tick, 1)
        }
    }

    @MainThread
    fun play(view: View, soundEnabled: Boolean) {
        if (closed) return
        runCatching {
            if (!view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)) {
                playHapticFallback(view)
            }
        }
        if (!soundEnabled || RecordingController.isRecordingOrStarting ||
            RecordingController.isFinishingRecording
        ) return
        val played = sampleReady && runCatching {
            (pool?.play(sampleId, 1f, 1f, 1, 0, 1f) ?: 0) != 0
        }.getOrDefault(false)
        if (!played && !playMediaFallback()) view.playSoundEffect(SoundEffectConstants.CLICK)
    }

    @MainThread
    fun close() {
        closed = true
        val soundPool = pool
        pool = null
        soundPool?.setOnLoadCompleteListener(null)
        soundPool?.release()
        fallbackTone?.release()
        fallbackTone = null
    }

    private fun playMediaFallback(): Boolean = runCatching {
        // Keep early taps and unavailable samples on media volume too.
        val tone = fallbackTone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 55).also {
            fallbackTone = it
        }
        tone.startTone(ToneGenerator.TONE_PROP_BEEP, 55)
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun playHapticFallback(view: View) {
        if (!view.isAttachedToWindow || !view.isShown || !view.isHapticFeedbackEnabled) return
        if (Settings.System.getInt(app.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 0) == 0) return

        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            app.getSystemService(Vibrator::class.java)
        } ?: return
        if (!vibrator.hasVibrator()) return

        val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
        } else {
            VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        } else {
            vibrator.vibrate(
                effect,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
        }
    }
}
