package com.praveen.ridernotes.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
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
internal class HandsFreePlaybackAcknowledgement(private val context: Context, private val onFeedback: (String) -> Unit = {}) {
    private val handler = Handler(Looper.getMainLooper())
    private val prompt = RecordingAnnouncement(context, commandCue = true)
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        .setOnAudioFocusChangeListener { }.build()
    private var focusHeld = false
    private var activeHold: HandsFreeMediaHold? = null

    fun announce(cue: VoiceCommandFeedback.Cue, onFinished: () -> Unit) {
        afterTemporaryPause(keepPaused = false) { hold ->
            playCue(hold, cue.resourceId) { played ->
                if (!played) onFeedback("Voice acknowledgement could not play")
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
        releaseFocus()
        val hold = activeHold
        activeHold = null
        if (hold != null) MediaControlGateway.restoreHandsFreeMedia(context, hold)
    }

    private fun afterTemporaryPause(keepPaused: Boolean, onReady: (HandsFreeMediaHold) -> Unit) {
        cancel()
        val hold = MediaControlGateway.holdHandsFreeMedia(context, keepPaused)
        activeHold = hold
        focusHeld = runCatching { audioManager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }.getOrDefault(false)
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
        playCue(hold, cue) { played ->
                if (activeHold !== hold) return@playCue
                if (!played) onFeedback("Voice acknowledgement unavailable; applying command")
                if (CallControlGateway.hasOngoingCall(context) || HandsFreeSession.batteryTooLow(context)) {
                    val result = VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Hands-free command interrupted.")
                    finish(hold, restore = true) { onFinished(result) }
                    return@playCue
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
        }
    }

    private fun reportFailure(
        hold: HandsFreeMediaHold,
        result: VoicePlaybackResult,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        val cue = if (result.status == VoicePlaybackStatus.NO_MEDIA) VoiceCommandFeedback.Cue.NO_MEDIA
            else VoiceCommandFeedback.Cue.MEDIA_ACTION_UNAVAILABLE
        onFeedback(result.message)
        playCue(hold, cue.resourceId) { played ->
            val reported = if (played) result else result.copy(message = result.message + " · voice feedback unavailable")
            finish(hold, restore = true) { onFinished(reported) }
        }
    }

    // Retry once on a cold Bluetooth/audio route instead of treating a playback
    // error as a successful acknowledgement.
    private fun playCue(hold: HandsFreeMediaHold, @RawRes resource: Int, done: (Boolean) -> Unit) {
        fun attempt(retry: Boolean) {
            if (activeHold !== hold) return
            prompt.playResource(resource,
                onFinished = { if (activeHold === hold) done(true) },
                onFailure = {
                    if (activeHold === hold) {
                        if (retry) handler.postDelayed({ attempt(false) }, 200L)
                        else done(false)
                    }
                }
            )
        }
        attempt(true)
    }

    private fun releaseFocus() {
        if (focusHeld) runCatching { audioManager.abandonAudioFocusRequest(focus) }
        focusHeld = false
    }

    private fun finish(hold: HandsFreeMediaHold, restore: Boolean, onFinished: () -> Unit) {
        if (activeHold !== hold) return
        activeHold = null
        releaseFocus()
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
