package com.praveen.ridernotes.recording

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import java.util.Locale

object PhoneBattery {
    const val recordingBlocked = "Battery low and hence cannot record now."
    const val attachmentBlocked = "Battery low. Connect a charger to add an attachment."

    fun lowPercent(context: Context): Int? {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return null
        if (battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) != 0 ||
            !battery.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)
        ) return null
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
        if (scale <= 0 || level !in 0..scale) return null
        return (level * 100L / scale).toInt().takeIf { it < 5 }
    }

    fun rejectRecording(context: Context): Boolean {
        if (lowPercent(context) == null) return false
        RecordingFeedback.announce(context, recordingBlocked)
        return true
    }

    fun rejectAttachment(context: Context): Boolean {
        if (lowPercent(context) == null) return false
        Toast.makeText(context, attachmentBlocked, Toast.LENGTH_SHORT).show()
        return true
    }

}

internal object RecordingFeedback {
    private val main = Handler(Looper.getMainLooper())
    private var speaker: TextToSpeech? = null

    fun announce(context: Context, message: String, flash: Boolean = true) {
        val app = context.applicationContext
        main.post {
            if (flash) Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            if (speaker == null) speak(app, message)
        }
    }

    private fun speak(context: Context, message: String) {
        val engine = TextToSpeech(context) { status ->
            main.post {
                val current = speaker ?: return@post
                if (status != TextToSpeech.SUCCESS) {
                    release(current)
                    return@post
                }
                current.language = Locale.ENGLISH
                current.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) { main.post { release(current) } }
                    @Deprecated("Deprecated in Android")
                    override fun onError(utteranceId: String?) { main.post { release(current) } }
                })
                if (current.speak(message, TextToSpeech.QUEUE_FLUSH, null, "recording-feedback") ==
                    TextToSpeech.ERROR
                ) release(current)
            }
        }
        speaker = engine
        main.postDelayed({ release(engine) }, 10_000)
    }

    private fun release(engine: TextToSpeech) {
        if (speaker !== engine) return
        speaker = null
        engine.shutdown()
    }
}
