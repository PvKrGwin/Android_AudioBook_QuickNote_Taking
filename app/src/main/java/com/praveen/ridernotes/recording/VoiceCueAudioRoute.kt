package com.praveen.ridernotes.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/** Uses the audible headset route without changing the user's system volume. */
internal class VoiceCueAudioRoute(context: Context) {
    private val manager = context.getSystemService(AudioManager::class.java)

    private fun usesBluetoothCommunication(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        runCatching {
            manager.communicationDevice?.type?.let {
                it == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it == AudioDeviceInfo.TYPE_BLE_HEADSET
            } == true
        }.getOrDefault(false)

    fun usage(): Int = if (usesBluetoothCommunication()) AudioAttributes.USAGE_VOICE_COMMUNICATION
        else AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE

    /** Resolve the actual media output again before changing accepted-wake focus
     * or cue usage. A connected headset alone does not establish its route. */
    fun selectedSpeaker(requirePlayback: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return runCatching {
            if (manager.mode != AudioManager.MODE_NORMAL || usesBluetoothCommunication() ||
                (requirePlayback && !manager.isMusicActive)) return@runCatching false
            val outputs = manager.getAudioDevicesForAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            outputs.isNotEmpty() && outputs.all { it.isSink && it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        }.getOrDefault(false)
    }

    /** Preserve ordinary announcement media routing when no headset mic route is active. */
    fun mediaUsage(): Int = if (usesBluetoothCommunication()) AudioAttributes.USAGE_VOICE_COMMUNICATION
        else AudioAttributes.USAGE_MEDIA

    fun stream(): Int = if (usesBluetoothCommunication()) AudioManager.STREAM_VOICE_CALL
        else AudioManager.STREAM_MUSIC

    fun description(): String {
        val selected = stream()
        val route = if (selected == AudioManager.STREAM_VOICE_CALL) "Bluetooth communication audio" else "media audio"
        val volume = runCatching {
            "${manager.getStreamVolume(selected)}/${manager.getStreamMaxVolume(selected)}"
        }.getOrDefault("unknown")
        return "$route · volume $volume"
    }
}
