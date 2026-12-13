package com.praveen.ridernotes.voice

import android.content.Context
import androidx.annotation.RawRes
import com.praveen.ridernotes.R
import com.praveen.ridernotes.recording.RecordingAnnouncement

internal class VoiceCommandFeedback(context: Context) {
    enum class Cue(@RawRes val resourceId: Int) {
        UNCLEAR(R.raw.cue_voice_command_unclear),
        REWIND_AMOUNT(R.raw.cue_hands_free_rewind_amount),
        WAKE_SUSPENDED(R.raw.cue_hands_free_wake_suspended),
        NO_MEDIA(R.raw.cue_voice_no_media),
        NO_RECORDING(R.raw.cue_voice_no_recording),
        RECORD_UNAVAILABLE(R.raw.cue_hands_free_record_unavailable),
        STORAGE_FULL(R.raw.cue_recording_storage_full),
        MEDIA_ACTION_UNAVAILABLE(R.raw.cue_voice_media_action_unavailable),
        SESSION_OPEN(R.raw.cue_voice_session_open),
        SESSION_CLOSE(R.raw.cue_voice_session_close)
    }

    private val announcement = RecordingAnnouncement(context)

    fun play(cue: Cue, onComplete: () -> Unit = {}) =
        announcement.playResource(cue.resourceId, onComplete)

    fun cancel() = announcement.cancel()
}
