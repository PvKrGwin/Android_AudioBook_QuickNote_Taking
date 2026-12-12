package com.praveen.ridernotes.recording

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RawRes
import com.praveen.ridernotes.R
import com.praveen.ridernotes.call.CallControlGateway
import com.praveen.ridernotes.media.MediaControlGateway
import com.praveen.ridernotes.media.MediaControlGateway.HandsFreeMediaHold
import com.praveen.ridernotes.media.MediaControlGateway.VoicePlaybackResult
import com.praveen.ridernotes.media.MediaControlGateway.VoicePlaybackStatus
import com.praveen.ridernotes.media.MediaControlGateway.VoicePlaybackTarget
import com.praveen.ridernotes.media.MediaControlGateway.VoiceRewindAction
import com.praveen.ridernotes.voice.VoiceCommand
import com.praveen.ridernotes.voice.VoiceCommandFeedback

/** Makes an offline voice cue audible without losing the selected media session. */
internal class HandsFreePlaybackAcknowledgement(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private val prompt = RecordingAnnouncement(context)
    private var activeHold: HandsFreeMediaHold? = null

    fun announce(cue: VoiceCommandFeedback.Cue, onFinished: () -> Unit) {
        afterTemporaryPause(keepPaused = false) { hold ->
            prompt.playResource(cue.resourceId) {
                finish(hold, restore = true, onFinished)
            }
        }
    }

    fun perform(command: VoiceCommand, onFinished: (VoicePlaybackResult) -> Unit) {
        afterTemporaryPause(keepPaused = command == VoiceCommand.Pause) { hold ->
            val target = hold.target
            if (target is VoicePlaybackTarget.Unavailable) {
                reportFailure(hold, target.result, onFinished)
                return@afterTemporaryPause
            }
            if (hold.pauseRequested && MediaControlGateway.handsFreeMediaIsStillPlaying(context, hold)) {
                val result = VoicePlaybackResult(VoicePlaybackStatus.FAILED, "The media app did not pause for the acknowledgement.")
                reportFailure(hold, result, onFinished)
                return@afterTemporaryPause
            }
            when (command) {
                VoiceCommand.Pause -> acknowledgePause(hold, onFinished)
                VoiceCommand.Play -> acknowledgePlay(hold, onFinished)
                is VoiceCommand.Rewind -> acknowledgeRewind(hold, command.seconds, onFinished)
                else -> error("Expected a playback command")
            }
        }
    }

    fun cancel() {
        handler.removeCallbacksAndMessages(null)
        prompt.cancel()
        val hold = activeHold
        activeHold = null
        if (hold != null) MediaControlGateway.restoreHandsFreeMedia(context, hold)
    }

    private fun afterTemporaryPause(keepPaused: Boolean, onReady: (HandsFreeMediaHold) -> Unit) {
        cancel()
        val hold = MediaControlGateway.holdHandsFreeMedia(context, keepPaused)
        activeHold = hold
        val deadline = SystemClock.elapsedRealtime() + PAUSE_WAIT_MS
        val pauseCheck = object : Runnable {
            override fun run() {
                if (activeHold !== hold) return
                if (hold.pauseRequested && SystemClock.elapsedRealtime() < deadline &&
                    MediaControlGateway.handsFreeMediaIsStillPlaying(context, hold)
                ) {
                    handler.postDelayed(this, PAUSE_CHECK_MS)
                } else {
                    onReady(hold)
                }
            }
        }
        pauseCheck.run()
    }

    private fun acknowledgePause(hold: HandsFreeMediaHold, onFinished: (VoicePlaybackResult) -> Unit) {
        val failure = hold.pauseFailure
        if (failure != null) {
            reportFailure(hold, failure, onFinished)
        } else if (!hold.pauseAcknowledgable) {
            reportFailure(hold, VoicePlaybackResult(VoicePlaybackStatus.NO_MEDIA, "No media playing"), onFinished)
        } else {
            runAfterCue(hold, R.raw.cue_hands_free_pausing, restore = false, onFinished) {
                MediaControlGateway.completeHandsFreePause(context, hold)
            }
        }
    }

    private fun acknowledgeRewind(hold: HandsFreeMediaHold, seconds: Int, onFinished: (VoicePlaybackResult) -> Unit) {
        val target = hold.target
        val action = MediaControlGateway.handsFreeRewindAction(context, target)
        when (action) {
            VoiceRewindAction.UNSUPPORTED -> reportFailure(
                hold,
                VoicePlaybackResult(VoicePlaybackStatus.UNSUPPORTED, "The media app does not expose rewind control."),
                onFinished
            )
            VoiceRewindAction.SEEK, VoiceRewindAction.PLAYER_DEFAULT -> {
                val cue = if (action == VoiceRewindAction.SEEK) rewindCue(seconds) else R.raw.cue_hands_free_rewinding
                runAfterCue(hold, cue, restore = true, onFinished) {
                    MediaControlGateway.rewindHandsFreeMedia(context, seconds, target, action)
                }
            }
        }
    }

    private fun acknowledgePlay(hold: HandsFreeMediaHold, onFinished: (VoicePlaybackResult) -> Unit) {
        val target = hold.target
        val failure = MediaControlGateway.handsFreePlayFailure(context, target)
        if (failure != null) {
            reportFailure(hold, failure, onFinished)
        } else {
            runAfterCue(hold, R.raw.cue_hands_free_playing, restore = false, onFinished) {
                MediaControlGateway.resumeHandsFreeMedia(context, target)
            }
        }
    }

    private fun runAfterCue(
        hold: HandsFreeMediaHold,
        @RawRes cue: Int,
        restore: Boolean,
        onFinished: (VoicePlaybackResult) -> Unit,
        operation: () -> VoicePlaybackResult
    ) {
        prompt.playResource(
            cue,
            onFinished = {
                if (activeHold !== hold) return@playResource
                if (CallControlGateway.hasOngoingCall(context) || HandsFreeSession.batteryTooLow(context)) {
                    val result = VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Hands-free command interrupted.")
                    finish(hold, restore = true) { onFinished(result) }
                    return@playResource
                }
                val result = operation()
                when {
                    result.status == VoicePlaybackStatus.SUCCESS -> finish(hold, restore) { onFinished(result) }
                    result.canUseDefaultRewind -> runAfterCue(
                        hold, R.raw.cue_hands_free_rewinding, restore = true, onFinished
                    ) {
                        MediaControlGateway.rewindHandsFreeMedia(context, null, hold.target, VoiceRewindAction.PLAYER_DEFAULT)
                    }
                    else -> reportFailure(hold, result, onFinished)
                }
            },
            onFailure = {
                val result = VoicePlaybackResult(VoicePlaybackStatus.FAILED, "The command acknowledgement could not play.")
                finish(hold, restore = true) { onFinished(result) }
            }
        )
    }

    private fun reportFailure(
        hold: HandsFreeMediaHold,
        result: VoicePlaybackResult,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        val cue = if (result.status == VoicePlaybackStatus.NO_MEDIA) VoiceCommandFeedback.Cue.NO_MEDIA
            else VoiceCommandFeedback.Cue.MEDIA_ACTION_UNAVAILABLE
        prompt.playResource(cue.resourceId) { finish(hold, restore = true) { onFinished(result) } }
    }

    private fun finish(hold: HandsFreeMediaHold, restore: Boolean, onFinished: () -> Unit) {
        if (activeHold !== hold) return
        activeHold = null
        if (restore) MediaControlGateway.restoreHandsFreeMedia(context, hold)
        onFinished()
    }

    @RawRes
    private fun rewindCue(seconds: Int): Int = when (seconds) {
        10 -> R.raw.cue_hands_free_rewinding_10
        20 -> R.raw.cue_hands_free_rewinding_20
        30 -> R.raw.cue_hands_free_rewinding_30
        40 -> R.raw.cue_hands_free_rewinding_40
        50 -> R.raw.cue_hands_free_rewinding_50
        60 -> R.raw.cue_hands_free_rewinding_60
        else -> R.raw.cue_hands_free_rewinding
    }

    private companion object {
        const val PAUSE_WAIT_MS = 1_500L
        const val PAUSE_CHECK_MS = 75L
    }
}
