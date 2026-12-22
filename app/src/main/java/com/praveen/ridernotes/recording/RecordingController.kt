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

/** One recorder, with admission owned by the input source that accepted the operation. */
object RecordingController {
    private enum class NoteStart(val voiceControlled: Boolean, val standalone: Boolean = false) {
        STANDARD(false), VOICE_MEDIA(true), VOICE_STANDALONE(true, standalone = true)
    }
    private data class DeferredStart(val noteStart: NoteStart, val lease: ControlLease, val assistantSessionId: String?)

    internal val currentRecordingLease: ControlLease?
        get() = ControlOwnership.snapshot.let { it.lease.takeIf { _ -> it.operation == ControlOperation.RECORDING } }
    private val recordingPhase: ControlPhase?
        get() = ControlOwnership.snapshot.let { it.phase.takeIf { _ -> it.operation == ControlOperation.RECORDING } }
    val isRecordingOrStarting: Boolean
        get() = recordingPhase == ControlPhase.PREPARING || recordingPhase == ControlPhase.ACTIVE
    internal val isMicrophoneRecording: Boolean get() = recordingPhase == ControlPhase.ACTIVE
    internal val isFinishingRecording: Boolean get() = recordingPhase == ControlPhase.FINISHING
    @Volatile private var voiceControlled = false
    internal val isVoiceRecordingActive: Boolean get() = voiceControlled && isRecordingOrStarting
    @Volatile var isExtensionWindowOpen: Boolean = false
        internal set
    @Volatile var topicRecordingStartedAtElapsedMs: Long? = null
        internal set
    @Volatile private var recordingRequestedAtElapsedMs = 0L
    @Volatile private var acceptedRecordingId: String? = null
    @Volatile private var deferredNoteStart: DeferredStart? = null

    /** Reservations belong to the button/capture loop until this controller adopts them. */
    internal fun hasAcceptedRecording(lease: ControlLease): Boolean =
        acceptedRecordingId == lease.id && ControlOwnership.isCurrent(lease)

    fun start(context: Context): String = start(context, NoteStart.STANDARD, ControlOwner.MANUAL)
    internal fun startBluetooth(context: Context, lease: ControlLease): String =
        start(context, NoteStart.STANDARD, ControlOwner.BLUETOOTH, suppliedLease = lease)

    internal fun startVoice(
        context: Context, standalone: Boolean = false,
        voiceCommandMedia: MediaControlGateway.VoiceCommandMedia? = null,
        assistantSessionId: String? = null, lease: ControlLease? = null
    ): String = start(context, if (standalone) NoteStart.VOICE_STANDALONE else NoteStart.VOICE_MEDIA,
        ControlOwner.HANDS_FREE, voiceCommandMedia, assistantSessionId, lease)

    private fun admit(owner: ControlOwner, supplied: ControlLease?): ControlLease? {
        val lease = supplied ?: return ControlOwnership.tryAcquire(owner, ControlOperation.RECORDING)
        val state = ControlOwnership.snapshot
        if (lease.owner != owner || !ControlOwnership.isCurrent(lease) || state.phase != ControlPhase.ACCEPTED) return null
        if (state.operation == ControlOperation.INPUT && !ControlOwnership.promote(lease, ControlOperation.RECORDING)) return null
        return lease.takeIf { ControlOwnership.allows(owner, ControlAction.START, it) }
    }

    private fun busyMessage(): String = ControlOwnership.snapshot.lease?.let {
        "Another operation is active (${it.owner.name.lowercase().replace('_', ' ')})"
    } ?: "Recording request is no longer active"

    private fun preflight(context: Context, voice: Boolean): String? = when {
        PhoneBattery.rejectRecording(context) -> PhoneBattery.recordingBlocked
        PhoneStorageFeedback.rejectRecording(context) -> DeviceStorage.retry
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
            "Microphone permission required"
        voice && !VoiceStopDetector.isSupported(context) ->
            "Offline voice stop is unavailable on this device. Use Rider Record to start a standard note."
        else -> null
    }

    private fun start(
        context: Context, noteStart: NoteStart, owner: ControlOwner,
        voiceCommandMedia: MediaControlGateway.VoiceCommandMedia? = null,
        assistantSessionId: String? = null, suppliedLease: ControlLease? = null
    ): String {
        // Only explicit cloud-review continuation can resume an earlier request.
        if (deferredNoteStart != null) return "Recording is waiting for the cloud-version review"
        val lease = admit(owner, suppliedLease) ?: return busyMessage()
        preflight(context, noteStart.voiceControlled)?.let {
            markStopped(context, lease)
            return it
        }
        acceptedRecordingId = lease.id
        return try {
            val mediaContext = MediaControlGateway.prepareForVoiceNote(context,
                forceStandalone = noteStart.standalone, voiceCommandMedia = voiceCommandMedia,
                voiceControlled = noteStart.voiceControlled)
            pendingCloudRevision(context)?.let { revision ->
                // ACCEPTED reserves ownership without blocking the cloud-review UI as a live recorder.
                deferredNoteStart = DeferredStart(noteStart, lease, assistantSessionId)
                openRiderNotesForCloudReview(context)
                return if (mediaContext.isStandalone) {
                    "Cloud update from ${revision.deviceName} needs review before recording"
                } else {
                    "Paused ${mediaContext.appName}; cloud update from ${revision.deviceName} needs review before recording"
                }
            }
            startPrepared(context, mediaContext, noteStart, lease, assistantSessionId)
        } catch (error: RuntimeException) {
            if (ControlOwnership.isCurrent(lease)) {
                MediaControlGateway.finishVoiceNote(context, delayMs = 0L)
                markStopped(context, lease)
            }
            "Recording could not start: ${error.javaClass.simpleName}"
        }
    }

    fun resumeDeferredStart(context: Context): String? {
        val request = deferredNoteStart ?: return null
        if (!ControlOwnership.allows(request.lease.owner, ControlAction.START, request.lease)) {
            deferredNoteStart = null
            return "Deferred recording request is no longer active"
        }
        if (SyncRevisionStore.pendingRemote(context) != null) return "Resolve the newer cloud version before recording"
        val mediaContext = MediaControlGateway.currentVoiceNoteContext()
        if (mediaContext == null) {
            markStopped(context, request.lease)
            return "Deferred recording context is no longer available"
        }
        preflight(context, request.noteStart.voiceControlled)?.let {
            MediaControlGateway.finishVoiceNote(context, delayMs = 0L)
            markStopped(context, request.lease)
            return it
        }
        deferredNoteStart = null
        return startPrepared(context, mediaContext, request.noteStart, request.lease, request.assistantSessionId)
    }

    fun hasDeferredStart(): Boolean = deferredNoteStart != null
    fun blockingCloudRevision(context: Context) = pendingCloudRevision(context)

    /** Borrowed lease stays owned on refusal, until the caller finishes its feedback. */
    internal fun prepareHandsFreeRecording(
        context: Context, standalone: Boolean, lease: ControlLease,
        speakerTarget: MediaControlGateway.VoicePlaybackTarget? = null,
        voiceCommandMedia: MediaControlGateway.VoiceCommandMedia? = null
    ): String? {
        val state = ControlOwnership.snapshot
        if (lease.owner != ControlOwner.HANDS_FREE || !ControlOwnership.isCurrent(lease) ||
            state.operation != ControlOperation.INPUT || state.phase != ControlPhase.ACCEPTED) return busyMessage()
        preflight(context, voice = true)?.let { return it }
        if (pendingCloudRevision(context) != null || deferredNoteStart != null) {
            return "Open Rider Notes to review the newer cloud version before recording"
        }
        val anchor = (speakerTarget as? MediaControlGateway.VoicePlaybackTarget.Available)
            ?.takeIf { it.wasPlaying && it.media.item != null }?.media
        if (speakerTarget != null && (standalone || anchor == null)) {
            return "Cannot identify the playing item. Check notification access and the player's media controls."
        }
        if (!ControlOwnership.promote(lease, ControlOperation.RECORDING)) return busyMessage()
        try {
            MediaControlGateway.prepareForVoiceNote(context, forceStandalone = standalone,
                voiceControlled = true, speakerAnchor = anchor, voiceCommandMedia = voiceCommandMedia, handsFree = true)
        } catch (error: RuntimeException) {
            MediaControlGateway.finishVoiceNote(context, delayMs = 0L)
            if (anchor != null || voiceCommandMedia != null)
                return "The original media changed or became unavailable. Say your wake phrase again."
            return "Recording could not start: ${error.javaClass.simpleName}"
        }
        if (!markPreparing(context, lease, voiceControlled = true)) {
            MediaControlGateway.finishVoiceNote(context, delayMs = 0L)
            return busyMessage()
        }
        acceptedRecordingId = lease.id
        return null
    }

    private fun startPrepared(
        context: Context, mediaContext: MediaControlGateway.VoiceNoteMediaContext,
        noteStart: NoteStart, lease: ControlLease, assistantSessionId: String? = null
    ): String {
        if (!markPreparing(context, lease, noteStart.voiceControlled)) return busyMessage()
        acceptedRecordingId = lease.id
        return try {
            val intent = ownedIntent(context, VoiceRecordingService.ACTION_START, lease, lease.owner)
                .putExtra(VoiceRecordingService.EXTRA_VOICE_CONTROLLED, noteStart.voiceControlled)
            assistantSessionId?.let { intent.putExtra(VoiceRecordingService.EXTRA_ASSISTANT_VOICE_SESSION_ID, it) }
            check(ContextCompat.startForegroundService(context, intent) != null) { "Recorder service did not start" }
            if (mediaContext.isStandalone) "Standalone recording start requested"
            else "Paused ${mediaContext.appName}; linked recording start requested"
        } catch (error: RuntimeException) {
            if (ControlOwnership.isCurrent(lease)) {
                MediaControlGateway.finishVoiceNote(context, delayMs = 0L)
                markStopped(context, lease)
            }
            "Recording could not start: ${error.javaClass.simpleName}"
        }
    }

    fun startTopic(context: Context): String = startTopicOwned(context, null)

    internal fun startTopicWithLease(context: Context, lease: ControlLease): String = startTopicOwned(context, lease)

    private fun startTopicOwned(context: Context, suppliedLease: ControlLease?): String {
        val lease = admit(ControlOwner.MANUAL, suppliedLease) ?: return busyMessage()
        preflight(context, voice = false)?.let { markStopped(context, lease); return it }
        pendingCloudRevision(context)?.let {
            markStopped(context, lease)
            return "Cloud update from ${it.deviceName} needs review in Rider Notes"
        }
        if (!markPreparing(context, lease)) return busyMessage()
        acceptedRecordingId = lease.id
        return try {
            check(ContextCompat.startForegroundService(context,
                ownedIntent(context, VoiceRecordingService.ACTION_START, lease, ControlOwner.MANUAL)
                    .putExtra(VoiceRecordingService.EXTRA_TOPIC_ONLY, true)) != null) { "Recorder service did not start" }
            "Topic recording start requested"
        } catch (error: RuntimeException) {
            markStopped(context, lease)
            "Recording could not start: ${error.javaClass.simpleName}"
        }
    }

    fun holdAutoStopForGesture(context: Context) {
        val lease = currentRecordingLease ?: return
        holdAutoStop(context, ControlOwner.MANUAL, lease)
    }
    internal fun holdAutoStopFromBluetooth(context: Context, lease: ControlLease) =
        holdAutoStop(context, ControlOwner.BLUETOOTH, lease)
    private fun holdAutoStop(context: Context, actor: ControlOwner, lease: ControlLease) {
        if (!isExtensionWindowOpen || !ControlOwnership.allows(actor, ControlAction.EXTEND, lease)) return
        runCatching { context.startService(ownedIntent(context, VoiceRecordingService.ACTION_HOLD_AUTO_STOP, lease, actor)) }
    }

    fun extend(context: Context): String {
        val lease = currentRecordingLease ?: return "Recording extension is not available"
        return extend(context, ControlOwner.MANUAL, lease)
    }
    internal fun extendFromBluetooth(context: Context, lease: ControlLease): String =
        extend(context, ControlOwner.BLUETOOTH, lease)
    private fun extend(context: Context, actor: ControlOwner, lease: ControlLease): String {
        if (!ControlOwnership.allows(actor, ControlAction.EXTEND, lease)) return busyMessage()
        if (!isExtensionWindowOpen) return "Recording extension is not available"
        isExtensionWindowOpen = false
        RiderRecordTileService.refresh(context)
        return try {
            context.startService(ownedIntent(context, VoiceRecordingService.ACTION_EXTEND, lease, actor))
            "Recording extended by another 40 seconds"
        } catch (error: RuntimeException) {
            if (ControlOwnership.isCurrent(lease)) {
                isExtensionWindowOpen = true
                RiderRecordTileService.refresh(context)
            }
            "Recording extension failed: ${error.javaClass.simpleName}"
        }
    }

    fun interruptForCall(context: Context) {
        val lease = currentRecordingLease ?: return
        if (recordingPhase == ControlPhase.FINISHING) return
        if (recordingPhase == ControlPhase.ACCEPTED) { cancelAcceptedRecording(context, lease); return }
        runCatching {
            context.startService(ownedIntent(context, VoiceRecordingService.ACTION_STOP_FOR_CALL,
                lease, ControlOwner.MANUAL, override = true))
        }
    }

    /** Deliberate UI / notification Stop and save is an emergency override. */
    fun stop(context: Context): String {
        val lease = currentRecordingLease ?: return "No recording is active"
        return stop(context, ControlOwner.MANUAL, lease, override = true)
    }
    internal fun stopFromBluetooth(context: Context, lease: ControlLease): String =
        stop(context, ControlOwner.BLUETOOTH, lease, override = false)
    internal fun stopFromVoice(context: Context, lease: ControlLease): String =
        stop(context, ControlOwner.HANDS_FREE, lease, override = false)
    private fun stop(context: Context, actor: ControlOwner, lease: ControlLease, override: Boolean): String {
        if (!ControlOwnership.isCurrent(lease) || currentRecordingLease != lease ||
            recordingPhase == ControlPhase.FINISHING) return "No matching recording is active"
        if (!override && !ControlOwnership.allows(actor, ControlAction.STOP, lease)) return busyMessage()
        if (recordingPhase == ControlPhase.ACCEPTED) {
            cancelAcceptedRecording(context, lease)
            return "Recording start cancelled"
        }
        val sinceRequest = SystemClock.elapsedRealtime() - recordingRequestedAtElapsedMs
        if (!override && shouldIgnoreStartupStop(isMicrophoneRecording, recordingRequestedAtElapsedMs, sinceRequest)) {
            return "Recording is still starting; accidental stop ignored"
        }
        return try {
            context.startService(ownedIntent(context, VoiceRecordingService.ACTION_STOP, lease, actor, override))
            "Recording stop requested"
        } catch (error: RuntimeException) {
            "Recording stop failed: ${error.javaClass.simpleName}"
        }
    }

    private fun cancelAcceptedRecording(context: Context, lease: ControlLease) {
        if (!ControlOwnership.isCurrent(lease)) return
        if (acceptedRecordingId == lease.id) MediaControlGateway.finishVoiceNote(context, delayMs = 0L)
        markStopped(context, lease)
    }

    private fun ownedIntent(
        context: Context, action: String, lease: ControlLease, actor: ControlOwner, override: Boolean = false
    ): Intent = Intent(context, VoiceRecordingService::class.java).setAction(action)
        .putExtra(VoiceRecordingService.EXTRA_CONTROL_LEASE_ID, lease.id)
        .putExtra(VoiceRecordingService.EXTRA_CONTROL_OWNER, if (override) lease.owner.name else actor.name)
        .putExtra(VoiceRecordingService.EXTRA_CONTROL_OVERRIDE, override)

    private fun markPreparing(context: Context, lease: ControlLease, voiceControlled: Boolean = false): Boolean {
        if (!ControlOwnership.markPreparing(lease)) return false
        topicRecordingStartedAtElapsedMs = null
        recordingRequestedAtElapsedMs = SystemClock.elapsedRealtime().coerceAtLeast(1L)
        this.voiceControlled = voiceControlled
        isExtensionWindowOpen = false
        RiderRecordTileService.refresh(context)
        return true
    }
    internal fun markMicrophoneStarted(lease: ControlLease): Boolean = ControlOwnership.markActive(lease)
    internal fun markFinishing(context: Context, lease: ControlLease): Boolean {
        if (currentRecordingLease != lease || !ControlOwnership.isCurrent(lease)) return false
        val changed = ControlOwnership.markFinishing(lease)
        if (changed) { isExtensionWindowOpen = false; RiderRecordTileService.refresh(context) }
        return changed
    }
    internal fun markStopped(context: Context, lease: ControlLease): Boolean {
        if (currentRecordingLease != lease || !ControlOwnership.isCurrent(lease)) return false
        clearRecordingState(lease)
        val released = ControlOwnership.release(lease)
        RiderRecordTileService.refresh(context)
        MediaControlGateway.resumeAfterRecording(context)
        return released
    }

    /** Call only after capture, saving and the recording-ended cue have completed. */
    internal fun completeForPlayback(context: Context, lease: ControlLease): ControlLease? {
        if (currentRecordingLease != lease) return null
        val playback = ControlOwnership.completeRecordingForPlayback(lease) ?: return null
        clearRecordingState(lease)
        RiderRecordTileService.refresh(context)
        return playback
    }

    private fun clearRecordingState(lease: ControlLease) {
        recordingRequestedAtElapsedMs = 0L
        topicRecordingStartedAtElapsedMs = null
        isExtensionWindowOpen = false
        voiceControlled = false
        if (acceptedRecordingId == lease.id) acceptedRecordingId = null
        if (deferredNoteStart?.lease == lease) deferredNoteStart = null
    }
    internal fun shouldIgnoreStartupStop(microphoneRecording: Boolean, requestedAt: Long, elapsed: Long): Boolean =
        !microphoneRecording && requestedAt != 0L && elapsed < STARTUP_STOP_GUARD_MS

    private fun pendingCloudRevision(context: Context): com.praveen.ridernotes.cloud.CloudRevision? {
        if (!CloudSyncManager.isNetworkReady(context, CloudSyncManager.Mode.ANY_NETWORK)) return null
        return SyncRevisionStore.pendingRemote(context)
    }
    private fun openRiderNotesForCloudReview(context: Context) {
        runCatching { context.startActivity(cloudReviewIntent(context)) }
    }
    fun cloudReviewIntent(context: Context): Intent = Intent()
        .setClassName(context.packageName, "${context.packageName}.MainActivity")
        .putExtra(EXTRA_REVIEW_CLOUD_BEFORE_RECORDING, true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    private const val STARTUP_STOP_GUARD_MS = 2_000L
    const val EXTRA_REVIEW_CLOUD_BEFORE_RECORDING = "com.praveen.ridernotes.extra.REVIEW_CLOUD_BEFORE_RECORDING"
}

