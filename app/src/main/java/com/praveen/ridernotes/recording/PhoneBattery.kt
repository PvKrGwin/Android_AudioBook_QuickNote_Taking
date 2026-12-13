package com.praveen.ridernotes.recording

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.praveen.ridernotes.common.DeviceStorage

object PhoneBattery {
    const val recordingBlocked = "Battery low and hence cannot record now."
    const val attachmentBlocked = "Battery low. Connect a charger to add an attachment."

    fun lowPercent(context: Context): Int? = percent(context, onlyWhenUnplugged = true)?.takeIf { it < 5 }

    internal fun percent(context: Context, onlyWhenUnplugged: Boolean = false): Int? {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return null
        return decodePercent(
            level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
            scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 0),
            present = battery.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true),
            plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1),
            onlyWhenUnplugged = onlyWhenUnplugged
        )
    }

    /** Decode one battery broadcast so percentage and power source describe the same sample. */
    internal fun decodePercent(
        level: Int,
        scale: Int,
        present: Boolean,
        plugged: Int,
        onlyWhenUnplugged: Boolean
    ): Int? {
        if (!present) return null
        // Zero explicitly means battery power. Preserve the existing unknown
        // source behavior: no unplugged-only percentage until it is known.
        if (onlyWhenUnplugged && plugged != 0) return null
        if (scale <= 0 || level !in 0..scale) return null
        return (level * 100L / scale).toInt()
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
    const val audioSavedStorageWarning = "Audio saved. Free up device storage to finish saving recording details."

    private val main = Handler(Looper.getMainLooper())
    private var speaker: RecordingAnnouncement? = null

    fun announce(context: Context, message: String, flash: Boolean = true) {
        val app = context.applicationContext
        main.post {
            if (flash) Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            if (speaker != null) return@post
            val cue = when (message) {
                PhoneBattery.recordingBlocked -> RecordingAnnouncement.Cue.LOW_BATTERY
                DeviceStorage.retry -> RecordingAnnouncement.Cue.STORAGE_FULL
                DeviceStorage.recordingStopped -> RecordingAnnouncement.Cue.STORAGE_STOPPED
                audioSavedStorageWarning -> RecordingAnnouncement.Cue.METADATA_STORAGE
                else -> return@post
            }
            val announcement = RecordingAnnouncement(app)
            speaker = announcement
            announcement.play(cue) {
                if (speaker === announcement) speaker = null
            }
        }
    }
}
