package com.praveen.ridernotes.voice

import android.content.Context

/** Settings are read at the beginning of each hands-free capture. */
internal object WakeListeningPreferences {
    const val DEFAULT_COMMAND_DBFS = -35
    const val MIN_COMMAND_DBFS = -60
    const val MAX_COMMAND_DBFS = -20
    const val DEFAULT_SPEAKER_WAKE_DBFS = -45
    const val MIN_SPEAKER_WAKE_DBFS = -60
    const val MAX_SPEAKER_WAKE_DBFS = -20

    data class Options(
        val echoCancelled: Boolean = true,
        val highSensitivity: Boolean = false,
        val pauseForWeakBluetooth: Boolean = false,
        val exitInPocket: Boolean = false,
        val minimumCommandDbfs: Int = DEFAULT_COMMAND_DBFS,
        val personalVoiceEnabled: Boolean = false,
        val personalVoiceThreshold: Int = VOICE_SIGNATURE_DEFAULT_THRESHOLD,
        val beamforming: Boolean = false,
        val googleCommands: Boolean = true,
        val savedWakesOnly: Boolean = false,
        val pocketBluetoothMic: Boolean = true,
        val lowerSpeakerForWake: Boolean = true,
        val pocketOnScreenOff: Boolean = false,
        val filterSpeakerWakeLevel: Boolean = false,
        val minimumSpeakerWakeDbfs: Int = DEFAULT_SPEAKER_WAKE_DBFS
    ) {
        val threshold: Float get() = if (highSensitivity) 0.15f else 0.25f
        val requiresEnrolledWake: Boolean get() = personalVoiceEnabled && savedWakesOnly
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences("rider_wake_listening", Context.MODE_PRIVATE)

    fun read(context: Context): Options = preferences(context).let {
        Options(
            echoCancelled = it.getBoolean("echo_cancelled", true),
            lowerSpeakerForWake = it.getBoolean("lower_speaker_for_wake", true),
            filterSpeakerWakeLevel = it.getBoolean("filter_speaker_wake_level", false),
            minimumSpeakerWakeDbfs = it.getInt("minimum_speaker_wake_dbfs", DEFAULT_SPEAKER_WAKE_DBFS)
                .coerceIn(MIN_SPEAKER_WAKE_DBFS, MAX_SPEAKER_WAKE_DBFS),
            highSensitivity = it.getBoolean("high_sensitivity", false),
            pauseForWeakBluetooth = it.getBoolean("pause_for_weak_bluetooth", false),
            // Retain the original key so an existing pocket preference survives the rename.
            exitInPocket = it.getBoolean("pause_in_pocket", false),
            pocketOnScreenOff = it.getBoolean("pocket_on_screen_off", false),
            // Existing opt-ins already used a headset. The master switch remains off by default.
            pocketBluetoothMic = it.getBoolean("pocket_bluetooth_mic", true),
            minimumCommandDbfs = it.getInt("minimum_command_dbfs", DEFAULT_COMMAND_DBFS)
                .coerceIn(MIN_COMMAND_DBFS, MAX_COMMAND_DBFS),
            beamforming = it.getBoolean("beamforming", false),
            googleCommands = it.getBoolean("google_commands", true),
            savedWakesOnly = it.getBoolean("saved_wakes_only", false),
            personalVoiceEnabled = it.getBoolean("personal_voice_enabled", false),
            personalVoiceThreshold = it.getInt("personal_voice_threshold", VOICE_SIGNATURE_DEFAULT_THRESHOLD)
                .coerceIn(VOICE_SIGNATURE_MIN_THRESHOLD, VOICE_SIGNATURE_MAX_THRESHOLD)
        )
    }

    fun write(context: Context, options: Options) {
        preferences(context).edit()
            .putBoolean("echo_cancelled", options.echoCancelled)
            .putBoolean("lower_speaker_for_wake", options.lowerSpeakerForWake)
            .putBoolean("filter_speaker_wake_level", options.filterSpeakerWakeLevel)
            .putInt("minimum_speaker_wake_dbfs",
                options.minimumSpeakerWakeDbfs.coerceIn(MIN_SPEAKER_WAKE_DBFS, MAX_SPEAKER_WAKE_DBFS))
            .putBoolean("high_sensitivity", options.highSensitivity)
            .putBoolean("pause_for_weak_bluetooth", options.pauseForWeakBluetooth)
            .putBoolean("pause_in_pocket", options.exitInPocket)
            .putBoolean("pocket_on_screen_off", options.pocketOnScreenOff)
            .putBoolean("pocket_bluetooth_mic", options.pocketBluetoothMic)
            .putInt("minimum_command_dbfs", options.minimumCommandDbfs.coerceIn(MIN_COMMAND_DBFS, MAX_COMMAND_DBFS))
            .putBoolean("beamforming", options.beamforming)
            .putBoolean("google_commands", options.googleCommands)
            .putBoolean("saved_wakes_only", options.savedWakesOnly)
            .putBoolean("personal_voice_enabled", options.personalVoiceEnabled)
            .putInt("personal_voice_threshold", options.personalVoiceThreshold.coerceIn(VOICE_SIGNATURE_MIN_THRESHOLD, VOICE_SIGNATURE_MAX_THRESHOLD))
            .apply()
    }
}
