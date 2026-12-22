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
import com.praveen.ridernotes.media.MediaControlGateway.TimedRewindRequest
import com.praveen.ridernotes.voice.VoiceCommand
import com.praveen.ridernotes.voice.VoiceCommandFeedback

/** A speaker wake already owns its pause. The descending timeout tone never needs another one. */
internal fun canPauseForHandsFreeCue(
    cue: VoiceCommandFeedback.Cue,
    speakerWake: Boolean,
    playingAtWake: Boolean
): Boolean = cue != VoiceCommandFeedback.Cue.WAKE_SUSPENDED && !speakerWake && playingAtWake

/** Makes an offline voice cue audible without losing the selected media session. */
internal class HandsFreePlaybackAcknowledgement(
    private val context: Context,
    onInternalAudioChanged: (Boolean) -> Unit = {},
    private val onFeedback: (String) -> Unit = {}
) {
    /** Preserve callers that supplied the feedback function as a positional argument. */
    constructor(context: Context, onFeedback: (String) -> Unit) : this(context, {}, onFeedback)

    private val handler = Handler(Looper.getMainLooper())
    private val cueRoute = VoiceCueAudioRoute(context)
    private val prompt = RecordingAnnouncement(context, commandCue = true, audioUsage = cueRoute::usage,
        onInternalAudioChanged = onInternalAudioChanged)
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var focus: AudioFocusRequest? = null
    private var activeHold: HandsFreeMediaHold? = null
    private var activeLease: ControlLease? = null
    private var restoreInterruptedHold = true

    fun announce(
        cue: VoiceCommandFeedback.Cue,
        lease: ControlLease,
        wakeTarget: VoicePlaybackTarget?,
        speakerWake: Boolean,
        onFinished: () -> Unit
    ) {
        if (lease.owner != ControlOwner.HANDS_FREE || !ControlOwnership.isCurrent(lease)) {
            onFinished()
            return
        }
        fun announceWith(hold: HandsFreeMediaHold) {
            // Even MAY_DUCK can pause a new player while the wake's resume is pending.
            playCue(hold, cue.resourceId, takeFocus = hold.pauseRequested) { played ->
                if (!played) onFeedback("Voice acknowledgement could not play")
                finish(hold, restore = hold.pauseRequested, onFinished)
            }
        }
        val target = wakeTarget ?: VoicePlaybackTarget.Unavailable(
            VoicePlaybackResult(VoicePlaybackStatus.NO_MEDIA, "No media at wake")
        )
        val playingAtWake = target is VoicePlaybackTarget.Available && target.wasPlaying
        if (canPauseForHandsFreeCue(cue, speakerWake, playingAtWake)) {
            afterTemporaryPause(lease, keepPaused = false, target = target, onReady = ::announceWith)
            return
        }

        // Keep the normal per-cue cancellation token and retry. Never fetch the current
        // player here. Releasing the lease will settle any original speaker wake pause.
        cancel()
        if (!ControlOwnership.isCurrent(lease)) return
        activeLease = lease
        restoreInterruptedHold = false
        val hold = HandsFreeMediaHold(target, pauseRequested = false, pauseFailure = null, pauseAcknowledgable = false)
        activeHold = hold
        announceWith(hold)
    }

    fun perform(command: VoiceCommand, lease: ControlLease, onFinished: (VoicePlaybackResult) -> Unit) {
        perform(command, lease, target = null, afterRecording = false, onFinished)
    }

    /** Retains the selected item and playing state from before the wake cue took focus. */
    fun perform(
        command: VoiceCommand,
        lease: ControlLease,
        target: VoicePlaybackTarget?,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        perform(command, lease, target, afterRecording = false, onFinished)
    }

    /** The recording's accepted command stays bound to its original media item. */
    fun performForRecordedNote(
        command: VoiceCommand,
        lease: ControlLease,
        target: VoicePlaybackTarget,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        perform(command, lease, target, afterRecording = true, onFinished)
    }

    private fun perform(
        command: VoiceCommand,
        lease: ControlLease,
        target: VoicePlaybackTarget?,
        afterRecording: Boolean,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        if (!ControlOwnership.allows(ControlOwner.HANDS_FREE, ControlAction.PLAYBACK, lease)) {
            onFinished(VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Playback command no longer owns control."))
            return
        }
        if (command == VoiceCommand.VolumeUp || command == VoiceCommand.VolumeDown) {
            performVolume(command == VoiceCommand.VolumeUp, lease, target, onFinished)
            return
        }
        afterTemporaryPause(
            lease, keepPaused = command == VoiceCommand.Pause, target = target,
            afterRecording = afterRecording
        ) { hold ->
            // Capture an intentionally cancelled pending resume in the hold first,
            // so Pause can acknowledge it even when the player is already quiet.
            MediaControlGateway.cancelPendingResumeForPlayback(lease, rewind = command is VoiceCommand.Rewind)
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
                is VoiceCommand.Rewind -> acknowledgeRewind(
                    hold, command.seconds,
                    playAfterRewind = afterRecording || (hold.target as? VoicePlaybackTarget.Available)?.wasPlaying == true,
                    onFinished
                )
                else -> error("Expected a playback command")
            }
        }
    }

    /** Volume restoration finishes before its cue, which never takes the player's audio focus. */
    private fun performVolume(
        increase: Boolean,
        lease: ControlLease,
        target: VoicePlaybackTarget?,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        cancel()
        if (!ControlOwnership.allows(ControlOwner.HANDS_FREE, ControlAction.PLAYBACK, lease)) return
        activeLease = lease
        restoreInterruptedHold = false
        val selected = target ?: MediaControlGateway.voicePlaybackTarget(context, requireIdentifiedPaused = true)
        val hold = HandsFreeMediaHold(selected, pauseRequested = false, pauseFailure = null, pauseAcknowledgable = false)
        activeHold = hold
        if (CallControlGateway.hasOngoingCall(context) || HandsFreeSession.batteryTooLow(context)) {
            finish(hold, restore = false) {
                onFinished(VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Hands-free command interrupted."))
            }
            return
        }
        MediaControlGateway.adjustPlaybackVolume(context, increase, selected, lease) { result ->
            if (!owns(hold)) return@adjustPlaybackVolume
            val cue = when (result.status) {
                VoicePlaybackStatus.SUCCESS -> VoiceCommandFeedback.volumeCue(increase, result.volumeChanged)
                VoicePlaybackStatus.NO_MEDIA -> VoiceCommandFeedback.Cue.NO_MEDIA
                else -> VoiceCommandFeedback.Cue.MEDIA_ACTION_UNAVAILABLE
            }
            onFeedback(result.message)
            // The gateway has already restored and confirmed pre-command playing
            // media. A cue must not pause it again or start originally paused media.
            playCue(hold, cue.resourceId, takeFocus = false) { played ->
                val reported = if (played) result else result.copy(
                    message = result.message + " · voice feedback unavailable"
                )
                finish(hold, restore = false) { onFinished(reported) }
            }
        }
    }

    fun cancel() {
        handler.removeCallbacksAndMessages(null)
        prompt.cancel()
        releaseFocus()
        val hold = activeHold
        val lease = activeLease
        val restore = restoreInterruptedHold
        activeHold = null
        activeLease = null
        restoreInterruptedHold = true
        if (restore && hold != null && lease != null && ControlOwnership.isCurrent(lease)) {
            MediaControlGateway.restoreHandsFreeMedia(context, hold)
        }
    }

    private fun afterTemporaryPause(
        lease: ControlLease,
        keepPaused: Boolean,
        target: VoicePlaybackTarget? = null,
        afterRecording: Boolean = false,
        onReady: (HandsFreeMediaHold) -> Unit
    ) {
        cancel()
        if (!ControlOwnership.isCurrent(lease)) return
        activeLease = lease
        // The recording already paused its linked item. An explicit Pause/Back/
        // Play supersedes automatic restoration even if its cue is interrupted.
        restoreInterruptedHold = !afterRecording && !keepPaused
        val hold = if (target == null) {
            MediaControlGateway.holdHandsFreeMedia(context, keepPaused)
        } else {
            MediaControlGateway.holdHandsFreeMedia(
                context, keepPaused, target, acknowledgeAlreadyPaused = afterRecording
            )
        }
        activeHold = hold
        val deadline = SystemClock.elapsedRealtime() + PAUSE_WAIT_MS
        val pauseCheck = object : Runnable {
            override fun run() {
                if (!owns(hold)) return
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
            playCue(hold, R.raw.cue_hands_free_pausing) { played ->
                if (!owns(hold)) return@playCue
                if (!played) onFeedback("Voice acknowledgement unavailable · checking pause")
                releaseFocus()
                awaitPauseAfterFocus(hold, onFinished)
            }
        }
    }

    private fun acknowledgeRewind(
        hold: HandsFreeMediaHold,
        seconds: Int,
        playAfterRewind: Boolean,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        val lease = activeLease ?: return
        releaseFocus()
        if (CallControlGateway.hasOngoingCall(context) || HandsFreeSession.batteryTooLow(context)) {
            finish(hold, restore = false) {
                onFinished(VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Hands-free command interrupted."))
            }
            return
        }
        // Fix one absolute target before the cue; the player's generic Rewind
        // action cannot express a duration and must not replace this request.
        val request = MediaControlGateway.prepareTimedRewind(context, seconds, hold.target, lease)
        if (request is TimedRewindRequest.Unavailable) {
            reportFailure(hold, request.result, onFinished)
            return
        }
        check(request is TimedRewindRequest.Ready)
        onFeedback("Waiting for the media app to confirm the rewind…")
        MediaControlGateway.executeTimedRewind(context, request) { rewound ->
            if (!owns(hold)) return@executeTimedRewind
            rewound.diagnostic?.let(HandsFreeSession::recordMediaCommandDiagnostic)
            if (rewound.status != VoicePlaybackStatus.SUCCESS) {
                reportFailure(hold, rewound, onFinished)
                return@executeTimedRewind
            }
            onFeedback(rewound.message)
            // Only acknowledge the requested duration once the player reports
            // reaching the target. Near the start, announce a generic rewind.
            val cue = if (request.plan.clampedToStart) R.raw.cue_hands_free_rewinding else rewindCue(seconds)
            playCue(hold, cue, takeFocus = hold.pauseRequested || !request.target.wasPlaying) { played ->
                val reported = if (played) rewound else rewound.copy(
                    message = rewound.message + " · voice feedback unavailable"
                )
                releaseFocus()
                if (CallControlGateway.hasOngoingCall(context) || HandsFreeSession.batteryTooLow(context)) {
                    finish(hold, restore = false) {
                        onFinished(reported.copy(status = VoicePlaybackStatus.FAILED,
                            message = reported.message + " · hands-free command interrupted"))
                    }
                } else if (playAfterRewind) {
                    // The wake cue or amount prompt may already have paused this
                    // item, so this acknowledgement need not own a pause request.
                    // Restore the pre-command intent explicitly and confirm Play.
                    acknowledgePlay(hold) { playing ->
                        onFinished(playing.copy(message = "${reported.message} · ${playing.message}",
                            diagnostic = reported.diagnostic))
                    }
                } else {
                    finish(hold, restore = true) { onFinished(reported) }
                }
            }
        }
    }

    private fun acknowledgePlay(hold: HandsFreeMediaHold, onFinished: (VoicePlaybackResult) -> Unit) {
        val lease = activeLease ?: return
        val target = hold.target
        val failure = MediaControlGateway.handsFreePlayFailure(context, target, lease)
        if (failure != null) {
            reportFailure(hold, failure, onFinished)
        } else {
            // Give the media app its focus back before asking it to start. A
            // successful transport dispatch is only a request, not confirmation.
            releaseFocus()
            val requested = runCatching {
                MediaControlGateway.resumeHandsFreeMedia(context, target, lease)
            }.getOrElse {
                VoicePlaybackResult(VoicePlaybackStatus.FAILED, "The media command could not finish.")
            }
            if (requested.status != VoicePlaybackStatus.SUCCESS) {
                reportFailure(hold, requested, onFinished)
                return
            }
            onFeedback("Waiting for the media app to start playback…")
            awaitPlaybackStart(hold, lease, onFinished)
        }
    }

    private fun awaitPlaybackStart(
        hold: HandsFreeMediaHold,
        lease: ControlLease,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        val confirmation = PlaybackStartConfirmation(SystemClock.elapsedRealtime())
        val check = object : Runnable {
            override fun run() {
                if (!owns(hold)) return
                if (CallControlGateway.hasOngoingCall(context) || HandsFreeSession.batteryTooLow(context)) {
                    val result = VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Hands-free command interrupted.")
                    finish(hold, restore = false) { onFinished(result) }
                    return
                }
                val observed = MediaControlGateway.confirmedHandsFreePlayback(context, hold.target, lease)
                if (observed != null && observed.status != VoicePlaybackStatus.SUCCESS) {
                    reportFailure(hold, observed, onFinished)
                    return
                }
                when (confirmation.observe(observed != null, SystemClock.elapsedRealtime())) {
                    PlaybackStartConfirmation.Result.WAITING -> handler.postDelayed(this, PLAY_CHECK_MS)
                    PlaybackStartConfirmation.Result.TIMED_OUT -> reportFailure(
                        hold,
                        VoicePlaybackResult(VoicePlaybackStatus.FAILED, "The media app did not confirm that playback started."),
                        onFinished
                    )
                    PlaybackStartConfirmation.Result.CONFIRMED -> {
                        val result = checkNotNull(observed)
                        // Playback has already started. Do not steal its focus
                        // again merely to say Playing; some audiobook apps pause
                        // on any transient focus loss instead of ducking.
                        playCue(hold, R.raw.cue_hands_free_playing, takeFocus = false) { played ->
                            val reported = if (played) result else result.copy(
                                message = result.message + " · voice feedback unavailable"
                            )
                            finish(hold, restore = false) { onFinished(reported) }
                        }
                    }
                }
            }
        }
        check.run()
    }

    private fun awaitPauseAfterFocus(
        hold: HandsFreeMediaHold,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        val lease = activeLease ?: return
        val confirmation = PlaybackPauseConfirmation(SystemClock.elapsedRealtime())
        val check = object : Runnable {
            override fun run() {
                if (!owns(hold)) return
                if (CallControlGateway.hasOngoingCall(context) || HandsFreeSession.batteryTooLow(context)) {
                    val result = VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Hands-free command interrupted.")
                    finish(hold, restore = false) { onFinished(result) }
                    return
                }
                val observed = MediaControlGateway.confirmedHandsFreePause(context, hold, lease)
                if (observed != null && observed.status != VoicePlaybackStatus.SUCCESS) {
                    reportFailure(hold, observed, onFinished)
                    return
                }
                when (confirmation.observe(observed != null, SystemClock.elapsedRealtime())) {
                    PlaybackPauseConfirmation.Step.CONFIRMED -> {
                        finish(hold, restore = false) { onFinished(checkNotNull(observed)) }
                        return
                    }
                    PlaybackPauseConfirmation.Step.TIMED_OUT -> {
                        reportFailure(hold, VoicePlaybackResult(VoicePlaybackStatus.FAILED,
                            "The player did not stay paused after the cue."), onFinished)
                        return
                    }
                    PlaybackPauseConfirmation.Step.PAUSE_AGAIN -> {
                        val retry = MediaControlGateway.completeHandsFreePause(context, hold)
                        if (retry.status != VoicePlaybackStatus.SUCCESS) {
                            reportFailure(hold, retry, onFinished)
                            return
                        }
                    }
                    PlaybackPauseConfirmation.Step.WAIT -> Unit
                }
                handler.postDelayed(this, PAUSE_CHECK_MS)
            }
        }
        check.run()
    }

    private fun reportFailure(
        hold: HandsFreeMediaHold,
        result: VoicePlaybackResult,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        result.diagnostic?.let(HandsFreeSession::recordMediaCommandDiagnostic)
        val cue = if (result.status == VoicePlaybackStatus.NO_MEDIA) VoiceCommandFeedback.Cue.NO_MEDIA
            else VoiceCommandFeedback.Cue.MEDIA_ACTION_UNAVAILABLE
        onFeedback(result.message)
        // A seek-only player may have stayed playing because it cannot safely
        // pause/resume. Do not pause it indirectly merely to explain a failure.
        val takeFocus = hold.pauseRequested || (hold.target as? VoicePlaybackTarget.Available)?.wasPlaying != true
        playCue(hold, cue.resourceId, takeFocus = takeFocus) { played ->
            val reported = if (played) result else result.copy(message = result.message + " · voice feedback unavailable")
            finish(hold, restore = true) { onFinished(reported) }
        }
    }

    // Retry once on a cold Bluetooth/audio route instead of treating a playback
    // error as a successful acknowledgement.
    private fun playCue(
        hold: HandsFreeMediaHold,
        @RawRes resource: Int,
        takeFocus: Boolean = true,
        done: (Boolean) -> Unit
    ) {
        if (!owns(hold)) return
        if (takeFocus) acquireFocus() else releaseFocus()
        HandsFreeSession.updateDiagnostics("Voice acknowledgement · ${cueRoute.description()}")
        fun attempt(retry: Boolean) {
            if (!owns(hold)) return
            prompt.playResource(resource,
                onFinished = { if (owns(hold)) done(true) },
                onFailure = {
                    if (owns(hold)) {
                        if (retry) handler.postDelayed({ attempt(false) }, 200L)
                        else done(false)
                    }
                }
            )
        }
        attempt(true)
    }

    private fun acquireFocus() {
        if (focus != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(cueRoute.usage()).build())
            .setOnAudioFocusChangeListener { }.build()
        if (runCatching { audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
                .getOrDefault(false)) focus = request
    }

    private fun releaseFocus() {
        focus?.let { request -> runCatching { audioManager.abandonAudioFocusRequest(request) } }
        focus = null
    }

    private fun finish(hold: HandsFreeMediaHold, restore: Boolean, onFinished: () -> Unit) {
        if (!owns(hold)) return
        val restoreMedia = restore && restoreInterruptedHold
        activeHold = null
        activeLease = null
        restoreInterruptedHold = true
        releaseFocus()
        if (restoreMedia) MediaControlGateway.restoreHandsFreeMedia(context, hold)
        onFinished()
    }

    private fun owns(hold: HandsFreeMediaHold): Boolean = activeHold === hold &&
        activeLease?.let(ControlOwnership::isCurrent) == true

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
        const val PLAY_CHECK_MS = 75L
    }
}

