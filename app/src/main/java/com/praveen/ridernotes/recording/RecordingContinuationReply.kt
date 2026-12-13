package com.praveen.ridernotes.recording

import java.util.Locale
import com.praveen.ridernotes.voice.VoiceCommand

/** Replies are parsed only inside an announced, bounded continuation window. */
internal enum class RecordingContinuationReply { YES, NO, EXIT, UNCLEAR }

internal fun parseRecordingContinuationReply(text: String): RecordingContinuationReply {
    val words = text.lowercase(Locale.ROOT).replace(Regex("[\\p{P}\\s]+"), " ").trim()
    when (VoiceCommand.parseAfterWake(text)) {
        VoiceCommand.Stop -> return RecordingContinuationReply.NO
        VoiceCommand.ExitHandsFree -> return RecordingContinuationReply.EXIT
        else -> Unit
    }
    return when (words) {
        "yes", "yes please", "yes continue", "yes continue recording" -> RecordingContinuationReply.YES
        "no", "no thanks", "no thank you", "stop", "stop recording", "end", "end recording" -> RecordingContinuationReply.NO
        else -> RecordingContinuationReply.UNCLEAR
    }
}
