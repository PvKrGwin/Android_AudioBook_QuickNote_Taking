package com.praveen.ridernotes.voice

import android.content.Context
import com.praveen.ridernotes.recording.HandsFreeVoiceRange

/** Settings are read at the beginning of each hands-free capture. */
internal object WakeListeningPreferences {
    const val DEFAULT_COMMAND_DBFS = -35
    const val MIN_COMMAND_DBFS = -60
    const val MAX_COMMAND_DBFS = -20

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
        val voiceRange: HandsFreeVoiceRange = HandsFreeVoiceRange.ANY,
        val individualOnly: Boolean = false
    ) {
        val threshold: Float get() = if (highSensitivity) 0.15f else 0.25f
        val effectiveVoiceRange: HandsFreeVoiceRange
            get() = if (personalVoiceEnabled) HandsFreeVoiceRange.ANY else voiceRange
        val requiresEnrolledWake: Boolean get() = personalVoiceEnabled && savedWakesOnly
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences("rider_wake_listening", Context.MODE_PRIVATE)

    fun read(context: Context): Options = preferences(context).let {
        Options(
            individualOnly = it.getBoolean("individual_only", false),
            voiceRange = storedVoiceRange(it.getString("hands_free_pitch_range", null)),
            echoCancelled = it.getBoolean("echo_cancelled", true),
            lowerSpeakerForWake = it.getBoolean("lower_speaker_for_wake", true),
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

    internal fun storedVoiceRange(value: String?): HandsFreeVoiceRange =
        HandsFreeVoiceRange.entries.firstOrNull { it.name == value } ?: HandsFreeVoiceRange.ANY

    fun write(context: Context, options: Options) {
        preferences(context).edit()
            .putBoolean("individual_only", options.individualOnly)
            .putString("hands_free_pitch_range", options.voiceRange.name)
            .putBoolean("echo_cancelled", options.echoCancelled)
            .putBoolean("lower_speaker_for_wake", options.lowerSpeakerForWake)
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
