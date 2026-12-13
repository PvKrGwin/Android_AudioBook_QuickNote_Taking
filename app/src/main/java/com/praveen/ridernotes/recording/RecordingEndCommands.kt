package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceCommand

/** Record/RecordStandalone never finish an existing recording. */
internal fun isRecordingEndCommand(command: VoiceCommand): Boolean = when (command) {
    VoiceCommand.Stop, VoiceCommand.Pause, VoiceCommand.Play, VoiceCommand.ExitHandsFree,
    VoiceCommand.VolumeUp, VoiceCommand.VolumeDown, is VoiceCommand.Rewind -> true
    VoiceCommand.Record, VoiceCommand.RecordStandalone, VoiceCommand.RequestRewindDuration -> false
}

/**
 * Addressed phrases carry their own wake authorization. A bare command must
 * have started in the same still-open recording command window; a delayed
 * decode cannot acquire permission from a later wake.
 */
internal fun recordingEndCommandFromTranscript(
    text: String,
    capturedCommandGeneration: Long? = null,
    currentCommandGeneration: Long? = null,
    awaitingRewindDuration: Boolean = false,
    includeDurationRequests: Boolean = false
): VoiceCommand? {
    if (awaitingRewindDuration) {
        if (capturedCommandGeneration == null || capturedCommandGeneration != currentCommandGeneration) return null
        return VoiceCommand.parseRewindDuration(text) ?:
            VoiceCommand.parseAfterWake(text)?.takeIf { it == VoiceCommand.Stop }
    }
    fun accepted(command: VoiceCommand): Boolean = isRecordingEndCommand(command) ||
        (includeDurationRequests && command == VoiceCommand.RequestRewindDuration)
    val addressed = VoiceCommand.parse(text)?.takeIf(::accepted)
    if (addressed != null) return addressed
    if (capturedCommandGeneration == null || capturedCommandGeneration != currentCommandGeneration) return null
    return VoiceCommand.parseAfterWake(text)?.takeIf(::accepted)
}

/** Back only needs an amount when the completed note has linked media to rewind. */
internal fun recordingCommandForMediaContext(command: VoiceCommand, linkedMedia: Boolean): VoiceCommand =
    if (command == VoiceCommand.RequestRewindDuration && !linkedMedia) VoiceCommand.Stop else command
