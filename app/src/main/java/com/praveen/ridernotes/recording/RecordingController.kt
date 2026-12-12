package com.praveen.ridernotes.recording

import com.praveen.ridernotes.common.DeviceStorage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.praveen.ridernotes.media.MediaControlGateway
import com.praveen.ridernotes.cloud.CloudSyncManager
import com.praveen.ridernotes.cloud.SyncRevisionStore

object RecordingController {
    private enum class State { IDLE, PREPARING, RECORDING, FINISHING }
    private enum class NoteStart(val voiceControlled: Boolean, val standalone: Boolean = false) {
        STANDARD(false),
        VOICE_MEDIA(true),
        VOICE_STANDALONE(true, standalone = true)
    }

    @Volatile
    private var state = State.IDLE

    val isRecordingOrStarting: Boolean
        get() = state == State.PREPARING || state == State.RECORDING

    internal val isMicrophoneRecording: Boolean
        get() = state == State.RECORDING

    internal val isFinishingRecording: Boolean
        get() = state == State.FINISHING

    @Volatile
    private var voiceControlled = false

    internal val isVoiceRecordingActive: Boolean
        get() = voiceControlled && isRecordingOrStarting

    @Volatile
    var isExtensionWindowOpen: Boolean = false
        internal set

    @Volatile
    var topicRecordingStartedAtElapsedMs: Long? = null
        internal set

    @Volatile
    private var recordingRequestedAtElapsedMs: Long = 0L

    @Volatile
    private var deferredNoteStart: NoteStart? = null

    fun start(context: Context): String = start(context, NoteStart.STANDARD)

    internal fun startVoice(
        context: Context,
        standalone: Boolean = false,
        voiceCommandMedia: MediaControlGateway.VoiceCommandMedia? = null,
        assistantSessionId: String? = null
    ): String = start(
        context,
        if (standalone) NoteStart.VOICE_STANDALONE else NoteStart.VOICE_MEDIA,
        voiceCommandMedia,
        assistantSessionId
    )

    private fun start(
        context: Context,
        noteStart: NoteStart,
        voiceCommandMedia: MediaControlGateway.VoiceCommandMedia? = null,
        assistantSessionId: String? = null
    ): String {
        if (isRecordingOrStarting) return "Recording is already active"
        if (isFinishingRecording) return "Recording is finishing"
        if (PhoneBattery.rejectRecording(context)) return PhoneBattery.recordingBlocked
        if (PhoneStorageFeedback.rejectRecording(context)) return DeviceStorage.retry
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return "Microphone permission required"
        }
        if (noteStart.voiceControlled && !VoiceStopDetector.isSupported(context)) {
            return "Offline voice stop is unavailable on this device. Use Rider Record to start a standard note."
        }
        if (deferredNoteStart != null) {
            if (SyncRevisionStore.pendingRemote(context) == null) {
                return resumeDeferredStart(context) ?: "Deferred recording context is no longer available"
            }
            openRiderNotesForCloudReview(context)
            return "Recording is waiting for the cloud-version review"
        }

        val mediaContext = MediaControlGateway.prepareForVoiceNote(
            context,
            forceStandalone = noteStart.standalone,
            voiceCommandMedia = voiceCommandMedia,
            voiceControlled = noteStart.voiceControlled
        )
        pendingCloudRevision(context)?.let { revision ->
            deferredNoteStart = noteStart
            openRiderNotesForCloudReview(context)
            return if (mediaContext.isStandalone) {
                "Cloud update from ${revision.deviceName} needs review before recording"
            } else {
                "Paused ${mediaContext.appName}; cloud update from ${revision.deviceName} " +
                    "needs review before recording"
            }
        }
        return startPrepared(context, mediaContext, noteStart, assistantSessionId)
    }

    fun resumeDeferredStart(context: Context): String? {
        val noteStart = deferredNoteStart ?: return null
        if (state != State.IDLE) return "Recording is already active or finishing"
        if (SyncRevisionStore.pendingRemote(context) != null) {
            return "Resolve the newer cloud version before recording"
        }
        val mediaContext = MediaControlGateway.currentVoiceNoteContext()
            ?: return "Deferred recording context is no longer available".also {
                deferredNoteStart = null
            }
        deferredNoteStart = null
        val refusal = when {
            PhoneBattery.rejectRecording(context) -> PhoneBattery.recordingBlocked
            PhoneStorageFeedback.rejectRecording(context) -> DeviceStorage.retry
            else -> null
        }
        if (refusal != null) {
            MediaControlGateway.finishVoiceNote(context, delayMs = 0L)
            return refusal
        }
        return startPrepared(context, mediaContext, noteStart)
    }

    fun hasDeferredStart(): Boolean = deferredNoteStart != null

    fun blockingCloudRevision(context: Context) = pendingCloudRevision(context)

    // The recorder service already owns a foreground microphone permission in
    // a hands-free session. Prepare the note in that service before opening audio.
    internal fun prepareHandsFreeRecording(context: Context, standalone: Boolean): String? {
        if (state != State.IDLE) return "Recording is already active or finishing"
        if (PhoneBattery.rejectRecording(context)) return PhoneBattery.recordingBlocked
        if (!PhoneStorageFeedback.hasRecordingSpace(context)) return DeviceStorage.retry
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) return "Microphone permission required"
        if (!VoiceStopDetector.isSupported(context)) return "Offline voice stop is unavailable"
        val revision = pendingCloudRevision(context)
        if (revision != null || deferredNoteStart != null) {
            return "Open Rider Notes to review the newer cloud version before recording"
        }
        MediaControlGateway.prepareForVoiceNote(context, forceStandalone = standalone, voiceControlled = true)
        markPreparing(context, voiceControlled = true)
        return null
    }

    private fun startPrepared(
        context: Context,
        mediaContext: MediaControlGateway.VoiceNoteMediaContext,
        noteStart: NoteStart,
        assistantSessionId: String? = null
    ): String {
        markPreparing(context, voiceControlled = noteStart.voiceControlled)
        return try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, VoiceRecordingService::class.java)
                    .setAction(VoiceRecordingService.ACTION_START)
                    .putExtra(VoiceRecordingService.EXTRA_VOICE_CONTROLLED, noteStart.voiceControlled)
                    .apply {
                        if (assistantSessionId != null) {
                            putExtra(VoiceRecordingService.EXTRA_ASSISTANT_VOICE_SESSION_ID, assistantSessionId)
                        }
                    }
            )
            if (mediaContext.isStandalone) {
                "Standalone recording start requested"
            } else {
                "Paused ${mediaContext.appName}; linked recording start requested"
            }
        } catch (error: RuntimeException) {
            markStopped(context)
            MediaControlGateway.finishVoiceNote(context, delayMs = 0L)
            "Recording could not start: ${error.javaClass.simpleName}"
        }
    }

    fun startTopic(context: Context): String {
        if (isRecordingOrStarting) return "Recording is already active"
        if (isFinishingRecording) return "Recording is finishing"
        if (PhoneBattery.rejectRecording(context)) return PhoneBattery.recordingBlocked
        if (PhoneStorageFeedback.rejectRecording(context)) return DeviceStorage.retry
        pendingCloudRevision(context)?.let {
            return "Cloud update from ${it.deviceName} needs review in Rider Notes"
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) return "Microphone permission required"

        markPreparing(context)
        return try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, VoiceRecordingService::class.java)
                    .setAction(VoiceRecordingService.ACTION_START)
                    .putExtra(VoiceRecordingService.EXTRA_TOPIC_ONLY, true)
            )
            "Topic recording start requested"
        } catch (error: RuntimeException) {
            markStopped(context)
            "Recording could not start: ${error.javaClass.simpleName}"
        }
    }

    fun holdAutoStopForGesture(context: Context) {
        if (!isExtensionWindowOpen) return
        context.startService(
            Intent(context, VoiceRecordingService::class.java)
                .setAction(VoiceRecordingService.ACTION_HOLD_AUTO_STOP)
        )
    }

    fun extend(context: Context): String {
        if (!isRecordingOrStarting || !isExtensionWindowOpen) {
            return "Recording extension is not available"
        }
        // Reserve this extension synchronously so a delayed gesture cannot
        // become a new recording if the old deadline expires first.
        isExtensionWindowOpen = false
        RiderRecordTileService.refresh(context)
        return try {
            context.startService(
                Intent(context, VoiceRecordingService::class.java)
                    .setAction(VoiceRecordingService.ACTION_EXTEND)
            )
            "Recording extended by another 40 seconds"
        } catch (error: RuntimeException) {
            isExtensionWindowOpen = true
            RiderRecordTileService.refresh(context)
            "Recording extension failed: ${error.javaClass.simpleName}"
        }
    }

    fun interruptForCall(context: Context) {
        if (!isRecordingOrStarting) return
        // Route any immediately following remote gesture to call control while
        // the recording service finishes saving and releases the microphone.
        val previous = state
        val extensionWasOpen = isExtensionWindowOpen
        markFinishing(context)
        try {
            context.startService(
                Intent(context, VoiceRecordingService::class.java)
                    .setAction(VoiceRecordingService.ACTION_STOP_FOR_CALL)
            )
        } catch (_: RuntimeException) {
            state = previous
            isExtensionWindowOpen = extensionWasOpen
            RiderRecordTileService.refresh(context)
        }
    }

    fun stop(context: Context): String {
        if (!isRecordingOrStarting) return "No recording is active"
        val sinceRequest = SystemClock.elapsedRealtime() - recordingRequestedAtElapsedMs
        if (shouldIgnoreStartupStop(isMicrophoneRecording, recordingRequestedAtElapsedMs, sinceRequest)) {
            return "Recording is still starting; accidental stop ignored"
        }
        RiderRecordTileService.refresh(context)
        context.startService(
            Intent(context, VoiceRecordingService::class.java)
                .setAction(VoiceRecordingService.ACTION_STOP)
        )
        return "Recording stop requested"
    }

    private fun markPreparing(context: Context, voiceControlled: Boolean = false) {
        topicRecordingStartedAtElapsedMs = null
        recordingRequestedAtElapsedMs = SystemClock.elapsedRealtime()
        this.voiceControlled = voiceControlled
        state = State.PREPARING
        RiderRecordTileService.refresh(context)
    }

    internal fun markMicrophoneStarted() {
        if (state == State.PREPARING) state = State.RECORDING
    }

    internal fun markFinishing(context: Context) {
        state = State.FINISHING
        isExtensionWindowOpen = false
        RiderRecordTileService.refresh(context)
    }

    internal fun markStopped(context: Context) {
        recordingRequestedAtElapsedMs = 0L
        topicRecordingStartedAtElapsedMs = null
        isExtensionWindowOpen = false
        state = State.IDLE
        voiceControlled = false
        RiderRecordTileService.refresh(context)
        MediaControlGateway.resumeAfterRecording(context)
    }

    internal fun shouldIgnoreStartupStop(
        microphoneRecording: Boolean,
        requestedAt: Long,
        elapsed: Long
    ): Boolean = !microphoneRecording && requestedAt != 0L && elapsed < STARTUP_STOP_GUARD_MS

    private fun pendingCloudRevision(context: Context): com.praveen.ridernotes.cloud.CloudRevision? {
        if (!CloudSyncManager.isNetworkReady(context, CloudSyncManager.Mode.ANY_NETWORK)) {
            return null
        }
        // The foreground cloud check and sync workers refresh this local status.
        // Starting a local recording must not wait on a remote document provider.
        return SyncRevisionStore.pendingRemote(context)
    }

    private fun openRiderNotesForCloudReview(context: Context) {
        runCatching {
            context.startActivity(cloudReviewIntent(context))
        }
    }

    fun cloudReviewIntent(context: Context): Intent = Intent()
        .setClassName(context.packageName, "${context.packageName}.MainActivity")
        .putExtra(EXTRA_REVIEW_CLOUD_BEFORE_RECORDING, true)
        .addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        )

    private const val STARTUP_STOP_GUARD_MS = 2_000L
    const val EXTRA_REVIEW_CLOUD_BEFORE_RECORDING =
        "com.praveen.ridernotes.extra.REVIEW_CLOUD_BEFORE_RECORDING"
}
