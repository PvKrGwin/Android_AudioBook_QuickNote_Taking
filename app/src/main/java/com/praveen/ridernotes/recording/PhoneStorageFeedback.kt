package com.praveen.ridernotes.recording

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.DeviceStorageAlerts

object PhoneStorageFeedback {
    internal fun hasRecordingSpace(context: Context): Boolean = try {
        DeviceStorage.requireSpace(context.filesDir, DeviceStorage.recordingMinimum)
        true
    } catch (_: DeviceStorage.Full) {
        false
    }

    fun rejectRecording(context: Context): Boolean {
        if (hasRecordingSpace(context)) return false
        show(context, recording = true)
        return true
    }

    fun report(context: Context, error: Throwable) {
        if (DeviceStorage.isFull(error)) show(context)
    }

    fun show(context: Context, message: String = DeviceStorage.retry, recording: Boolean = false) {
        DeviceStorageAlerts.show(message)
        val bluetooth = runCatching {
            context.getSystemService(AudioManager::class.java)
                ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
                } == true
        }.getOrDefault(false)
        if (recording || bluetooth) RecordingFeedback.announce(context, message, flash = recording)
    }
}
