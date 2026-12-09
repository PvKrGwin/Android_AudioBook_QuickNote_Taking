package com.praveen.ridernotes.appearance

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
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

/** Preloaded tap sounds shared by the controls in the current app window. */
internal class TapFeedbackOutput(context: Context) {
    private val app = context.applicationContext
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private val mediaAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private var pool: SoundPool? = null
    private var fallbackTone: ToneGenerator? = null
    private var sampleId = 0
    private var bluetoothSampleId = 0
    private var deleteSampleId = 0
    private var bluetoothDeleteSampleId = 0
    private var syncChimeId = 0
    private val readySamples = mutableSetOf<Int>()
    private var closed = false

    @MainThread
    fun preload() {
        if (closed || pool != null) return
        val soundPool = runCatching {
            SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(mediaAttributes)
                .build()
        }.getOrNull() ?: return
        pool = soundPool
        runCatching {
            soundPool.setOnLoadCompleteListener { loadedPool, id, status ->
                if (loadedPool === pool && status == 0) readySamples.add(id)
            }
            sampleId = soundPool.load(app, R.raw.ui_tap_tick, 1)
            bluetoothSampleId = soundPool.load(app, R.raw.ui_tap_tick_bluetooth, 1)
            deleteSampleId = soundPool.load(app, R.raw.ui_delete_shatter, 1)
            bluetoothDeleteSampleId = soundPool.load(app, R.raw.ui_delete_shatter_bluetooth, 1)
            syncChimeId = soundPool.load(app, R.raw.ui_sync_complete_chime, 1)
        }
    }

    @MainThread
    fun play(view: View, soundEnabled: Boolean, vibrationEnabled: Boolean) {
        if (closed) return
        if (vibrationEnabled) {
            runCatching {
                if (!view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)) {
                    playHapticFallback(view)
                }
            }
        }
        if (!soundEnabled || !canPlaySound()) return
        val bluetooth = usesBluetoothMediaRoute()
        // The Bluetooth clip gives short taps a lead-in before the regular tick.
        val chosenSample = if (bluetooth && bluetoothSampleId in readySamples) bluetoothSampleId else sampleId
        if (!playSample(chosenSample) && !playMediaFallback(bluetooth)) view.playSoundEffect(SoundEffectConstants.CLICK)
    }

    @MainThread
    fun playDelete(soundEnabled: Boolean) {
        if (!soundEnabled || !canPlaySound()) return
        val bluetooth = usesBluetoothMediaRoute()
        val shatter = if (bluetooth && bluetoothDeleteSampleId in readySamples) {
            bluetoothDeleteSampleId
        } else deleteSampleId
        if (!playSample(shatter)) playMediaFallback(bluetooth)
    }

    @MainThread
    fun playSyncCompletion() {
        if (canPlaySound()) playSample(syncChimeId, volume = .85f, priority = 2)
    }

    private fun canPlaySound(): Boolean =
        !closed && !RecordingController.isRecordingOrStarting && !RecordingController.isFinishingRecording

    private fun playSample(id: Int, volume: Float = 1f, priority: Int = 1): Boolean =
        id in readySamples && runCatching {
            (pool?.play(id, volume, volume, priority, 0, 1f) ?: 0) != 0
        }.getOrDefault(false)

    @MainThread
    fun close() {
        closed = true
        val soundPool = pool
        pool = null
        readySamples.clear()
        soundPool?.setOnLoadCompleteListener(null)
        soundPool?.release()
        fallbackTone?.release()
        fallbackTone = null
    }

    private fun usesBluetoothMediaRoute(): Boolean {
        val manager = audioManager ?: return false
        return runCatching {
            val routed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.getAudioDevicesForAttributes(mediaAttributes)
            } else {
                emptyList()
            }
            val devices = routed.ifEmpty { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).asList() }
            devices.any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                    it.type == AudioDeviceInfo.TYPE_HEARING_AID ||
                    it.type == AudioDeviceInfo.TYPE_BLE_BROADCAST
            }
        }.getOrDefault(false)
    }

    private fun playMediaFallback(bluetooth: Boolean): Boolean = runCatching {
        // Keep early taps and unavailable samples on media volume too.
        val tone = fallbackTone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 55).also {
            fallbackTone = it
        }
        tone.startTone(ToneGenerator.TONE_PROP_BEEP, if (bluetooth) 170 else 55)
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
