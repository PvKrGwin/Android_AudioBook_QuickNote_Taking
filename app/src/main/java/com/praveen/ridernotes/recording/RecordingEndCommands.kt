package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceCommand

/** Record/RecordStandalone never finish an existing recording. */
internal fun isRecordingEndCommand(command: VoiceCommand): Boolean = when (command) {
    VoiceCommand.Stop, VoiceCommand.Pause, VoiceCommand.Play, is VoiceCommand.Rewind -> true
    VoiceCommand.Record, VoiceCommand.RecordStandalone -> false
}

/**
 * Addressed phrases carry their own wake authorization. A bare command must
 * have started in the same still-open recording command window; a delayed
 * decode cannot acquire permission from a later wake.
 */
internal fun recordingEndCommandFromTranscript(
    text: String,
    capturedCommandGeneration: Long? = null,
    currentCommandGeneration: Long? = null
): VoiceCommand? {
    val addressed = VoiceCommand.parse(text)?.takeIf(::isRecordingEndCommand)
    if (addressed != null) return addressed
    if (capturedCommandGeneration == null || capturedCommandGeneration != currentCommandGeneration) return null
    return VoiceCommand.parseAfterWake(text)?.takeIf(::isRecordingEndCommand)
}
