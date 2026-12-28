package com.praveen.ridernotes.recording

import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.DeviceStorageAlerts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.praveen.ridernotes.MainActivity
import com.praveen.ridernotes.R
import com.praveen.ridernotes.input.ButtonEvent
import com.praveen.ridernotes.input.ButtonEventStore
import com.praveen.ridernotes.media.MediaControlGateway
import com.praveen.ridernotes.transcription.ScribTranscriber
import com.praveen.ridernotes.topics.TopicLibraryRepository
import com.praveen.ridernotes.cloud.DeltaChangeJournal
import com.praveen.ridernotes.cloud.DeltaEntityKind
import com.praveen.ridernotes.cloud.SyncRevisionStore
import com.praveen.ridernotes.call.CallControlGateway
import com.praveen.ridernotes.voice.LockScreenVoiceCommandDetector
import com.praveen.ridernotes.voice.VoiceCommand
import com.praveen.ridernotes.voice.VoiceCommandFeedback
import com.praveen.ridernotes.voice.WakeListeningPreferences
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class VoiceRecordingService : Service() {
    private enum class MetadataSave { SAVED, STORAGE_FULL, FAILED }

    private val handler = Handler(Looper.getMainLooper())
    private val stopHandler = Handler(Looper.getMainLooper())
    private var recorder: MediaRecorder? = null
    private var voiceRecorder: VoicePcmRecorder? = null
    private var voiceStopDetector: VoiceStopDetector? = null
    private var handsFreeStopFallback: RecordingStopFallback? = null
    private val recordingWakeCue by lazy {
        RecordingWakeAcknowledgement(this,
            onInternalAudioChanged = internalAudioObserver(),
            onMusicTone = { duration -> handsFreeAudioMonitor?.beginMusicTone(duration) })
    }
    private val recordingCueRoute by lazy { VoiceCueAudioRoute(this) }
    private var outputFile: File? = null
    private var recordingStarted = false
    private var pauseRetryDeadlineElapsedMs = 0L
    private var speakerRecordingTarget: MediaControlGateway.VoicePlaybackTarget.Available? = null
    private var speakerRecordingWatch: Runnable? = null
    private var speakerRecordingPause: SpeakerMediaPause? = null
    private var speakerMicPrimed = false
    private var recordingInputLabel = "Phone microphone"
    private var recordingWakeLock: PowerManager.WakeLock? = null
    private var communicationRouteRequested = false
    private var recorderStage = "not started"
    private var stopping = false
    private lateinit var announcement: RecordingAnnouncement
    private var startTone: ToneGenerator? = null
    private var stopTone: ToneGenerator? = null
    @Volatile private var voiceWarningTone: ToneGenerator? = null
    private var warningBeepCount = 0
    private var autoStopAtElapsedMs = 0L
    private val handsFreeRecordingLimit = HandsFreeRecordingLimit()
    private var handsFreeRecordingAutoStop: Runnable? = null
    private var handsFreeRecordingWarning: Runnable? = null
    private val handsFreeRecordingInactivity = HandsFreeRecordingInactivity()
    private var recordingSpeechActivity: HandsFreeSpeechActivityDetector? = null
    private var deferResumeUntilCallEnds = false
    private var stopCompletionStarted = false
    private var topicOnly = false
    private var voiceControlled = false
    private var assistantVoiceSessionId: String? = null
    private var completedAssistantVoiceSessionId: String? = null
    private var recordingFlowRequestedAtElapsedMs = 0L
    private var recordingLease: ControlLease? = null
    private var recordingEndCommand: VoiceCommand? = null
    private val recordingExitRequest = RecordingExitRequest()
    private var recordingEndCommandCanControlMedia = false
    private var recordingEndCommandFromPocketBluetooth = false
    private var handsFreePocketBluetoothRecording = false
    private var pocketNoteInput: PocketBluetoothInput? = null
    private var pocketNoteInputDeadline = 0L
    private var handsFreePocketBluetoothAddress: String? = null
    private var recordedNotePlaybackLease: ControlLease? = null
    private val startCancellation = RecordingStartCancellation()
    private var handsFreeCommandLease: ControlLease? = null
    private var removeOwnershipListener: (() -> Unit)? = null
    private var serviceDestroyed = false
    private var handsFreeSuspendedForOwner = false
    private val handsFreePlayback by lazy {
        HandsFreePlaybackAcknowledgement(this, onInternalAudioChanged = internalAudioObserver()) { message ->
            HandsFreeSession.updateMessage(message)
            if (handsFreeStartedAt != 0L) updateNotification(message)
        }
    }
    private var handsFreeForeground = false
    private var handsFreeStartedAt = 0L
    private val handsFreeEnableCue = HandsFreeEnableCue()
    private var handsFreeEndChimePlaying = false
    private var handsFreeCapture: HandsFreeCommandCapture? = null
    private var missedWakeNoticePending = false
    private var afterHandsFreeCaptureClosed: (() -> Unit)? = null
    private var handsFreeRecording = false
    private var handsFreeReminderAt = 0L
    private var handsFreeReminderPending = false
    private var handsFreeBatteryStopPending = false
    private var handsFreeExpiration: Runnable? = null
    private var handsFreeOptions = WakeListeningPreferences.Options()
    private var handsFreePocketMonitor: HandsFreePocketMonitor? = null
    private var handsFreeSignalMonitor: HandsFreeBluetoothSignalMonitor? = null
    private var handsFreeAudioMonitor: HandsFreeAudioActivityMonitor? = null
    private var handsFreeAudioState = HandsFreeAudioActivityMonitor.State()
    private var handsFreePocketDetected: Boolean? = null
    private var pocketBluetoothReady = false
    private var pocketDecision: String? = null
    private var pocketNoticeResult: String? = null
    private var pocketQuietLock: PowerManager.WakeLock? = null
    private var handsFreePocketPlayExitLease: ControlLease? = null
    private val handsFreeSignalPolicy = HandsFreeSignalGuardPolicy()
    private val handsFreePocketListening = HandsFreePocketListeningPolicy()
    private val handsFreeBluetoothHandoff = HandsFreeBluetoothHandoffPolicy()
    private var handsFreeBluetoothHandoffCheck: Runnable? = null
    private val handsFreePocketExitPending: Boolean get() = handsFreePocketListening.state.shouldEnd
    private var handsFreePocketExitWakeLock: PowerManager.WakeLock? = null
    private val handsFreeSignalBlocked get() = handsFreeSignalPolicy.state.suspended
    private val handsFreeSignalWaiting get() = handsFreeSignalPolicy.state.awaitingReading
    private var handsFreeControllerSignal = false
    private val pocketHeadset = HandsFreePocketHeadsetSelection()
    private var handsFreePocketDetail = "Pocket detection is off."
    private var handsFreeSignalDetail = "Bluetooth signal check is off."
    private var handsFreeGuardReasons: Set<HandsFreeSuspensionReason> = emptySet()
    private var handsFreeEnvironmentSuspended = false
    private var handsFreeAvailabilityStarting = false
    private var handsFreeGuardAnnouncement: HandsFreeGuardAnnouncement? = null
    private var handsFreeGuardLease: ControlLease? = null
    private var handsFreeAnnouncedReasons: Set<HandsFreeSuspensionReason>? = null
    private var handsFreeGuardSpeechUnavailable = false

    private val handsFreeReminder = Runnable {
        checkHandsFreeReminder()
    }
    private val handsFreeHandoffTimeout = Runnable {
        if (afterHandsFreeCaptureClosed == null) return@Runnable
        afterHandsFreeCaptureClosed = null
        val message = "The phone microphone did not release. Hands-free listening ended."
        if (handsFreeStartedAt != 0L) finishHandsFreeSession(message)
        else HandsFreeSession.finish(message, expectedStartedAt = 0L)
        val lease = recordingLease
        if (recordingFlowRequestedAtElapsedMs == 0L && lease != null && isCurrentRecording(lease)) {
            if (stopping) completeStop(lease) else failRecordingStart(message, expectedLease = lease)
        }
        handsFreeRecording = false
        stopIdleHandsFreeService()
    }
    private val handsFreeSafetyCheck = object : Runnable {
        override fun run() {
            if (!hasLiveHandsFreeSession()) return
            when {
                HandsFreeSession.batteryTooLow(this@VoiceRecordingService) -> {
                    if (handsFreeRecording) {
                        handsFreeBatteryStopPending = true
                        if (recordingStarted && !stopping) stopAndSave(HANDS_FREE_BATTERY_MESSAGE)
                    } else {
                        endHandsFreeListening(HANDS_FREE_BATTERY_MESSAGE, lowBattery = true)
                    }
                }
                CallControlGateway.hasOngoingCall(this@VoiceRecordingService) ->
                    interruptHandsFreeForAudio("Hands-free listening stopped for a call. Start listening again manually when ready.", forCall = true)
                else -> {
                    checkHandsFreeReminder()
                    handler.postDelayed(this, HANDS_FREE_SAFETY_CHECK_MS)
                }
            }
        }
    }

    private var beginAfterBeep = Runnable { }
    private var announceHandsFreeRecordingStart = Runnable { }
    private var warningBeep = Runnable { }
    private var voiceWarning = Runnable { }
    private var releaseVoiceWarning = Runnable { }
    private var deadlineWatchdog: Runnable = Runnable { }
    private var callSafetyCheck: Runnable = Runnable { }

    /** Every delayed recorder callback belongs to the operation that scheduled it. */
    private fun bindRecordingCallbacks(lease: ControlLease) {
        beginAfterBeep = Runnable {
            if (isCurrentRecording(lease) && !stopping) {
                releaseStartTone()
                beginRecording(lease)
            }
        }
        announceHandsFreeRecordingStart = Runnable { playRecordingStartAnnouncement(lease) }
        warningBeep = Runnable { if (isCurrentRecording(lease)) playNextWarningBeep() }
        voiceWarning = Runnable { if (isCurrentRecording(lease)) playVoiceRecordingWarning() }
        releaseVoiceWarning = Runnable { if (isCurrentRecording(lease)) releaseVoiceWarningTone() }
        deadlineWatchdog = object : Runnable {
            override fun run() {
                if (!isCurrentRecording(lease) || !recordingStarted || stopping || autoStopAtElapsedMs <= 0L) return
                val remaining = autoStopAtElapsedMs - SystemClock.elapsedRealtime()
                when {
                    remaining <= 0L -> stopAndSave("40-second auto-stop", expectedLease = lease)
                    remaining <= WARNING_WINDOW_MS -> {
                        openExtensionWindow()
                        handler.postDelayed(this, minOf(DEADLINE_CHECK_MS, remaining))
                    }
                    else -> handler.postDelayed(
                        this,
                        minOf(DEADLINE_CHECK_MS, remaining - WARNING_WINDOW_MS)
                    )
                }
            }
        }
        callSafetyCheck = object : Runnable {
            override fun run() {
                if (!isCurrentRecording(lease) || !recordingStarted || stopping) return
                if (handsFreeRecording && HandsFreeSession.batteryTooLow(this@VoiceRecordingService)) {
                    handsFreeBatteryStopPending = true
                    stopAndSave(HANDS_FREE_BATTERY_MESSAGE, expectedLease = lease)
                    return
                }
                if (DeviceStorage.recordingMustStop(filesDir)) {
                    stopAndSave("low device storage", expectedLease = lease)
                    return
                }
                if (CallControlGateway.hasOngoingCall(this@VoiceRecordingService)) {
                    if (handsFreeStartedAt != 0L) {
                        interruptHandsFreeForAudio("Hands-free listening stopped for a call. Start listening again manually when ready.", forCall = true)
                    } else stopAndSave("incoming call", deferMediaResume = true, expectedLease = lease)
                } else if (stopAtHandsFreeRecordingLimit()) {
                    // The single deadline callback is primary; this existing
                    // safety check also catches a delayed handler dispatch.
                    return
                } else {
                    handler.postDelayed(this, CALL_SAFETY_CHECK_MS)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        announcement = RecordingAnnouncement(this,
            audioUsage = {
                if (handsFreeStartedAt != 0L || handsFreeRecording) recordingCueRoute.usage()
                else recordingCueRoute.mediaUsage()
            },
            onInternalAudioChanged = internalAudioObserver())
        createNotificationChannel()
        removeOwnershipListener = ControlOwnership.addListener {
            handler.post { if (!serviceDestroyed) reconcileControlOwnership() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                val lease = recordingLease ?: run {
                    retainStopBeforeStart(intent, forCall = false)
                    return START_NOT_STICKY
                }
                if (!validRecordingIntent(intent, lease, ControlAction.STOP)) return START_NOT_STICKY
                val sinceStart = SystemClock.elapsedRealtime() -
                    recordingFlowRequestedAtElapsedMs
                if (!intent.getBooleanExtra(EXTRA_CONTROL_OVERRIDE, false) && RecordingController.shouldIgnoreStartupStop(
                        recordingStarted, recordingFlowRequestedAtElapsedMs, sinceStart
                    )
                ) {
                    ButtonEventStore.record(
                        ButtonEvent.recordingResult(
                            "Premature stop intent ignored during recording startup",
                            true
                        )
                    )
                } else {
                    stopAndSave(if (intent.getBooleanExtra(EXTRA_CONTROL_OVERRIDE, false)) "manual stop" else "remote press", expectedLease = lease)
                }
            }
            ACTION_STOP_FOR_CALL -> {
                val lease = recordingLease ?: run {
                    if (handsFreeStartedAt != 0L && CallControlGateway.hasOngoingCall(this)) {
                        interruptHandsFreeForAudio("Hands-free listening stopped for a call. Start listening again manually when ready.", forCall = true)
                    }
                    retainStopBeforeStart(intent, forCall = true)
                    return START_NOT_STICKY
                }
                if (!validRecordingIntent(intent, lease, ControlAction.STOP)) return START_NOT_STICKY
                if (handsFreeStartedAt != 0L) {
                    interruptHandsFreeForAudio("Hands-free listening stopped for a call. Start listening again manually when ready.", forCall = true)
                } else stopAndSave("incoming app call", deferMediaResume = true, expectedLease = lease)
            }
            ACTION_START -> {
                val lease = leaseFromIntent(intent) ?: return START_NOT_STICKY
                val control = ControlOwnership.snapshot
                if (control.lease != lease || control.operation != ControlOperation.RECORDING ||
                    control.phase != ControlPhase.PREPARING || RecordingController.currentRecordingLease != lease) {
                    return START_NOT_STICKY
                }
                if (recordingLease != null && recordingLease != lease) return START_NOT_STICKY
                recordingLease = lease
                // Retain the requested mode during microphone handoff as well, so
                // an emergency stop or service teardown cleans up the right flow.
                topicOnly = intent.getBooleanExtra(EXTRA_TOPIC_ONLY, false)
                val cancelled = startCancellation.takeForStart(lease)
                if (cancelled != null) {
                    if (!handsFreeForeground) {
                        try {
                            startForeground(NOTIFICATION_ID, buildNotification("Recording start cancelled"))
                        } catch (_: RuntimeException) {
                            failRecordingStart("Recording start cancelled", expectedLease = lease,
                                deferMediaResume = cancelled.forCall)
                            return START_NOT_STICKY
                        }
                    }
                    if (cancelled.forCall) endHandsFreeListening("Hands-free listening stopped for a call.")
                    failRecordingStart("Recording start cancelled", expectedLease = lease,
                        deferMediaResume = cancelled.forCall)
                    return START_NOT_STICKY
                }
                val start = {
                    if (isCurrentRecording(lease)) startRecordingFlow(
                        lease = lease,
                        topic = intent.getBooleanExtra(EXTRA_TOPIC_ONLY, false),
                        useVoiceControl = intent.getBooleanExtra(EXTRA_VOICE_CONTROLLED, false),
                        assistantSessionId = intent.getStringExtra(EXTRA_ASSISTANT_VOICE_SESSION_ID)
                    )
                }
                if (!handsFreeRecording && (handsFreeStartedAt != 0L || handsFreeCapture != null)) {
                    handsFreeSuspendedForOwner = true
                    HandsFreeSession.updateMessage("Hands-free suspended · ${ownerLabel(lease.owner)} recording owns control.")
                    beginPocketBluetoothHandoff()
                    closeHandsFreeCapture(start)
                } else {
                    start()
                }
            }
            ACTION_ARM_HANDS_FREE -> startHandsFreeListening(
                intent.getLongExtra(EXTRA_HANDS_FREE_STARTED_AT, 0L))
            ACTION_MISSED_WAKE -> markMissedWake(intent)
            ACTION_END_HANDS_FREE -> {
                val expectedStartedAt = intent.getLongExtra(EXTRA_HANDS_FREE_STARTED_AT, 0L)
                val reason = HandsFreeEndReason.entries.firstOrNull {
                    it.name == intent.getStringExtra(EXTRA_HANDS_FREE_END_REASON)
                } ?: HandsFreeEndReason.USER
                if (HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt)) {
                    endHandsFreeListening(reason.message, manualChime = reason.shouldChime(
                        expectedStartedAt, HandsFreeSession.state.value.startedAtElapsedMs))
                } else if (expectedStartedAt > 0L && handsFreeStartedAt == 0L) {
                    // END can beat ARM to the service. Invalidate only the session
                    // it addressed, leaving a newer accepted session untouched.
                    HandsFreeSession.finish(reason.message, expectedStartedAt)
                    // A second tap must not interrupt the first tap's microphone drain or chime.
                    if (afterHandsFreeCaptureClosed == null && !handsFreeEndChimePlaying) stopIdleHandsFreeService()
                }
            }
            ACTION_EXTEND -> recordingLease?.takeIf { validRecordingIntent(intent, it, ControlAction.EXTEND) }
                ?.let { extendRecording() }
            ACTION_HOLD_AUTO_STOP -> recordingLease?.takeIf { validRecordingIntent(intent, it, ControlAction.EXTEND) }
                ?.let { holdAutoStopForGesture() }
        }
        return START_NOT_STICKY
    }

    private fun leaseFromIntent(intent: Intent): ControlLease? {
        val id = intent.getStringExtra(EXTRA_CONTROL_LEASE_ID) ?: return null
        val owner = intent.getStringExtra(EXTRA_CONTROL_OWNER)?.let { value ->
            ControlOwner.entries.firstOrNull { it.name == value }
        } ?: return null
        return ControlLease(id, owner)
    }

    private fun retainStopBeforeStart(intent: Intent, forCall: Boolean) {
        if (!intent.getBooleanExtra(EXTRA_CONTROL_OVERRIDE, false)) return
        val lease = leaseFromIntent(intent) ?: return
        val state = ControlOwnership.snapshot
        if (state.lease == lease && state.operation == ControlOperation.RECORDING &&
            state.phase == ControlPhase.PREPARING && RecordingController.currentRecordingLease == lease) {
            startCancellation.request(lease, forCall)
        }
    }

    private fun isCurrentRecording(lease: ControlLease? = recordingLease): Boolean = lease != null &&
        !serviceDestroyed && recordingLease == lease && RecordingController.currentRecordingLease == lease &&
        ControlOwnership.isCurrent(lease)

    private fun validRecordingIntent(intent: Intent, lease: ControlLease, action: ControlAction): Boolean {
        if (!isCurrentRecording(lease) || leaseFromIntent(intent) != lease) return false
        if (action == ControlAction.STOP && intent.getBooleanExtra(EXTRA_CONTROL_OVERRIDE, false)) return true
        return ControlOwnership.allows(lease.owner, action, lease)
    }

    private fun ownerLabel(owner: ControlOwner): String = when (owner) {
        ControlOwner.BLUETOOTH -> "Bluetooth button"
        ControlOwner.HANDS_FREE -> "Hands-free"
        ControlOwner.MANUAL -> "Manual"
    }

    private fun reconcileControlOwnership() {
        val control = ControlOwnership.snapshot
        handsFreeGuardLease?.takeUnless(ControlOwnership::isCurrent)?.let {
            handsFreeGuardAnnouncement?.cancel()
            handsFreeGuardLease = null
            handsFreeAnnouncedReasons = null
        }
        if (control.lease != null && control.lease != handsFreeGuardLease) releaseHandsFreePocketExitWakeLock()
        startCancellation.retainFor(control.lease)
        val commandLease = handsFreeCommandLease
        if (commandLease != null && !ControlOwnership.isCurrent(commandLease)) {
            handsFreePlayback.cancel()
            handsFreeCommandLease = null
            if (recordedNotePlaybackLease == commandLease) {
                recordedNotePlaybackLease = null
                releaseRecordingWakeLock()
            }
        }
        val lease = control.lease
        val ownInput = lease != null && handsFreeCapture?.ownsLease(lease) == true
        val ownOperation = lease != null && lease.owner == ControlOwner.HANDS_FREE &&
            (ownInput || handsFreeCommandLease == lease || handsFreeGuardLease == lease ||
                (handsFreeRecording && recordingLease == lease))
        handsFreeSuspendedForOwner = lease != null && !ownOperation
        HandsFreeSession.updateOwnership(control, handsFreeSuspendedForOwner)
        if (!hasLiveHandsFreeSession()) return
        if (handsFreeSuspendedForOwner) {
            handsFreeCapture?.pauseForAnnouncement()
            HandsFreeSession.updateMessage("Hands-free suspended · ${ownerLabel(checkNotNull(lease).owner)} owns control.")
            return
        }
        if (lease == null) resumeHandsFreeCommands()
    }

    private fun startHandsFreeListening(expectedStartedAt: Long) {
        val session = HandsFreeSession.state.value
        if (!HandsFreeSessionLifetime.matches(expectedStartedAt, session.startedAtElapsedMs)) {
            if (!session.isActive) stopIdleHandsFreeService()
            return
        }
        if (!HandsFreeSessionLifetime.canListen(expectedStartedAt, session.startedAtElapsedMs, SystemClock.elapsedRealtime())) {
            HandsFreeSession.finish(HandsFreeEndReason.TIMEOUT.message, expectedStartedAt)
            stopIdleHandsFreeService()
            return
        }
        if (handsFreeStartedAt != 0L) {
            if (handsFreeStartedAt != expectedStartedAt) {
                HandsFreeSession.finish("The microphone is still closing. Tap Hands-free again.", expectedStartedAt)
                endHandsFreeListening(HandsFreeEndReason.USER.message)
            }
            return
        }
        if (handsFreeCapture != null || afterHandsFreeCaptureClosed != null) {
            HandsFreeSession.finish("The microphone is still closing. Tap Hands-free again.", session.startedAtElapsedMs)
            return
        }
        if (recordingFlowRequestedAtElapsedMs != 0L || RecordingController.isRecordingOrStarting ||
            RecordingController.isFinishingRecording
        ) {
            HandsFreeSession.finish("A recording is already active.", session.startedAtElapsedMs)
            return
        }
        cancelHandsFreeEndChime()
        handsFreeStartedAt = session.startedAtElapsedMs
        handsFreeEnableCue.arm(handsFreeStartedAt)
        handsFreeReminderAt = session.reminderAtElapsedMs
        scheduleHandsFreeExpiration(handsFreeStartedAt)
        try {
            startForeground(NOTIFICATION_ID, buildNotification("Starting hands-free listening…"))
            handsFreeForeground = true
            check(LockScreenVoiceCommandDetector.isSupported(this)) { "Offline commands are unavailable on this device." }
            startHandsFreeAvailability(handsFreeStartedAt)
            reconcileControlOwnership()
            if (ControlOwnership.snapshot.lease == null) openHandsFreeCapture()
            handler.postDelayed(handsFreeReminder, maxOf(0L, handsFreeReminderAt - SystemClock.elapsedRealtime()))
            handler.post(handsFreeSafetyCheck)
        } catch (_: RuntimeException) {
            endHandsFreeListening("Hands-free listening could not start.")
        }
    }

    /** Each player owns its own finite cue token; stale completion cannot clear a newer cue. */
    private fun internalAudioObserver(timeoutMs: Long = 10_000L): (Boolean) -> Unit {
        var owner: HandsFreeAudioActivityMonitor? = null
        var token: Long? = null
        var generation = 0L
        return { playing ->
            val expected = ++generation
            val previousOwner = owner
            val previousToken = token
            token = null
            owner = null
            previousToken?.let { previousOwner?.endInternalAudio(it) }
            if (playing && generation == expected) {
                val monitor = handsFreeAudioMonitor
                val nextToken = monitor?.beginInternalAudio(timeoutMs)
                if (generation == expected && handsFreeAudioMonitor === monitor) {
                    owner = monitor
                    token = nextToken
                } else nextToken?.let { monitor?.endInternalAudio(it) }
            }
        }
    }

    private fun isPocketBluetoothListening(): Boolean = handsFreeStartedAt != 0L &&
        handsFreePocketListening.state.wakeMode == HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH

    private fun beginPocketBluetoothHandoff(address: String? = handsFreeAudioState.selectedBluetoothAddress) {
        if (!isPocketBluetoothListening()) return
        handsFreeBluetoothHandoffCheck?.let(handler::removeCallbacks)
        handsFreeBluetoothHandoffCheck = null
        handsFreeBluetoothHandoff.begin(address, SystemClock.elapsedRealtime())
        val deadline = handsFreeBluetoothHandoff.deadlineMs ?: return
        val expectedStartedAt = handsFreeStartedAt
        handsFreeBluetoothHandoffCheck = object : Runnable {
            override fun run() {
                if (handsFreeBluetoothHandoffCheck !== this) return
                clearPocketBluetoothHandoff()
                if (HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt)) {
                    updateHandsFreeAvailability()
                }
            }
        }.also { handler.postDelayed(it, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)) }
    }

    private fun clearPocketBluetoothHandoff() {
        handsFreeBluetoothHandoffCheck?.let(handler::removeCallbacks)
        handsFreeBluetoothHandoffCheck = null
        handsFreeBluetoothHandoff.clear()
    }

    private fun startHandsFreeAvailability(expectedStartedAt: Long) {
        handsFreeOptions = WakeListeningPreferences.read(this)
        handsFreeAvailabilityStarting = true
        pocketDecision = null
        pocketNoticeResult = null
        pocketBluetoothReady = false
        handsFreeSignalPolicy.reset()
        pocketHeadset.clear()
        handsFreePocketListening.reset()
        clearPocketBluetoothHandoff()
        handsFreePocketDetected = null
        handsFreeAudioState = HandsFreeAudioActivityMonitor.State()
        handsFreePocketPlayExitLease = null
        handsFreeControllerSignal = false
        handsFreeEnvironmentSuspended = false
        handsFreeAnnouncedReasons = null
        handsFreeGuardSpeechUnavailable = false
        if (handsFreeOptions.exitInPocket || handsFreeOptions.pauseForWeakBluetooth) {
            handsFreeGuardAnnouncement = HandsFreeGuardAnnouncement(this,
                onInternalAudioChanged = internalAudioObserver(12_000L),
                onPocketNotice = { active -> handsFreeAudioMonitor?.pocketNoticeChanged(active) })
        }
        handsFreeAudioMonitor = HandsFreeAudioActivityMonitor(this) { state ->
            if (!HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt)) return@HandsFreeAudioActivityMonitor
            handsFreeAudioState = state
            updateHandsFreeAvailability()
        }
        handsFreeAudioMonitor?.start()
        handsFreePocketMonitor = HandsFreePocketMonitor(this, pocketHeadset) { state ->
            if (!HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt)) return@HandsFreePocketMonitor
            handsFreePocketDetected = when (state.status) {
                HandsFreePocketStatus.POCKET -> true
                HandsFreePocketStatus.CLEAR, HandsFreePocketStatus.DISABLED -> false
                HandsFreePocketStatus.WAITING, HandsFreePocketStatus.UNAVAILABLE -> null
            }
            handsFreePocketDetail = state.diagnostic
            // Both stopping the signal reader and changing audio monitoring can
            // publish synchronously. Establish pocket priority before either.
            if (handsFreeSignalPolicy.pocketChanged(state.suppressSignal)) {
                switchPocketSignalMonitoring()
                if (!HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt)) return@HandsFreePocketMonitor
            }
            handsFreeAudioMonitor?.pocketChanged(
                enabled = handsFreeOptions.exitInPocket && handsFreeOptions.pocketBluetoothMic,
                pocket = handsFreePocketDetected,
                selectedBeforeEntry = pocketHeadset.recent(SystemClock.elapsedRealtime())
            )
            if (HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt)) updateHandsFreeAvailability()
        }.also { it.start(handsFreeOptions.exitInPocket, screenOffOnly = handsFreeOptions.pocketOnScreenOff) }
        if (handsFreeOptions.pauseForWeakBluetooth) {
            handsFreeSignalMonitor = HandsFreeBluetoothSignalMonitor(this) { sample ->
                if (handsFreeSignalPolicy.inPocket ||
                    !HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt)) return@HandsFreeBluetoothSignalMonitor
                if (sample.routeKnown) {
                    // Check the display and sensor evidence before the very sample
                    // that could otherwise latch a distance warning. Stopping the
                    // signal reader can synchronously publish a final callback.
                    pocketHeadset.selected(sample.address.takeIf { sample.connected }, SystemClock.elapsedRealtime())
                    handsFreePocketMonitor?.bluetoothSelected(sample.connected)
                    if (handsFreeSignalPolicy.inPocket ||
                        !HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt)) return@HandsFreeBluetoothSignalMonitor
                    handsFreeControllerSignal = sample.connected &&
                        sample.source == HandsFreeBluetoothSignalMonitor.Source.CONTROLLER_RAW
                }
                handsFreeSignalPolicy.observe(
                    enabled = true, routeKnown = sample.routeKnown, bluetooth = sample.connected,
                    address = sample.address,
                    controllerReading = sample.source == HandsFreeBluetoothSignalMonitor.Source.CONTROLLER_RAW,
                    rssiDbm = sample.rssiDbm, rawControllerRssi = sample.rawControllerRssi,
                    measuredAt = sample.measuredAt,
                    nowMs = SystemClock.elapsedRealtime(),
                    continuityEpoch = sample.continuityEpoch
                )
                handsFreeSignalDetail = sample.status
                updateHandsFreeAvailability()
            }.also { if (!handsFreeSignalPolicy.inPocket) it.start() }
        } else {
            handsFreeSignalDetail = "Bluetooth signal check is off."
        }
        handsFreeAvailabilityStarting = false
        updateHandsFreeAvailability()
    }

    private fun switchPocketSignalMonitoring() {
        handsFreeControllerSignal = false
        if (handsFreeSignalPolicy.inPocket) {
            pocketNoticeResult = null
            handsFreeSignalDetail = "Bluetooth signal checks off during pocket entry and listening."
            handsFreeSignalMonitor?.stop()
        } else if (handsFreeOptions.pauseForWeakBluetooth && !handsFreePocketExitPending) {
            handsFreeSignalDetail = "Checking Bluetooth signal again."
            handsFreeSignalMonitor?.start()
        }
        // Discard a stale distance warning or recovery cue on entry and an
        // unfinished pocket notice on removal. Never cancel a committed exit.
        if (handsFreePocketExitPending) return
        releaseHandsFreePocketExitWakeLock()
        handsFreeAnnouncedReasons = null
        handsFreeGuardSpeechUnavailable = false
        val lease = handsFreeGuardLease ?: return
        // Keep ownership during cancellation so an earlier media hold can unwind.
        handsFreeGuardAnnouncement?.cancel()
        if (handsFreeGuardLease == lease) {
            handsFreeGuardLease = null
            ControlOwnership.release(lease)
        }
    }

    private fun updateHandsFreeAvailability() {
        val previousReasons = handsFreeGuardReasons
        val previousMode = handsFreePocketListening.state.wakeMode
        val now = SystemClock.elapsedRealtime()
        val intentionalPlay = handsFreePocketPlayExitLease?.let(ControlOwnership::isCurrent) == true
        val expectedBluetoothHandoff = handsFreeBluetoothHandoff.allowsRouteGap(
            handsFreeAudioState.availableBluetoothAddresses,
            handsFreeAudioState.selectedBluetoothRouteAddress,
            now)
        val selected = handsFreeAudioState.selectedBluetoothAddress
        val current = handsFreeCapture?.pocketBluetoothAddress
        val bluetooth = when {
            expectedBluetoothHandoff -> true
            current != null && isPocketBluetoothListening() && selected != null && selected != current -> false
            selected != null -> true
            !handsFreeAudioState.bluetoothRouteKnown -> null
            // A selected Bluetooth media output can precede its communication
            // port. Do not end a pocket visit while that port is appearing.
            handsFreeAudioState.selectedBluetoothRouteAddress != null && !pocketBluetoothReady &&
                (handsFreeAudioState.mediaQuietSinceMs?.let {
                    now - it <= HandsFreeMediaQuietPeriod.QUIET_MS
                } != false) -> null
            // A headset can still be connected while Android moves the selected route.
            handsFreeAudioState.availableBluetoothAddresses.isNotEmpty() -> null
            else -> false
        }
        // A pocket Play owns its close/acknowledge/resume transition. Let its
        // bounded playback result finish; a call still interrupts immediately.
        if (!intentionalPlay || handsFreeAudioState.callActive == true) {
            handsFreePocketListening.observe(
                enabled = handsFreeOptions.exitInPocket,
                pocket = handsFreePocketDetected,
                bluetoothAvailable = bluetooth,
                useBluetoothMic = handsFreeOptions.pocketBluetoothMic,
                bluetoothListening = pocketBluetoothReady || handsFreePocketBluetoothRecording,
                mediaQuietSinceMs = handsFreeAudioState.mediaQuietSinceMs,
                mediaActive = handsFreeAudioState.mediaActive,
                callActive = handsFreeAudioState.callActive == true,
                nowMs = now
            )
        }
        val pocketState = handsFreePocketListening.state
        if (pocketState.wakeMode != HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH) {
            pocketBluetoothReady = false
            clearPocketBluetoothHandoff()
        }
        handsFreeGuardReasons = handsFreeSuspensionReasons(handsFreeSignalBlocked, pocketState.shouldEnd)
        holdForPocketQuiet(pocketState.waiting && bluetooth == true && handsFreeAudioState.mediaActive == false &&
            handsFreeAudioState.mediaQuietSinceMs?.let { now - it <= HandsFreeMediaQuietPeriod.QUIET_MS } == true)
        publishHandsFreeAvailability()
        if (handsFreeAvailabilityStarting || handsFreeStartedAt == 0L) return
        if (pocketState.exitReason == HandsFreePocketListeningPolicy.ExitReason.CALL) {
            interruptHandsFreeForAudio("Hands-free listening stopped for a call. Start listening again manually when ready.", forCall = true)
            return
        }
        if (pocketState.shouldEnd && pocketState.wakeMode == HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH) {
            interruptHandsFreeForAudio(pocketExitMessage())
            return
        }
        if (!handsFreeAvailabilityStarting && handsFreeStartedAt != 0L &&
            (previousMode != pocketState.wakeMode || previousReasons != handsFreeGuardReasons ||
                handsFreeEnvironmentSuspended || handsFreeCapture == null)) {
            resumeHandsFreeCommands()
        }
    }

    // The sensor lock ends at pocket confirmation. Cover just the quiet check
    // even if closing the idle recorder allows the CPU to sleep.
    private fun holdForPocketQuiet(needed: Boolean) {
        if (!needed) {
            pocketQuietLock?.let { runCatching { if (it.isHeld) it.release() } }
            pocketQuietLock = null
        } else if (pocketQuietLock?.isHeld != true) {
            pocketQuietLock = runCatching {
                getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RiderNotes:PocketQuiet")
                    .apply {
                        setReferenceCounted(false)
                        acquire(HandsFreeMediaQuietPeriod.QUIET_MS + 500L)
                    }
            }.getOrNull()
        }
    }

    private fun pocketWaitMessage(): String = when {
        handsFreeAudioState.mediaActive == true -> "Pocket · media playing. Listening resumes after a pause."
        handsFreeAudioState.mediaActive == null -> "Pocket · waiting for playback status."
        handsFreeAudioState.selectedBluetoothAddress == null -> "Pocket · waiting for a confirmed Bluetooth headset."
        else -> "Pocket · checking for 3 seconds of quiet."
    }

    private fun publishHandsFreeAvailability() {
        val details = buildList {
            val mode = when {
                !handsFreeOptions.exitInPocket -> "off"
                handsFreeOptions.pocketOnScreenOff -> "screen off only"
                else -> "proximity and light"
            }
            add("M17.4 · Pocket detection $mode · Bluetooth mic " +
                if (handsFreeOptions.exitInPocket && handsFreeOptions.pocketBluetoothMic) "enabled" else "off")
            if (handsFreeOptions.pauseForWeakBluetooth) {
                add(handsFreeSignalDetail)
                if (handsFreeSignalBlocked && handsFreeSignalWaiting) {
                    add("Paused after a weak signal · waiting for a valid recovery reading, or a switch to phone audio.")
                }
            }
            if (handsFreeOptions.exitInPocket) {
                val decision = when {
                    handsFreePocketExitPending -> pocketExitMessage()
                    handsFreePocketListening.state.waiting -> pocketWaitMessage()
                    handsFreePocketBluetoothRecording && isPocketBluetoothListening() -> "Pocket · standalone Bluetooth note."
                    isPocketBluetoothListening() && pocketBluetoothReady -> "Pocket · Bluetooth mic verified · standalone notes only."
                    isPocketBluetoothListening() -> "Pocket · preparing Bluetooth mic."
                    else -> null
                }
                if (decision != null) {
                    val detail = listOfNotNull(decision, pocketNoticeResult,
                        handsFreeAudioState.mediaDetail, handsFreeAudioState.headsetDetail).joinToString("\n")
                    pocketDecision = detail
                    add(detail)
                }
                add(handsFreePocketDetail)
                if (decision == null) pocketDecision?.let { add("Last pocket check · $it") }
            }
            if (handsFreeGuardSpeechUnavailable) add("Spoken status unavailable · check this status or the notification.")
        }.joinToString("\n").takeIf { it.isNotBlank() }
        HandsFreeSession.updateAvailability(handsFreeGuardReasons, details, handsFreeEnvironmentSuspended)
    }

    private fun handsFreeEnvironmentMessage(): String {
        if (handsFreePocketExitPending) return pocketExitMessage()
        if (handsFreeSignalBlocked && handsFreeSignalWaiting) {
            return "Hands-free temporarily suspended · waiting to verify Bluetooth signal recovery. " +
                "The original 6-hour session deadline still applies."
        }
        return handsFreeSuspensionMessage(handsFreeGuardReasons)
    }

    private fun pocketExitMessage(): String = when (handsFreePocketListening.state.exitReason) {
        HandsFreePocketListeningPolicy.ExitReason.CALL -> "Hands-free stopped for a call. Start listening again manually when ready."
        HandsFreePocketListeningPolicy.ExitReason.PLAY_FROM_POCKET -> "Media resumed · hands-free ended. Start listening again manually when ready."
        HandsFreePocketListeningPolicy.ExitReason.MEDIA_STARTED -> "Playback started while using the pocket Bluetooth mic · hands-free ended."
        HandsFreePocketListeningPolicy.ExitReason.POCKET -> "Phone in pocket · Bluetooth mic option off · hands-free ended."
        else -> "Phone is in a pocket and a Bluetooth microphone is unavailable · hands-free ended. Start listening again manually when ready."
    }

    private fun interruptHandsFreeForAudio(message: String, forCall: Boolean = false) {
        if (handsFreeStartedAt == 0L) return
        val lease = recordingLease?.takeIf(::isCurrentRecording)
        if (lease != null) {
            if (forCall) deferResumeUntilCallEnds = true
            recordingEndCommand = null
            recordingEndCommandCanControlMedia = false
            recordingEndCommandFromPocketBluetooth = false
        }
        endHandsFreeListening(message, cancelAcceptedPlayback = true)
        // Release an active note's input promptly and preserve whatever has been
        // recorded. Stopping the idle session alone must not leave its mic live.
        if (lease != null && !stopping) {
            stopAndSave(if (forCall) "incoming call" else "media started during pocket Bluetooth listening",
                deferMediaResume = forCall, expectedLease = lease)
        } else if (lease != null && forCall) {
            announcement.cancel()
            stopHandler.removeCallbacksAndMessages(null)
            releaseStopTone()
            finishRecordedNote(lease)
        }
    }

    /** Called only when no command/recording owns control. Those operations finish normally. */
    private fun suspendForHandsFreeEnvironment(): Boolean {
        // Close the idle mic before the notice. The player's temporary focus
        // loss cannot qualify the Bluetooth microphone for a quiet period.
        if (handsFreePocketListening.state.waiting && handsFreeGuardReasons.isEmpty()) {
            val capture = handsFreeCapture
            if (capture?.pauseForEnvironmentIfIdle() == false) return true
            if (handsFreePocketListening.needsPlaybackNotice(handsFreeAudioState.mediaActive)) {
                acquireHandsFreePocketExitWakeLock(forNotice = true)
            } else releaseHandsFreePocketExitWakeLock()
            handsFreeEnvironmentSuspended = true
            val message = pocketWaitMessage()
            if (HandsFreeSession.state.value.message != message) {
                HandsFreeSession.updateMessage(message)
                updateNotification(message)
            }
            publishHandsFreeAvailability()
            if (capture != null) {
                closeHandsFreeCapture { if (hasLiveHandsFreeSession()) resumeHandsFreeCommands() }
            } else if (handsFreePocketListening.needsPlaybackNotice(handsFreeAudioState.mediaActive)) {
                announceHandsFreeAvailability(emptySet(), pocketPlayback = true)
            }
            return true
        }
        if (handsFreeGuardReasons.isNotEmpty()) {
            // Inline Back can acquire control on the PCM reader. Freeze idle
            // admission under the capture lock before closing its microphone.
            if (handsFreeCapture?.pauseForEnvironmentIfIdle() == false) return true
            acquireHandsFreePocketExitWakeLock()
            handsFreeEnvironmentSuspended = true
            publishHandsFreeAvailability()
            val message = handsFreeEnvironmentMessage()
            HandsFreeSession.updateMessage(message)
            updateNotification(message)
            if (handsFreeCapture != null) {
                if (!handsFreePocketExitPending) beginPocketBluetoothHandoff()
                closeHandsFreeCapture { if (hasLiveHandsFreeSession()) resumeHandsFreeCommands() }
            } else if (handsFreeAnnouncedReasons != handsFreeGuardReasons) {
                announceHandsFreeAvailability(handsFreeGuardReasons)
            }
            return true
        }
        if (handsFreeEnvironmentSuspended) {
            releaseHandsFreePocketExitWakeLock()
            if (handsFreeAnnouncedReasons?.isNotEmpty() == true) {
                HandsFreeSession.updateMessage("Conditions cleared · resuming hands-free listening.")
                updateNotification("Conditions cleared · resuming hands-free listening")
                announceHandsFreeAvailability(emptySet())
                return true
            }
            handsFreeEnvironmentSuspended = false
            publishHandsFreeAvailability()
        }
        return false
    }

    private fun announceHandsFreeAvailability(
        reasons: Set<HandsFreeSuspensionReason>,
        pocketPlayback: Boolean = false
    ) {
        if (!hasLiveHandsFreeSession() || handsFreeGuardLease != null || handsFreeCapture != null) return
        val lease = ControlOwnership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT) ?: return
        val expectedStartedAt = handsFreeStartedAt
        val endsForPocket = HandsFreeSuspensionReason.POCKET in reasons
        handsFreeGuardLease = lease
        if (endsForPocket) {
            // Another accepted operation may have run after microphone closure.
            // Give the terminal cue its own bounded awake window.
            releaseHandsFreePocketExitWakeLock()
            acquireHandsFreePocketExitWakeLock()
        }
        if (!pocketPlayback) handsFreeAnnouncedReasons = reasons.toSet()
        val words = if (pocketPlayback) {
            "You are in pocket mode."
        } else if (endsForPocket) {
            handsFreeSuspensionSpeech(reasons)
        } else if (HandsFreeSuspensionReason.WEAK_BLUETOOTH in reasons && handsFreeSignalWaiting) {
            "Bluetooth signal recovery cannot be checked yet. Hands-free listening remains paused."
        } else handsFreeSuspensionSpeech(reasons, estimatedAway = handsFreeControllerSignal)
        val speaker = handsFreeGuardAnnouncement
        // null means the decision changed before speech was attempted.
        fun complete(spoken: Boolean?) {
            if (handsFreeGuardLease != lease) return
            if (endsForPocket) {
                // Keep the reservation through session shutdown. Sensor clearing
                // or an old cue callback cannot reopen this ended session.
                if (ControlOwnership.isCurrent(lease) &&
                    HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt) && hasLiveHandsFreeSession()) {
                    endHandsFreeListening(pocketExitMessage() +
                        if (spoken == true) "" else " Spoken status was unavailable.")
                }
                return
            }
            handsFreeGuardLease = null
            if (pocketPlayback) {
                releaseHandsFreePocketExitWakeLock()
                if (spoken != null) {
                    val retry = !spoken && handsFreePocketListening.retryPlaybackNotice()
                    pocketNoticeResult = when {
                        spoken -> "Pocket announcement completed."
                        retry -> "Pocket announcement pending retry during playback."
                        else -> "Pocket announcement unavailable."
                    }
                }
            }
            handsFreeGuardSpeechUnavailable = !pocketPlayback && spoken == false
            if (!pocketPlayback && reasons.isEmpty() && handsFreeGuardReasons.isEmpty()) handsFreeEnvironmentSuspended = false
            publishHandsFreeAvailability()
            ControlOwnership.release(lease)
            // A callback after six hours, app entry, or Stop cannot rearm input.
            if (HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt) && hasLiveHandsFreeSession()) {
                resumeHandsFreeCommands()
            }
        }
        // The microphone has closed and released its route. Allow the media output
        // to settle before speaking; this timer neither renews nor bypasses expiry.
        handler.postDelayed({
            if (handsFreeGuardLease != lease || !ControlOwnership.isCurrent(lease) || !hasLiveHandsFreeSession()) return@postDelayed
            if (!endsForPocket && (handsFreeGuardReasons != reasons ||
                    (pocketPlayback && !handsFreePocketListening.takePlaybackNotice(handsFreeAudioState.mediaActive)))) {
                handsFreeAnnouncedReasons = null
                complete(null)
            } else if (speaker == null) {
                complete(false)
            } else {
                if (pocketPlayback) {
                    pocketNoticeResult = "Pocket announcement requested."
                    publishHandsFreeAvailability()
                }
                // Terminal pocket entry must also be audible with a player
                // that cannot acknowledge a transport pause.
                speaker.play(words, lease, ::complete, overMedia = pocketPlayback || endsForPocket)
            }
        }, 200L)
    }

    private fun acquireHandsFreePocketExitWakeLock(forNotice: Boolean = false) {
        if ((!handsFreePocketExitPending && !forNotice) || handsFreePocketExitWakeLock?.isHeld == true) return
        // Only the idle close-and-announce transition needs this lock. The fixed
        // bound covers microphone handoff and bounded local speech, never a note.
        handsFreePocketExitWakeLock = runCatching {
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RiderNotes:HandsFreePocketExit")
                .apply {
                    setReferenceCounted(false)
                    acquire(HANDS_FREE_HANDOFF_TIMEOUT_MS + 15_000L)
                }
        }.getOrNull()
    }

    private fun releaseHandsFreePocketExitWakeLock() {
        handsFreePocketExitWakeLock?.let { runCatching { if (it.isHeld) it.release() } }
        handsFreePocketExitWakeLock = null
    }

    private fun stopHandsFreeAvailability() {
        holdForPocketQuiet(false)
        clearPocketBluetoothHandoff()
        handsFreeAudioMonitor?.stop()
        handsFreeAudioMonitor = null
        handsFreeAudioState = HandsFreeAudioActivityMonitor.State()
        handsFreePocketDetected = null
        handsFreePocketPlayExitLease = null
        handsFreePocketMonitor?.stop()
        handsFreePocketMonitor = null
        handsFreeSignalMonitor?.stop()
        handsFreeSignalMonitor = null
        handsFreeGuardAnnouncement?.close()
        handsFreeGuardAnnouncement = null
        handsFreeGuardLease?.let(ControlOwnership::release)
        handsFreeGuardLease = null
        handsFreeGuardReasons = emptySet()
        handsFreePocketListening.reset()
        releaseHandsFreePocketExitWakeLock()
        handsFreeEnvironmentSuspended = false
        handsFreeAnnouncedReasons = null
        handsFreeAvailabilityStarting = false
        handsFreeSignalPolicy.reset()
        pocketHeadset.clear()
        handsFreeControllerSignal = false
    }

    private fun scheduleHandsFreeExpiration(expectedStartedAt: Long) {
        cancelHandsFreeExpiration()
        val expiry = object : Runnable {
            override fun run() {
                if (!HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt) ||
                    !hasLiveHandsFreeSession()) return
                // Handler delays use uptime; the actual admission deadline always
                // uses elapsedRealtime, including any time the device slept.
                handler.postDelayed(this,
                    HandsFreeSessionLifetime.remaining(expectedStartedAt, SystemClock.elapsedRealtime()).coerceAtLeast(1L))
            }
        }
        handsFreeExpiration = expiry
        handler.postDelayed(expiry,
            HandsFreeSessionLifetime.remaining(expectedStartedAt, SystemClock.elapsedRealtime()))
    }

    private fun cancelHandsFreeExpiration() {
        handsFreeExpiration?.let(handler::removeCallbacks)
        handsFreeExpiration = null
    }

    /** Gates queued work as well as microphone rearming after another owner finishes. */
    private fun hasLiveHandsFreeSession(): Boolean {
        val startedAt = handsFreeStartedAt
        if (serviceDestroyed || startedAt == 0L) return false
        val session = HandsFreeSession.state.value
        if (HandsFreeSessionLifetime.canListen(startedAt, session.startedAtElapsedMs, SystemClock.elapsedRealtime())) return true
        val message = if (session.startedAtElapsedMs == startedAt) HandsFreeEndReason.TIMEOUT.message
            else session.message?.takeIf { !session.isActive } ?: HandsFreeEndReason.USER.message
        endHandsFreeListening(message)
        return false
    }

    private fun markMissedWake(intent: Intent) {
        val expected = intent.getLongExtra(EXTRA_HANDS_FREE_STARTED_AT, 0L)
        val capture = handsFreeCapture
        val token = capture?.missedWakeToken
        val current = HandsFreeSession.state.value
        val eligible = token != null && token == intent.data?.fragment && token == current.missedWakeToken &&
            HandsFreeSessionLifetime.matches(expected, handsFreeStartedAt) &&
            HandsFreeSessionLifetime.canListen(expected, current.startedAtElapsedMs, SystemClock.elapsedRealtime()) &&
            !serviceDestroyed && !handsFreeSuspendedForOwner && !handsFreeEnableCue.pending(expected) &&
            shouldResumeHandsFreeListening(
                sessionActive = current.isActive,
                currentLease = ControlOwnership.snapshot.lease,
                recordingFlowActive = recordingLease != null || recordingFlowRequestedAtElapsedMs != 0L ||
                    RecordingController.isRecordingOrStarting || RecordingController.isFinishingRecording,
                captureClosing = afterHandsFreeCaptureClosed != null,
                environmentSuspended = handsFreeGuardReasons.isNotEmpty() || handsFreeEnvironmentSuspended ||
                    handsFreePocketListening.state.waiting
            )
        if (eligible && capture?.markMissedWake() == true) return
        Toast.makeText(this, "No new wake audio available. Mark a miss while listening.", Toast.LENGTH_SHORT).show()
        if (handsFreeStartedAt == 0L && afterHandsFreeCaptureClosed == null && !handsFreeEndChimePlaying &&
            recordingLease == null && !RecordingController.isFinishingRecording) stopIdleHandsFreeService()
    }

    private fun openHandsFreeCapture() {
        if (!hasLiveHandsFreeSession() || handsFreeCapture != null || !shouldResumeHandsFreeListening(
                sessionActive = handsFreeStartedAt != 0L,
                currentLease = ControlOwnership.snapshot.lease,
                recordingFlowActive = recordingLease != null || recordingFlowRequestedAtElapsedMs != 0L,
                captureClosing = afterHandsFreeCaptureClosed != null,
                environmentSuspended = handsFreeGuardReasons.isNotEmpty() || handsFreeEnvironmentSuspended ||
                    handsFreePocketListening.state.waiting
            )) return
        val pocketAddress = if (isPocketBluetoothListening()) {
            val address = handsFreeAudioState.selectedBluetoothAddress ?: handsFreeBluetoothHandoff.address
            if (address == null) {
                handsFreeAudioMonitor?.refresh()
                return
            }
            beginPocketBluetoothHandoff(address)
            address
        } else null
        lateinit var capture: HandsFreeCommandCapture
        handsFreeEnableCue.openingMicrophone()
        capture = HandsFreeCommandCapture(
            this,
            preferBluetoothWake = pocketAddress != null,
            pocketBluetoothAddress = pocketAddress,
            startPaused = handsFreeEnableCue.pending(handsFreeStartedAt),
            onInternalAudioChanged = internalAudioObserver(),
            onResult = { result, lease ->
                if (handsFreeCapture === capture && handsFreeStartedAt != 0L &&
                    ControlOwnership.isCurrent(lease) && canHandleHandsFreeCommand()) {
                    handsFreeCommandLease = lease
                    // Capture has already published the recognized words and
                    // decoder status. Keep those visible through command handling.
                    when (result) {
                        is LockScreenVoiceCommandDetector.Result.Command -> handleHandsFreeCommand(result.command, lease)
                        LockScreenVoiceCommandDetector.Result.Unclear -> suspendHandsFreeCommand(capture, lease)
                    }
                } else {
                    ControlOwnership.release(lease)
                }
            },
            onCommandWindowExpired = { lease ->
                if (handsFreeCapture === capture && handsFreeStartedAt != 0L &&
                    ControlOwnership.isCurrent(lease) && canHandleHandsFreeCommand()) {
                    val defaultRewind = capture.takeSilentRewindOnTimeout(lease)
                    if (defaultRewind != null) {
                        handsFreeCommandLease = lease
                        HandsFreeSession.updateMessage("No duration heard · rewinding ${defaultRewind.seconds} seconds.")
                        handleHandsFreeCommand(defaultRewind, lease)
                    } else suspendHandsFreeCommand(capture, lease)
                } else {
                    ControlOwnership.release(lease)
                }
            },
            onReady = {
                if (handsFreeCapture === capture && handsFreeStartedAt != 0L) {
                    handsFreeEnableCue.microphoneReady()
                    HandsFreeSession.setMissedWakeToken(capture.missedWakeToken)
                    // A replacement reader may become ready while another owner
                    // holds input. Publish its action on the first idle resume.
                    missedWakeNoticePending = capture.missedWakeToken != null
                    if (capture.preferBluetoothWake && isPocketBluetoothListening() && afterHandsFreeCaptureClosed == null) {
                        pocketBluetoothReady = true
                        clearPocketBluetoothHandoff()
                        publishHandsFreeAvailability()
                    }
                    if (handsFreeGuardReasons.isNotEmpty() || handsFreeEnvironmentSuspended ||
                        handsFreeEnableCue.pending(handsFreeStartedAt)) {
                        resumeHandsFreeCommands()
                    } else if (ControlOwnership.snapshot.lease == null) {
                        showHandsFreeReady(capture)
                        if (handsFreeReminderPending && capture.pauseForAnnouncement()) announceHandsFreeReminder(capture)
                    } else reconcileControlOwnership()
                }
            },
            onWakeStatus = { message ->
                if (handsFreeCapture === capture && handsFreeStartedAt != 0L && !handsFreeEnvironmentSuspended) {
                    HandsFreeSession.updateMessage(message)
                    updateNotification(message)
                }
            },
            onDiagnostics = { details ->
                if (handsFreeCapture === capture && handsFreeStartedAt != 0L) {
                    HandsFreeSession.updateDiagnostics(details)
                }
            },
            onWakeDetected = { words ->
                if (handsFreeCapture === capture && handsFreeStartedAt != 0L) {
                    HandsFreeSession.recordWakePhrase(words)
                }
            },
            onCommandDecoded = { words, engine, decodeMs, decision ->
                if (handsFreeCapture === capture && handsFreeStartedAt != 0L) {
                    HandsFreeSession.recordCommandWords(words, engine, decodeMs, decision)
                }
            },
            onFailure = { message ->
                if (handsFreeCapture === capture && afterHandsFreeCaptureClosed == null) {
                    if (capture.preferBluetoothWake) {
                        HandsFreeSession.updateDiagnostics("Pocket Bluetooth mic · $message")
                    }
                    endHandsFreeListening(message)
                }
            },
            onClosed = {
                if (handsFreeCapture === capture) {
                    HandsFreeSession.setMissedWakeToken(null)
                    missedWakeNoticePending = false
                    handsFreeCapture = null
                    handler.removeCallbacks(handsFreeHandoffTimeout)
                    val continuation = afterHandsFreeCaptureClosed
                    afterHandsFreeCaptureClosed = null
                    if (continuation != null) {
                        continuation()
                    } else if (handsFreeStartedAt != 0L && !handsFreeRecording &&
                        !handsFreeSuspendedForOwner && !handsFreeEnvironmentSuspended && recordingLease == null) {
                        endHandsFreeListening("Hands-free microphone stopped.")
                    }
                }
            }
        )
        handsFreeCapture = capture
        try {
            capture.start()
        } catch (_: RuntimeException) {
            handsFreeCapture = null
            endHandsFreeListening("Hands-free microphone could not start.")
        }
    }

    private fun showHandsFreeReady(capture: HandsFreeCommandCapture) {
        missedWakeNoticePending = false
        HandsFreeSession.updateMessage("Say Chit-Chat Notes, Tik-Tik Notes, Panda Notes, Hey Notes or Rider Notes.")
        updateNotification(if (capture.preferBluetoothWake)
            "Bluetooth wake listening · standalone notes" else "Hands-free · say your wake phrase")
    }

    private fun canHandleHandsFreeCommand(): Boolean {
        if (!hasLiveHandsFreeSession()) return false
        if (HandsFreeSession.batteryTooLow(this)) {
            endHandsFreeListening(HANDS_FREE_BATTERY_MESSAGE, lowBattery = true)
            return false
        }
        if (CallControlGateway.hasOngoingCall(this)) {
            interruptHandsFreeForAudio("Hands-free listening stopped for a call. Start listening again manually when ready.", forCall = true)
            return false
        }
        return true
    }

    private fun handleHandsFreeCommand(command: VoiceCommand, lease: ControlLease) {
        val fromPocketBluetooth = handsFreeCapture?.preferBluetoothWake == true || isPocketBluetoothListening()
        if (handsFreeCommandLease != lease || !ControlOwnership.isCurrent(lease)) return
        when (command) {
            VoiceCommand.ExitHandsFree -> {
                HandsFreeSession.updateMessage("Ending hands-free listening…")
                updateNotification("Ending hands-free listening…")
                announceHandsFreeCue(VoiceCommandFeedback.Cue.SESSION_CLOSE, lease, endSessionAfterCue = true)
            }
            VoiceCommand.Record, VoiceCommand.RecordStandalone -> {
                val standalone = fromPocketBluetooth || command == VoiceCommand.RecordStandalone
                val speakerTarget = if (standalone) null else handsFreeCapture?.speakerTargetFor(lease)
                // A headset player can pause itself when the wake cue takes focus.
                // Keep its prior state only for the same identified, linked item.
                val beforeCue = if (standalone || speakerTarget != null) null else
                    handsFreeCapture?.playbackTargetFor(lease) as? MediaControlGateway.VoicePlaybackTarget.Available
                val refusal = runCatching {
                    RecordingController.prepareHandsFreeRecording(this,
                        standalone = standalone, lease = lease, speakerTarget = speakerTarget,
                        voiceCommandMedia = beforeCue?.takeIf { it.wasPlaying && it.media.item != null }?.media)
                }.getOrElse { "Hands-free recording could not start." }
                if (refusal != null) {
                    if (speakerTarget != null) ButtonEventStore.record(ButtonEvent.recordingResult(refusal, false))
                    HandsFreeSession.updateMessage(refusal)
                    val cue = if (refusal == DeviceStorage.retry) {
                        DeviceStorageAlerts.show(refusal)
                        VoiceCommandFeedback.Cue.STORAGE_FULL
                    } else {
                        VoiceCommandFeedback.Cue.RECORD_UNAVAILABLE
                    }
                    announceHandsFreeCue(cue, lease)
                    return
                }
                recordingLease = lease
                handsFreeCommandLease = null
                handsFreeRecording = true
                speakerRecordingTarget = speakerTarget as? MediaControlGateway.VoicePlaybackTarget.Available
                handsFreePocketBluetoothRecording = fromPocketBluetooth
                handsFreePocketBluetoothAddress = (handsFreeCapture?.pocketBluetoothAddress ?:
                    handsFreeAudioState.selectedBluetoothAddress ?: handsFreeBluetoothHandoff.address).takeIf { fromPocketBluetooth }
                HandsFreeSession.updateMessage("Preparing a voice note…")
                if (fromPocketBluetooth) beginPocketBluetoothHandoff(handsFreePocketBluetoothAddress)
                closeHandsFreeCapture {
                    if (isCurrentRecording(lease)) startRecordingFlow(
                        lease = lease, topic = false, useVoiceControl = true, assistantSessionId = null)
                }
            }
            VoiceCommand.RequestRewindDuration -> {
                val capture = handsFreeCapture
                val prompt = capture?.prepareRewindDuration(lease)
                if (prompt != null) {
                    HandsFreeSession.updateMessage("Back · how many seconds?")
                    announceHandsFreeCue(VoiceCommandFeedback.Cue.REWIND_AMOUNT, lease,
                        promptCapture = capture, rewindPrompt = prompt)
                } else if (capture != null) suspendHandsFreeCommand(capture, lease)
                else finishHandsFreeCommand(lease)
            }
            VoiceCommand.Stop, VoiceCommand.Pause, VoiceCommand.Play,
            VoiceCommand.VolumeUp, VoiceCommand.VolumeDown, is VoiceCommand.Rewind -> {
                if (!ControlOwnership.promote(lease, ControlOperation.PLAYBACK)) {
                    HandsFreeSession.recordMediaCommandDiagnostic("$command · Not applied · control changed")
                    finishHandsFreeCommand(lease)
                    return
                }
                ControlOwnership.markActive(lease)
                val playAndExit = fromPocketBluetooth && command == VoiceCommand.Play
                val commandTarget = when (command) {
                    // The cue can make an audiobook pause on focus loss. Retain the
                    // exact session and item that were playing before that cue.
                    VoiceCommand.Stop, VoiceCommand.Pause ->
                        (handsFreeCapture?.playbackTargetFor(lease) as? MediaControlGateway.VoicePlaybackTarget.Available)
                            ?.takeIf { it.wasPlaying }
                    VoiceCommand.Play ->
                        (handsFreeCapture?.speakerTargetFor(lease) as? MediaControlGateway.VoicePlaybackTarget.Available)
                            ?.takeIf { it.wasPlaying && it.media.item != null }
                    is VoiceCommand.Rewind -> handsFreeCapture?.playbackTargetFor(lease)
                    VoiceCommand.VolumeUp, VoiceCommand.VolumeDown -> handsFreeCapture?.volumeTargetFor(lease)
                    else -> null
                }
                val pause = command == VoiceCommand.Stop || command == VoiceCommand.Pause
                val action = if (command == VoiceCommand.Stop) "Stop → Pause" else command.toString()
                HandsFreeSession.recordMediaCommandDiagnostic("$action · Waiting for command mic release")
                val perform = {
                  try {
                    HandsFreeSession.recordMediaCommandDiagnostic("$action · Checking player")
                    handsFreePlayback.perform(if (command == VoiceCommand.Stop) VoiceCommand.Pause else command, lease, commandTarget) { result ->
                        if (handsFreeCommandLease == lease && ControlOwnership.isCurrent(lease)) {
                            val outcome = when {
                                result.status != MediaControlGateway.VoicePlaybackStatus.SUCCESS -> "Not confirmed"
                                pause -> "Pause confirmed by player"
                                else -> "Completed"
                            }
                            HandsFreeSession.recordMediaCommandDiagnostic("$action · $outcome · ${result.message}" +
                                result.diagnostic?.let { "\n$it" }.orEmpty())
                            HandsFreeSession.updateMessage(result.message)
                            finishPocketPlayIfNeeded(lease, playAndExit, result)
                        }
                        finishHandsFreeCommand(lease)
                    }
                  } catch (failure: RuntimeException) {
                    HandsFreeSession.recordMediaCommandDiagnostic("$action · Failed · ${failure.javaClass.simpleName}")
                    handsFreePlayback.cancel()
                    if (handsFreePocketPlayExitLease == lease) {
                        handsFreePocketPlayExitLease = null
                        handsFreeAudioMonitor?.refresh()
                        updateHandsFreeAvailability()
                    }
                    finishHandsFreeCommand(lease)
                  }
                }
                if (playAndExit) {
                    handsFreePocketPlayExitLease = lease
                    beginPocketBluetoothHandoff()
                    // Idle Bluetooth mode deliberately retains SCO for commands.
                    // Playback needs a full native close before the media route.
                    closeHandsFreeCapture {
                        if (handsFreeCommandLease == lease && ControlOwnership.isCurrent(lease) &&
                            canHandleHandsFreeCommand()) perform()
                    }
                } else afterHandsFreeCommandAudioRelease(lease, perform)
            }
        }
    }

    private fun finishPocketPlayIfNeeded(
        lease: ControlLease,
        fromPocketBluetooth: Boolean,
        result: MediaControlGateway.VoicePlaybackResult
    ) {
        if (!fromPocketBluetooth || handsFreePocketPlayExitLease != lease) return
        handsFreePocketPlayExitLease = null
        if (result.status == MediaControlGateway.VoicePlaybackStatus.SUCCESS || handsFreeAudioState.mediaActive == true) {
            handsFreePocketListening.requestPlayExit(fromPocketBluetooth = true)
            endHandsFreeListening("${result.message} · hands-free ended. Start listening again manually when ready.")
        } else {
            // No media/failed playback must not end an otherwise eligible session.
            handsFreeAudioMonitor?.refresh()
            updateHandsFreeAvailability()
        }
    }

    private fun suspendHandsFreeCommand(capture: HandsFreeCommandCapture, lease: ControlLease) {
        if (handsFreeCapture !== capture || !ControlOwnership.isCurrent(lease) ||
            !capture.suspendTurn(lease)) return
        // Claim the terminal transition once before playing the tone. The capture stays
        // paused through the cue, then excludes five seconds of wake audio.
        handsFreeCommandLease = lease
        HandsFreeSession.updateMessage("Wake-up suspended · wake listening resumes in 5 seconds.")
        updateNotification("Hands-free · waiting for your next wake phrase")
        announceHandsFreeCue(VoiceCommandFeedback.Cue.WAKE_SUSPENDED, lease)
    }

    private fun announceHandsFreeCue(
        cue: VoiceCommandFeedback.Cue,
        lease: ControlLease,
        promptCapture: HandsFreeCommandCapture? = null,
        rewindPrompt: HandsFreeCommandTurn.Prompt? = null,
        endSessionAfterCue: Boolean = false
    ) {
        val expectedStartedAt = handsFreeStartedAt
        fun completeCue() {
            if (handsFreeCommandLease != lease) return
            if (endSessionAfterCue) {
                // Keep input reserved until the closing cue finishes. A late cue
                // cannot end a different session or return this one to listening.
                if (ControlOwnership.isCurrent(lease) &&
                    HandsFreeSessionLifetime.matches(expectedStartedAt, handsFreeStartedAt)) {
                    endHandsFreeListening(HANDS_FREE_EXIT_MESSAGE)
                } else finishHandsFreeCommand(lease)
                return
            }
            if (promptCapture != null && rewindPrompt != null) {
                // Multiple stages deliberately share a lease. An old callback
                // must neither reopen input nor release a newer same-lease step.
                if (handsFreeCapture !== promptCapture || !promptCapture.isCurrentPrompt(rewindPrompt) ||
                    !canHandleHandsFreeCommand()) return
                when (promptCapture.resumeAfterPrompt(rewindPrompt)) {
                    is HandsFreeCommandTurn.Resume.Ready -> {
                        // Capture adopted the reservation without an ownership gap.
                        handsFreeCommandLease = null
                    }
                    HandsFreeCommandTurn.Resume.Expired -> suspendHandsFreeCommand(promptCapture, lease)
                    HandsFreeCommandTurn.Resume.Stale -> Unit
                }
            } else finishHandsFreeCommand(lease)
        }
        fun playCue() {
            if (handsFreeCommandLease != lease || !ControlOwnership.isCurrent(lease) || !canHandleHandsFreeCommand()) return
            try {
                val capture = handsFreeCapture
                handsFreePlayback.announce(cue, lease, wakeTarget = capture?.playbackTargetFor(lease),
                    speakerWake = capture?.speakerTargetFor(lease) != null) {
                    if (cue == VoiceCommandFeedback.Cue.WAKE_SUSPENDED) {
                        handler.postDelayed({ completeCue() }, 80L)
                    } else completeCue()
                }
            } catch (_: RuntimeException) {
                handsFreePlayback.cancel()
                completeCue()
            }
        }
        if (promptCapture != null && rewindPrompt != null) {
            guardPocketReturnFromPhoneCapture(promptCapture)
            if (!promptCapture.preparePromptAudio(rewindPrompt, ::playCue)) finishHandsFreeCommand(lease)
        } else afterHandsFreeCommandAudioRelease(lease, ::playCue)
    }

    private fun afterHandsFreeCommandAudioRelease(lease: ControlLease, action: () -> Unit) {
        val capture = handsFreeCapture
        guardPocketReturnFromPhoneCapture(capture)
        val continueIfCurrent = {
            if (handsFreeCommandLease == lease && ControlOwnership.isCurrent(lease) && canHandleHandsFreeCommand()) {
                action()
            }
        }
        if (capture == null) continueIfCurrent() else capture.releaseCommandAudio(continueIfCurrent)
    }

    private fun guardPocketReturnFromPhoneCapture(capture: HandsFreeCommandCapture?) {
        if (isPocketBluetoothListening() && capture?.preferBluetoothWake == false) {
            // Pocket detection can occur during a command admitted on the old
            // phone capture. Its temporary SCO release precedes the idle swap.
            beginPocketBluetoothHandoff(handsFreeAudioState.selectedBluetoothAddress ?:
                handsFreeBluetoothHandoff.address)
        }
    }

    private fun finishHandsFreeCommand(lease: ControlLease) {
        if (handsFreeCommandLease != lease) return
        if (recordedNotePlaybackLease == lease) {
            recordedNotePlaybackLease = null
            releaseRecordingWakeLock()
        }
        handsFreeCommandLease = null
        ControlOwnership.release(lease)
        if (handsFreeStartedAt != 0L) resumeHandsFreeCommands() else stopIdleHandsFreeService()
    }

    private fun resumeHandsFreeCommands() {
        if (!hasLiveHandsFreeSession() || !shouldResumeHandsFreeListening(
                sessionActive = handsFreeStartedAt != 0L,
                currentLease = ControlOwnership.snapshot.lease,
                recordingFlowActive = recordingLease != null || recordingFlowRequestedAtElapsedMs != 0L ||
                    RecordingController.isRecordingOrStarting || RecordingController.isFinishingRecording,
                captureClosing = afterHandsFreeCaptureClosed != null
            ) || !canHandleHandsFreeCommand()) return
        if (suspendForHandsFreeEnvironment()) return
        handsFreeSuspendedForOwner = false
        HandsFreeSession.updateOwnership(ControlOwnership.snapshot, suspended = false)
        val capture = handsFreeCapture
        if (capture == null) {
            openHandsFreeCapture()
            return
        }
        if (capture.preferBluetoothWake != isPocketBluetoothListening()) {
            if (!capture.pauseForEnvironmentIfIdle()) return
            if (isPocketBluetoothListening()) beginPocketBluetoothHandoff()
            updateNotification(if (isPocketBluetoothListening())
                "Switching to Bluetooth wake listening · standalone notes" else "Switching to phone wake listening")
            closeHandsFreeCapture { if (hasLiveHandsFreeSession()) resumeHandsFreeCommands() }
            return
        }
        if (handsFreeEnableCue.pending(handsFreeStartedAt)) {
            // Until the first ready callback the reader stays paused. A transient
            // owner can defer this cue without admitting speech or losing it.
            val lease = handsFreeEnableCue.take(handsFreeStartedAt) {
                ControlOwnership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT)
            } ?: return
            handsFreeCommandLease = lease
            HandsFreeSession.updateMessage("Wait for the announcement to finish, then say your wake phrase.")
            announcement.playResource(R.raw.cue_hands_free_enabled) {
                if (handsFreeCapture === capture && ControlOwnership.isCurrent(lease) && hasLiveHandsFreeSession()) {
                    showHandsFreeReady(capture)
                    finishHandsFreeCommand(lease)
                }
            }
        } else if (handsFreeReminderPending) announceHandsFreeReminder(capture) else {
            if (missedWakeNoticePending) showHandsFreeReady(capture)
            capture.continueListening()
        }
    }

    private fun announceHandsFreeReminder(capture: HandsFreeCommandCapture) {
        if (!hasLiveHandsFreeSession()) return
        val lease = ControlOwnership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT) ?: return
        handsFreeCommandLease = lease
        handsFreeReminderPending = false
        announcement.playResource(R.raw.cue_hands_free_still_listening) {
            if (handsFreeCapture === capture && ControlOwnership.isCurrent(lease)) finishHandsFreeCommand(lease)
        }
    }

    private fun checkHandsFreeReminder() {
        if (!hasLiveHandsFreeSession()) return
        if (handsFreeReminderAt == 0L || SystemClock.elapsedRealtime() < handsFreeReminderAt) return
        handsFreeReminderAt = 0L
        handsFreeReminderPending = true
        val capture = handsFreeCapture
        if (capture != null && !handsFreeRecording && ControlOwnership.snapshot.lease == null &&
            capture.pauseForAnnouncement()) announceHandsFreeReminder(capture)
    }

    private fun closeHandsFreeCapture(afterClose: () -> Unit) {
        val capture = handsFreeCapture
        if (capture == null) {
            afterClose()
        } else {
            if (capture.preferBluetoothWake) pocketBluetoothReady = false
            afterHandsFreeCaptureClosed = afterClose
            handler.removeCallbacks(handsFreeHandoffTimeout)
            handler.postDelayed(handsFreeHandoffTimeout, HANDS_FREE_HANDOFF_TIMEOUT_MS)
            capture.close()
        }
    }

    private fun finishHandsFreeSession(message: String?, cancelAcceptedPlayback: Boolean = false) {
        val startedAt = handsFreeStartedAt
        if (startedAt == 0L) return
        handsFreeEnableCue.clear()
        handsFreeStartedAt = 0L
        stopHandsFreeAvailability()
        handsFreeReminderAt = 0L
        handsFreeReminderPending = false
        handsFreeBatteryStopPending = false
        handler.removeCallbacks(handsFreeReminder)
        handler.removeCallbacks(handsFreeSafetyCheck)
        cancelHandsFreeExpiration()
        // An accepted recording-end command belongs to the recording, even when
        // app entry or the six-hour limit ends the idle listening session.
        val commandLease = handsFreeCommandLease
        val preserveRecordedCommand = !cancelAcceptedPlayback && !serviceDestroyed && commandLease != null &&
            recordedNotePlaybackLease == commandLease
        if (!preserveRecordedCommand) handsFreePlayback.cancel()
        if (recordingFlowRequestedAtElapsedMs == 0L) announcement.cancel()
        if (!preserveRecordedCommand) {
            if (recordedNotePlaybackLease != null) releaseRecordingWakeLock()
            handsFreeCommandLease = null
            recordedNotePlaybackLease = null
            if (commandLease != null) ControlOwnership.release(commandLease)
        }
        HandsFreeSession.finish(message, startedAt)
    }

    private fun endHandsFreeListening(
        message: String, lowBattery: Boolean = false, cancelAcceptedPlayback: Boolean = false,
        manualChime: Boolean = false
    ) {
        if (handsFreeStartedAt == 0L) return
        finishHandsFreeSession(message, cancelAcceptedPlayback)
        if (recordedNotePlaybackLease != null) {
            updateNotification("Recording ended · completing media command…")
            return
        }
        if (recordingLease != null || handsFreeRecording || recordingFlowRequestedAtElapsedMs != 0L) {
            updateNotification(
                when {
                    stopping -> "Saving voice note…"
                    recordingStarted -> VOICE_RECORDING_NOTIFICATION
                    else -> "Preparing microphone…"
                }
            )
            return
        }
        closeHandsFreeCapture {
            if (lowBattery && ControlOwnership.snapshot.lease == null) {
                announcement.playResource(R.raw.cue_hands_free_low_battery, ::stopIdleHandsFreeService)
            } else if (manualChime && !serviceDestroyed && !HandsFreeSession.state.value.isActive &&
                ControlOwnership.snapshot.lease == null && !RecordingController.isRecordingOrStarting &&
                !RecordingController.isFinishingRecording && !CallControlGateway.hasOngoingCall(this)) {
                handsFreeEndChimePlaying = true
                announcement.playResource(R.raw.cue_hands_free_disabled) {
                    handsFreeEndChimePlaying = false
                    stopIdleHandsFreeService()
                }
            } else {
                stopIdleHandsFreeService()
            }
        }
    }

    private fun cancelHandsFreeEndChime() {
        if (!handsFreeEndChimePlaying) return
        handsFreeEndChimePlaying = false
        announcement.cancel()
    }

    private fun stopIdleHandsFreeService() {
        if (handsFreeStartedAt != 0L || HandsFreeSession.state.value.isActive ||
            recordingFlowRequestedAtElapsedMs != 0L || RecordingController.isRecordingOrStarting ||
            recordedNotePlaybackLease != null) return
        handsFreeForeground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startRecordingFlow(lease: ControlLease, topic: Boolean, useVoiceControl: Boolean, assistantSessionId: String?) {
        if (!isCurrentRecording(lease) || recordingFlowRequestedAtElapsedMs != 0L || stopping) return
        cancelHandsFreeEndChime()
        bindRecordingCallbacks(lease)
        recordingExitRequest.bind(lease)
        topicOnly = topic
        voiceControlled = useVoiceControl && !topic
        recordingEndCommand = null
        recordingEndCommandCanControlMedia = false
        recordingEndCommandFromPocketBluetooth = false
        assistantVoiceSessionId = assistantSessionId?.takeIf { voiceControlled && it.isNotBlank() }
        recordingFlowRequestedAtElapsedMs = SystemClock.elapsedRealtime()
        acquireRecordingWakeLock()
        try {
            if (handsFreeForeground) {
                updateNotification("Preparing microphone…")
            } else {
                startForeground(NOTIFICATION_ID, buildNotification("Preparing microphone…"))
            }
        } catch (error: RuntimeException) {
            failRecordingStart("Recording could not start: ${error.javaClass.simpleName}")
            return
        }
        if (voiceControlled) {
            voiceStopDetector = runCatching { VoiceStopDetector(this,
                linkedMedia = !topicOnly && MediaControlGateway.currentVoiceNoteContext()?.isStandalone == false,
                phoneInput = if (!handsFreeRecording || handsFreePocketBluetoothRecording) null else ({
                    voiceRecorder?.routedDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
                }),
                logInputType = if (handsFreeRecording) ({ voiceRecorder?.routedDevice?.type }) else null,
                pocketBluetooth = handsFreePocketBluetoothRecording) }.getOrElse { error ->
                val message = "Offline voice stop could not start. Use Rider Record for a standard note."
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                failRecordingStart("$message ${error.javaClass.simpleName}")
                return
            }
        }
        playRecordingStartAnnouncement(lease)
    }

    /** Wake capture releases SCO on close. Give the same headset time to
     * reappear before announcing the start of a note, without blocking main. */
    private fun awaitPocketNoteInput(lease: ControlLease): Boolean {
        try {
            if (pocketNoteInput == null) {
                val address = checkNotNull(handsFreePocketBluetoothAddress) { "No selected Bluetooth headset." }
                pocketNoteInput = PocketBluetoothInput.request(getSystemService(AudioManager::class.java), address)
                communicationRouteRequested = true
                pocketNoteInputDeadline = SystemClock.elapsedRealtime() + 3_000L
            }
            if (pocketNoteInput?.input() != null) return true
            check(SystemClock.elapsedRealtime() < pocketNoteInputDeadline) { "Bluetooth note microphone timed out." }
            handler.postDelayed(announceHandsFreeRecordingStart, 50L)
        } catch (error: RuntimeException) {
            val message = error.message ?: "Bluetooth note microphone unavailable."
            HandsFreeSession.updateDiagnostics(message)
            failRecordingStart(message, expectedLease = lease)
        }
        return false
    }

    private fun playRecordingStartAnnouncement(lease: ControlLease) {
        if (!isCurrentRecording(lease) || stopping || !canStartHandsFreeNote() || !hasSpaceToStartRecording()) return
        if (handsFreePocketBluetoothRecording && !awaitPocketNoteInput(lease)) return
        val cue = when {
            topicOnly -> RecordingAnnouncement.Cue.TOPIC
            MediaControlGateway.currentVoiceNoteContext()?.isStandalone == false ->
                RecordingAnnouncement.Cue.MEDIA
            else -> RecordingAnnouncement.Cue.INDIVIDUAL
        }
        if (handsFreeRecording && cue == RecordingAnnouncement.Cue.MEDIA) {
            val speaker = speakerRecordingTarget
            if (speaker != null) {
                prepareSpeakerRecording(lease, speaker)
                return
            }
            if (!awaitRecordingMediaPause(announceHandsFreeRecordingStart)) return
            pauseRetryDeadlineElapsedMs = 0L
            announcement.play(cue, { playStartBeepAndSchedule(lease) }, { failIndividualAnnouncement(lease) })
            return
        }
        if (cue == RecordingAnnouncement.Cue.INDIVIDUAL) {
            announcement.play(cue, { playStartBeepAndSchedule(lease) }, { failIndividualAnnouncement(lease) })
        } else {
            announcement.play(cue, { playStartBeepAndSchedule(lease) })
        }
    }

    /** Keep one recorder alive across the spoken prompt and start beep. Its
     * priming frames never reach the WAV, command decoder or silence timer. */
    private fun prepareSpeakerRecording(lease: ControlLease, target: MediaControlGateway.VoicePlaybackTarget.Available) {
        if (speakerRecordingWatch != null || voiceRecorder != null) return
        if (PhoneBattery.rejectRecording(this)) {
            failRecordingStart(expectedLease = lease)
            return
        }
        updateNotification("Waiting for paused media and phone microphone…")
        try {
            startVoiceRecorder(createRecordingFile(), lease)
        } catch (error: Exception) {
            failRecordingStart("Recording failed at $recorderStage: ${error.javaClass.simpleName}",
                lowStorage = DeviceStorage.isFull(error), expectedLease = lease)
            return
        }
        val pause = SpeakerMediaPause(SystemClock.elapsedRealtime())
        speakerRecordingPause = pause
        val watch = object : Runnable {
            override fun run() {
                if (speakerRecordingWatch !== this || !isCurrentRecording(lease) || stopping) return
                val now = SystemClock.elapsedRealtime()
                val request = pause.mayRequestPause(now)
                val state = MediaControlGateway.checkSpeakerMedia(this@VoiceRecordingService,
                    lease, target, request, duringWake = false)
                pause.observed(state, now, request)
                if (recordingStarted) {
                    // A route change must never let this watch operate the headset.
                    if (state != SpeakerMediaState.ROUTE_CHANGED) handler.postDelayed(this, 250L)
                    return
                }
                val ready = speakerMicPrimed && voiceRecorder?.primedReady() == true
                when (pause.note(state, ready, now)) {
                    SpeakerMediaPause.Note.ANNOUNCE -> {
                        if (!canStartHandsFreeNote() || !hasSpaceToStartRecording()) return
                        ButtonEventStore.record(ButtonEvent.recordingResult(
                            "Speaker media paused · phone microphone verified before Media mode", true))
                        announcement.play(RecordingAnnouncement.Cue.MEDIA,
                            { pause.announcementFinished(SystemClock.elapsedRealtime()) },
                            { failIndividualAnnouncement(lease) })
                    }
                    SpeakerMediaPause.Note.BEEP -> playStartBeepAndSchedule(lease)
                    SpeakerMediaPause.Note.FAILED -> {
                        val reason = when {
                            state == SpeakerMediaState.ROUTE_CHANGED -> "Phone speaker route changed"
                            state != SpeakerMediaState.PAUSED -> "The original media item did not stay paused"
                            else -> "No live audio from the phone microphone"
                        }
                        failRecordingStart("Recording cancelled: $reason", expectedLease = lease)
                        return
                    }
                    SpeakerMediaPause.Note.WAIT -> Unit
                }
                if (speakerRecordingWatch === this && !stopping) handler.postDelayed(this, 80L)
            }
        }
        speakerRecordingWatch = watch
        watch.run()
    }

    private fun failIndividualAnnouncement(lease: ControlLease) {
        if (!isCurrentRecording(lease) || stopping) return
        val message = if (handsFreeRecording) "Start announcement couldn't play. Say your wake phrase, then Record again."
            else "Start announcement couldn't play. Tap Record again."
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        failRecordingStart(message, expectedLease = lease)
    }

    private fun beginRecording(lease: ControlLease) {
        if (!isCurrentRecording(lease) || stopping || !canStartHandsFreeNote()) return
        if (PhoneBattery.rejectRecording(this)) {
            failRecordingStart()
            return
        }
        if (!hasSpaceToStartRecording()) return
        if (speakerRecordingTarget == null && !topicOnly && !awaitRecordingMediaPause(beginAfterBeep)) return

        try {
            val speaker = speakerRecordingTarget
            if (speaker != null) {
                recorderStage = "confirm paused speaker and live phone microphone"
                if (MediaControlGateway.checkSpeakerMedia(this, lease, speaker, requestPause = true,
                        duringWake = false) != SpeakerMediaState.PAUSED) {
                    if (speakerRecordingPause?.repeatBeep(SystemClock.elapsedRealtime()) == true) {
                        updateNotification("Playback restarted · wait for the next recording beep")
                        return
                    }
                    error("Media resumed during the recording beep")
                }
                check(speakerMicPrimed && voiceRecorder?.beginSavingPrimed() == true) {
                    "The phone microphone stopped delivering audio"
                }
            } else {
                val file = createRecordingFile()
                if (voiceControlled) startVoiceRecorder(file, lease) else startMediaRecorder(file)
            }
            val microphoneStartedAt = SystemClock.elapsedRealtime()
            recordingStarted = true
            check(RecordingController.markMicrophoneStarted(lease)) { "Recording ownership expired" }
            scheduleHandsFreeRecordingLimit(lease, microphoneStartedAt)
            if (handsFreeRecording) handsFreeRecordingInactivity.onMicrophoneStarted(lease, microphoneStartedAt)
            if (topicOnly) {
                val startedAt = SystemClock.elapsedRealtime()
                RecordingController.topicRecordingStartedAtElapsedMs = startedAt
                sendBroadcast(
                    Intent(ACTION_TOPIC_RECORDING_STARTED)
                        .setPackage(packageName)
                        .putExtra(EXTRA_STARTED_AT_ELAPSED_MS, startedAt)
                )
            }
            updateNotification(
                if (voiceControlled) VOICE_RECORDING_NOTIFICATION
                else "Recording voice note…"
            )
            if (handsFreeRecording) HandsFreeSession.updateMessage("Recording · saves after 5 seconds without speech. Before six minutes, say Yes after the continuation beep to keep recording. To finish sooner, use your wake phrase then Stop, End, Pause, Play or Back.")
            ButtonEventStore.record(
                ButtonEvent.recordingResult(
                    "Recording started using $recordingInputLabel " +
                        "(${SystemClock.elapsedRealtime() - recordingFlowRequestedAtElapsedMs} ms from service start)",
                    true
                )
            )
            when {
                voiceControlled -> handler.postDelayed(voiceWarning, MAX_RECORDING_MS - WARNING_WINDOW_MS)
                !topicOnly && !handsFreeRecording -> scheduleRecordingDeadline()
            }
            handler.post(callSafetyCheck)
        } catch (error: Exception) {
            failRecordingStart(
                "Recording failed at $recorderStage: ${error.javaClass.simpleName}: ${error.message?.take(160)}",
                mediaResumeDelayMs = RESUME_DELAY_MS,
                lowStorage = DeviceStorage.isFull(error) || DeviceStorage.recordingMustStop(filesDir),
                expectedLease = lease
            )
        }
    }

    private fun createRecordingFile(): File {
        recorderStage = "create output file"
        val folder = File(filesDir, "voice_notes").apply { mkdirs() }
        val timestampPattern = if (voiceControlled) "yyyy-MM-dd_HH-mm-ss-SSS" else "yyyy-MM-dd_HH-mm-ss"
        val timestamp = SimpleDateFormat(timestampPattern, Locale.US).format(Date())
        val mediaContext = if (topicOnly) null else MediaControlGateway.currentVoiceNoteContext()
        val sourceName = if (mediaContext?.isStandalone == false) safeFilePart(mediaContext.appName ?: "Media")
            else "Standalone"
        val extension = if (voiceControlled) "wav" else "m4a"
        return File(folder, "RiderNote_${sourceName}_${timestamp}.$extension").also { outputFile = it }
    }

    private fun hasSpaceToStartRecording(): Boolean {
        if (PhoneStorageFeedback.hasRecordingSpace(this)) return true
        failRecordingStart(DeviceStorage.retry, lowStorage = true)
        return false
    }

    private fun canStartHandsFreeNote(): Boolean {
        if (!handsFreeRecording) return true
        if (CallControlGateway.hasOngoingCall(this)) {
            interruptHandsFreeForAudio("Hands-free listening stopped for a call. Start listening again manually when ready.", forCall = true)
            return false
        }
        if (handsFreeBatteryStopPending || HandsFreeSession.batteryTooLow(this)) {
            handsFreeBatteryStopPending = true
            failRecordingStart(HANDS_FREE_BATTERY_MESSAGE)
            return false
        }
        return true
    }

    private fun awaitRecordingMediaPause(retry: Runnable): Boolean {
        val lease = recordingLease?.takeIf(::isCurrentRecording) ?: return false
        if (MediaControlGateway.ensureVoiceNoteMediaPaused(this)) return true
        val now = SystemClock.elapsedRealtime()
        if (pauseRetryDeadlineElapsedMs == 0L) pauseRetryDeadlineElapsedMs = now + MEDIA_PAUSE_WAIT_MS
        val remaining = pauseRetryDeadlineElapsedMs - now
        if (remaining > 0) {
            updateNotification("Waiting for media to pause…")
            handler.postDelayed(retry, minOf(PAUSE_RETRY_MS, remaining))
        } else {
            val message = "Recording cancelled because the media app did not pause"
            if (handsFreeRecording) {
                HandsFreeSession.updateMessage(message)
                announcement.playResource(R.raw.cue_hands_free_record_unavailable) { failRecordingStart(message, expectedLease = lease) }
            } else {
                failRecordingStart(message)
            }
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun startMediaRecorder(file: File) {
        MediaRecorder().apply {
            recorder = this
            // Use the platform's speech-optimized microphone processing where available.
            recorderStage = "setAudioSource"
            setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            val bluetoothInput = prepareBluetoothInput()
            recorderStage = "setPreferredDevice"
            if (bluetoothInput != null) runCatching { setPreferredDevice(bluetoothInput) }
            recorderStage = "configure MediaRecorder output"
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioSamplingRate(44_100)
            setAudioEncodingBitRate(128_000)
            setOutputFile(file.absolutePath)
            recorderStage = "prepare"
            prepare()
            recorderStage = "start"
            start()
            recordingInputLabel = describeRecordingInput(routedDevice)
        }
    }

    private fun startVoiceRecorder(file: File, lease: ControlLease) {
        val primePhone = speakerRecordingTarget != null
        val preferredInput = if (primePhone) {
            getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.isSource && it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        } else prepareBluetoothInput()
        val detector = checkNotNull(voiceStopDetector)
        val linkedMedia = !topicOnly && MediaControlGateway.currentVoiceNoteContext()?.isStandalone == false
        val speechActivity = if (handsFreeRecording) runCatching { HandsFreeSpeechActivityDetector(this) }.getOrNull() else null
        recordingSpeechActivity = speechActivity
        val detectorFinished = AtomicBoolean(false)
        val stopRequested = AtomicBoolean(false)
        val localStatus = AtomicReference("Recording · local wake and end-command listener ready · threshold: ${detector.threshold}")
        val fallbackStatus = AtomicReference("Scrib fallback: idle")
        var lastDiagnosticsAt = 0L
        fun publishStopDiagnostics() {
            val details = localStatus.get() + "\n" + fallbackStatus.get()
            handler.post {
                if (isCurrentRecording(lease) && handsFreeRecording && voiceStopDetector === detector && recordingStarted &&
                    !stopping && !stopRequested.get()) {
                    HandsFreeSession.updateDiagnostics(details)
                }
            }
        }
        fun requestVoiceStop(source: String, words: String, command: VoiceCommand = VoiceCommand.Stop) {
            if (!isRecordingEndCommand(command)) return
            if (!stopRequested.compareAndSet(false, true)) return
            // Claim Exit before posting. A recording-limit callback already in
            // the main queue may save first, but must still end this session.
            if (command == VoiceCommand.ExitHandsFree) recordingExitRequest.request(lease)
            // Only the winner of the local/Scrib race completes the wake event.
            runCatching { detector.recordAcceptedStop(source, words, command) }
            handler.post {
                if (lease.owner == ControlOwner.HANDS_FREE && isCurrentRecording(lease) &&
                    voiceStopDetector === detector && recordingStarted && !stopping) {
                    if (handsFreeRecording) {
                        HandsFreeSession.recordVoiceStopSource(source)
                        HandsFreeSession.recordCommandWords(words, source)
                        HandsFreeSession.updateDiagnostics("Recording-end command recognized by $source · $words")
                    }
                    recordingEndCommand = command
                    recordingEndCommandFromPocketBluetooth = command == VoiceCommand.Play && isPocketBluetoothListening()
                    ButtonEventStore.record(ButtonEvent.recordingResult("Recording-end command recognized by $source · $words", true))
                    stopAndSave("voice command", expectedLease = lease)
                }
            }
        }
        val fallback = if (handsFreeRecording) RecordingStopFallback(
            this,
            onMatch = { command, words ->
                val resolved = recordingCommandForMediaContext(command, linkedMedia)
                if (resolved == VoiceCommand.RequestRewindDuration) {
                    if (!detector.queueRewindDuration(words)) {
                        fallbackStatus.set("Back amount question unavailable · say your full wake phrase plus Back 20 or Stop, or tap Stop and save.")
                        publishStopDiagnostics()
                    }
                } else requestVoiceStop("Scrib fallback", words, resolved)
            },
            onDiagnostic = { details ->
                fallbackStatus.set(details)
                publishStopDiagnostics()
            },
            primaryAvailable = { !detectorFinished.get() },
            commandWindowGeneration = { detector.bareCommandGeneration() },
            awaitingRewindDuration = { detector.awaitingRewindDuration },
            awaitingContinuation = { detector.awaitingContinuation },
            onContinuationReply = { reply, words, generation ->
                detector.queueContinuationReply(reply, words, generation)
            },
            onCommandMiss = detector::recordScribMiss,
            acceptsResult = { detectorFinished.get() || detector.acceptsFallbackResult() }
        ) else null
        handsFreeStopFallback = fallback
        if (fallback != null) HandsFreeSession.updateDiagnostics(localStatus.get() + "\n" + fallbackStatus.get())
        lateinit var pcmRecorder: VoicePcmRecorder
        val awaitingPocketPcm = AtomicBoolean(handsFreePocketBluetoothRecording)
        pcmRecorder = VoicePcmRecorder(
            file = file,
            preferredDevice = preferredInput,
            onPcm = { samples, count ->
                if (count > 0 && awaitingPocketPcm.compareAndSet(true, false)) handler.post {
                    if (isCurrentRecording(lease) && voiceRecorder === pcmRecorder && recordingStarted && !stopping) {
                        clearPocketBluetoothHandoff()
                        handsFreeAudioMonitor?.refresh()
                    }
                }
                if (!stopRequested.get() && !detectorFinished.get()) {
                    runCatching { detector.accept(samples, count) }
                        .onSuccess { event ->
                            when (event) {
                                is RecordingStopCommandGate.Event.Stop -> {
                                    if (detectorFinished.compareAndSet(false, true)) {
                                        requestVoiceStop(event.source, event.words, event.command)
                                    }
                                }
                                is RecordingStopCommandGate.Event.WakeDetected -> handler.post {
                                    if (isCurrentRecording(lease) && voiceStopDetector === detector &&
                                        recordingStarted && !stopping && !stopRequested.get() &&
                                        detector.generation == event.generation) {
                                        HandsFreeSession.recordWakePhrase(event.words)
                                        HandsFreeSession.updateMessage("Wake detected during recording · preparing acknowledgement")
                                        updateNotification("Recording · wake detected")
                                    }
                                }
                                is RecordingStopCommandGate.Event.CueRequested -> {
                                    fallback?.prepareForCue()
                                    handler.post {
                                        fun currentCue(): Boolean = isCurrentRecording(lease) &&
                                            voiceStopDetector === detector && recordingStarted && !stopping &&
                                            !stopRequested.get() && detector.isCurrentCue(event.generation)
                                        if (currentCue()) {
                                            HandsFreeSession.recordWakePhrase(event.words)
                                            HandsFreeSession.updateMessage("Wake detected during recording · playing acknowledgement")
                                            updateNotification("Recording · wake detected, playing acknowledgement")
                                            recordingWakeCue.play(event.generation, ::currentCue, onFailure = { details ->
                                                if (currentCue() && detector.rejectWakeCue(event.generation)) {
                                                    localStatus.set("Wake acknowledgement unavailable · no command window opened\n$details")
                                                    HandsFreeSession.updateMessage("Wake beep unavailable · recording continues; say your wake phrase again.")
                                                    updateNotification(VOICE_RECORDING_NOTIFICATION)
                                                    publishStopDiagnostics()
                                                }
                                            }) { tailMs, details ->
                                                if (currentCue() && detector.finishWakeCue(event.generation, tailMs)) {
                                                    localStatus.set("Recording · say Stop, End, Pause, Play or Back within 4 seconds\n$details")
                                                    HandsFreeSession.updateMessage("Recording · say Stop, End, Pause, Play or Back; no wake phrase needed.")
                                                    updateNotification("Recording · say Stop, Pause, Play or Back")
                                                    publishStopDiagnostics()
                                                }
                                            }
                                        }
                                    }
                                }
                                is RecordingStopCommandGate.Event.ContinuationRequested -> {
                                    fallback?.discardForTimeout()
                                    handler.post {
                                        fun currentQuestion(): Boolean = isCurrentRecording(lease) &&
                                            voiceStopDetector === detector && recordingStarted && !stopping &&
                                            !stopRequested.get() && detector.isCurrentContinuationCue(event.generation)
                                        if (currentQuestion()) {
                                            HandsFreeSession.updateMessage("Recording is about to end · say Yes after the beep to continue.")
                                            updateNotification("Recording · continuation question")
                                            recordingWakeCue.playContinuation(event.generation, retry = false, isCurrent = ::currentQuestion) { tailMs, details ->
                                                if (currentQuestion() && detector.finishContinuationCue(event.generation, tailMs)) {
                                                    localStatus.set("Say Yes to continue or No to finish · current six-minute deadline stays active\n$details")
                                                    HandsFreeSession.updateMessage("Say Yes to continue or No to finish · no wake phrase needed.")
                                                    updateNotification("Recording · listening for Yes or No")
                                                    publishStopDiagnostics()
                                                }
                                            }
                                        }
                                    }
                                }
                                is RecordingStopCommandGate.Event.ContinuationAnswered -> {
                                    // Accept a timely Yes on the PCM thread. Updating the
                                    // exact deadline here makes a queued old timer harmless.
                                    val previousDeadline = handsFreeRecordingLimit.activeDeadline
                                    val continuationOwner = ControlOwnership.snapshot
                                    val renewed = if (event.reply == RecordingContinuationReply.YES &&
                                        previousDeadline != null && previousDeadline.lease == lease &&
                                        previousDeadline.expiresAtElapsedMs == event.deadlineMs &&
                                        isCurrentRecording(lease) && voiceStopDetector === detector && recordingStarted && !stopping &&
                                        continuationOwner.lease == lease && continuationOwner.operation == ControlOperation.RECORDING &&
                                        continuationOwner.phase == ControlPhase.ACTIVE) {
                                        handsFreeRecordingLimit.continueAfterYes(previousDeadline, lease, event.acceptedAtMs)
                                    } else null
                                    fallback?.discardForTimeout()
                                    if (event.reply == RecordingContinuationReply.EXIT) {
                                        recordingExitRequest.request(lease)
                                    }
                                    if (event.reply == RecordingContinuationReply.NO ||
                                        event.reply == RecordingContinuationReply.EXIT) {
                                        stopRequested.set(true)
                                        detectorFinished.set(true)
                                    }
                                    handler.post {
                                        if (!isCurrentRecording(lease) || voiceStopDetector !== detector ||
                                            !recordingStarted || stopping) return@post
                                        HandsFreeSession.recordCommandWords(event.words, "Recording continuation")
                                        when (event.reply) {
                                            RecordingContinuationReply.YES -> if (renewed != null &&
                                                handsFreeRecordingLimit.activeDeadline === renewed &&
                                                detector.isCurrentContinuedCue(event.generation)) {
                                                armHandsFreeRecordingLimit(renewed)
                                                HandsFreeSession.updateMessage("Recording continues · another six-minute window started.")
                                                updateNotification("Recording continues")
                                                fun currentContinued(): Boolean = isCurrentRecording(lease) &&
                                                    voiceStopDetector === detector && recordingStarted && !stopping &&
                                                    !stopRequested.get() && detector.isCurrentContinuedCue(event.generation)
                                                recordingWakeCue.playContinued(event.generation, ::currentContinued) { tailMs, details ->
                                                    if (currentContinued() && detector.finishContinuedCue(event.generation, tailMs)) {
                                                        localStatus.set("Recording continues · waiting for your next wake phrase\n$details")
                                                        updateNotification(VOICE_RECORDING_NOTIFICATION)
                                                        publishStopDiagnostics()
                                                    }
                                                }
                                            }
                                            RecordingContinuationReply.NO -> stopAndSave(
                                                HANDS_FREE_RECORDING_DECLINED_REASON,
                                                deferMediaResume = recordingMediaResumeMustWaitForCall(), expectedLease = lease)
                                            RecordingContinuationReply.EXIT -> {
                                                recordingEndCommand = VoiceCommand.ExitHandsFree
                                                stopAndSave("voice command",
                                                    deferMediaResume = recordingMediaResumeMustWaitForCall(), expectedLease = lease)
                                            }
                                            RecordingContinuationReply.UNCLEAR -> {
                                                fun currentRetry(): Boolean = isCurrentRecording(lease) &&
                                                    voiceStopDetector === detector && recordingStarted && !stopping &&
                                                    !stopRequested.get() && detector.isCurrentContinuationCue(event.generation)
                                                if (currentRetry()) {
                                                    HandsFreeSession.updateMessage("Command not recognized · say Yes or No again after the beep.")
                                                    recordingWakeCue.playContinuation(event.generation, retry = true, isCurrent = ::currentRetry) { tailMs, details ->
                                                        if (currentRetry() && detector.finishContinuationCue(event.generation, tailMs)) {
                                                            localStatus.set("Continuation retry · original deadline retained\n$details")
                                                            HandsFreeSession.updateMessage("Say Yes or No again · no wake phrase needed.")
                                                            publishStopDiagnostics()
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                is RecordingStopCommandGate.Event.ContinuationTimedOut -> {
                                    fallback?.discardForTimeout()
                                    stopRequested.set(true)
                                    handler.post {
                                        if (isCurrentRecording(lease) && voiceStopDetector === detector && !stopping) {
                                            stopAtHandsFreeRecordingLimit()
                                        }
                                    }
                                }
                                is RecordingStopCommandGate.Event.RewindAmountRequested -> {
                                    // A duration question opens a new generation. Remove old
                                    // local/fallback audio before the prompt can reach the mic.
                                    fallback?.discardForTimeout()
                                    handler.post {
                                        fun currentAmountCue(): Boolean = isCurrentRecording(lease) &&
                                            voiceStopDetector === detector && recordingStarted && !stopping &&
                                            !stopRequested.get() && detector.isCurrentCue(event.generation)
                                        if (currentAmountCue()) {
                                            HandsFreeSession.recordCommandWords(event.words, "Back amount request")
                                            HandsFreeSession.updateMessage("Recording continues · how many seconds back?")
                                            updateNotification("Recording · Back amount requested")
                                            recordingWakeCue.playRewindAmount(event.generation, ::currentAmountCue) { tailMs, details ->
                                                if (currentAmountCue() && detector.finishWakeCue(event.generation, tailMs)) {
                                                    localStatus.set("Recording · say 10, 20, 30, 40, 50 or 60 within 15 seconds\n$details")
                                                    HandsFreeSession.updateMessage("Say 10, 20, 30, 40, 50 or 60 · recording continues until the amount is recognized.")
                                                    updateNotification("Recording · say the Back amount")
                                                    publishStopDiagnostics()
                                                }
                                            }
                                        }
                                    }
                                }
                                is RecordingStopCommandGate.Event.Expired -> {
                                    // Cancel decoding from the expired window on
                                    // the PCM thread before scheduling speech.
                                    if (event.announceSuspended) fallback?.discardForTimeout()
                                    handler.post {
                                        if (isCurrentRecording(lease) && voiceStopDetector === detector &&
                                            recordingStarted && !stopping && !stopRequested.get() &&
                                            detector.generation == event.generation) {
                                            recordingWakeCue.cancel()
                                            if (event.announceSuspended) {
                                                fun currentSuspension(): Boolean = isCurrentRecording(lease) &&
                                                    voiceStopDetector === detector && recordingStarted && !stopping &&
                                                    !stopRequested.get() && detector.isCurrentSuspensionCue(event.generation)
                                                if (currentSuspension()) {
                                                    HandsFreeSession.updateMessage("Wake-up suspended · recording continues.")
                                                    updateNotification("Recording · wake-up suspended")
                                                    recordingWakeCue.playSuspended(event.generation, ::currentSuspension) { tailMs, details ->
                                                        if (currentSuspension() && detector.finishSuspensionCue(event.generation, tailMs)) {
                                                            localStatus.set("Wake-up suspended · waiting for another wake phrase\n$details")
                                                            HandsFreeSession.updateMessage("Recording continues · say your wake phrase when ready to finish the note.")
                                                            updateNotification(VOICE_RECORDING_NOTIFICATION)
                                                            publishStopDiagnostics()
                                                        }
                                                    }
                                                }
                                            } else if (detector.awaitingContinuation) {
                                                HandsFreeSession.updateMessage("Say Yes to continue or No to finish · no wake phrase needed.")
                                                updateNotification("Recording · listening for Yes or No")
                                            } else {
                                                HandsFreeSession.updateMessage("Recording continues · say your wake phrase when ready to finish the note.")
                                                updateNotification(VOICE_RECORDING_NOTIFICATION)
                                            }
                                        }
                                    }
                                }
                                null -> Unit
                            }
                        }.onFailure { error ->
                            if (detectorFinished.compareAndSet(false, true)) {
                                localStatus.set("Local recording-command listener unavailable: ${error.javaClass.simpleName}")
                                runCatching { detector.close() }
                                handler.post {
                                    if (isCurrentRecording(lease) && voiceStopDetector === detector &&
                                        recordingStarted && !stopping && !stopRequested.get()) {
                                        recordingWakeCue.cancel()
                                        if (fallback != null) {
                                            fallbackStatus.set("Scrib fallback: active because the local listener is unavailable")
                                            publishStopDiagnostics()
                                            updateNotification("Recording · say your wake phrase + Stop, Pause, Play or Back, or tap Stop and save")
                                        } else {
                                            reportVoiceStopUnavailable()
                                            updateNotification("Recording voice note · tap Stop and save")
                                        }
                                    }
                                }
                            }
                        }
                }
                if (!stopRequested.get()) {
                    // Neither the primary nor Scrib receives the app's own
                    // acknowledgement. The recording file keeps its normal PCM.
                    if (detectorFinished.get() || !detector.suppressesCueAudio()) fallback?.accept(samples, count)
                    val now = SystemClock.elapsedRealtime()
                    // Skip our own warning beep without granting five new seconds.
                    // A wake or continuation question still protects its full interaction.
                    if (handsFreeRecording && voiceWarningTone == null) {
                        val eligible = recordingStarted && !stopping && !detector.isHandlingCommand()
                        val activity = speechActivity?.accept(samples, count, eligible)
                            ?: RecordingSpeechActivity.UNAVAILABLE
                        if (handsFreeRecordingInactivity.accept(lease, now, activity, eligible)) {
                            handler.post {
                                if (!isCurrentRecording(lease) || voiceStopDetector !== detector || !recordingStarted ||
                                    stopping || stopRequested.get()) return@post
                                // A wake or continuation question may have arrived after
                                // PCM judged the interval quiet. Admit this final stop
                                // atomically against those newer interactions.
                                if (!detector.claimInactivityStop()) {
                                    if (detector.phase != RecordingStopCommandGate.Phase.STOPPED &&
                                        detector.phase != RecordingStopCommandGate.Phase.CLOSED && !stopRequested.get()) {
                                        handsFreeRecordingInactivity.withdrawPendingStop(lease)
                                    }
                                    return@post
                                }
                                if (stopRequested.compareAndSet(false, true)) {
                                    stopAndSave(HANDS_FREE_RECORDING_SILENCE_REASON,
                                        deferMediaResume = recordingMediaResumeMustWaitForCall(), expectedLease = lease)
                                }
                            }
                        }
                    }
                    if (handsFreeRecording && now - lastDiagnosticsAt >= 500L) {
                        lastDiagnosticsAt = now
                        if (!detectorFinished.get()) {
                            val rms = kotlin.math.sqrt((0 until count).sumOf {
                                val sample = samples[it] / 32768.0
                                sample * sample
                            } / count.coerceAtLeast(1))
                            val listening = when (detector.phase) {
                                RecordingStopCommandGate.Phase.WAITING_WAKE -> "waiting for wake or addressed Stop/End"
                                RecordingStopCommandGate.Phase.WAITING_CUE -> "wake detected · finishing phrase"
                                RecordingStopCommandGate.Phase.CUE_PLAYING -> "playing wake acknowledgement"
                                RecordingStopCommandGate.Phase.SUSPENSION_CUE -> "playing descending timeout tone"
                                RecordingStopCommandGate.Phase.CONTINUATION_CUE -> "playing continuation question and beep"
                                RecordingStopCommandGate.Phase.CONTINUATION_WINDOW -> "listening for Yes or No before the recording deadline"
                                RecordingStopCommandGate.Phase.CONTINUED_CUE -> "playing recording-continues acknowledgement"
                                RecordingStopCommandGate.Phase.COMMAND_WINDOW -> if (detector.awaitingRewindDuration)
                                    "listening for Back amount: 10, 20, 30, 40, 50 or 60"
                                    else "listening for Stop, End, Pause, Play or Back"
                                else -> "stopping"
                            }
                            localStatus.set("Recording · $listening\n" +
                                "Frames: ${detector.decodedFrames} · threshold: ${detector.threshold} · mic RMS: " +
                                String.format(Locale.ROOT, "%.3f", rms) + "\n" + detector.commandDiagnostics +
                                "\nSpeech activity: " + (speechActivity?.diagnostic ?: "Unavailable · silence auto-stop disabled"))
                        }
                        publishStopDiagnostics()
                    }
                }
            },
            onFailure = { message ->
                handler.post {
                    if (isCurrentRecording(lease) && voiceRecorder === pcmRecorder && !stopping) {
                        if (recordingStarted) {
                            ButtonEventStore.record(ButtonEvent.recordingResult(message, false))
                            stopAndSave(if (message == "low device storage") message else "voice capture error", expectedLease = lease)
                        } else if (primePhone) {
                            failRecordingStart("Phone microphone check failed: $message",
                                lowStorage = message == "low device storage", expectedLease = lease)
                        }
                    }
                }
            },
            requireBuiltInMic = primePhone,
            requirePreferredDevice = handsFreePocketBluetoothRecording,
            onPrimed = if (!primePhone) null else ({
                handler.post {
                    if (isCurrentRecording(lease) && voiceRecorder === pcmRecorder && !stopping && !recordingStarted) {
                        speakerMicPrimed = true
                        recordingInputLabel = describeRecordingInput(pcmRecorder.routedDevice)
                    }
                }
                Unit
            })
        )
        voiceRecorder = pcmRecorder
        recorderStage = "start voice PCM capture"
        pcmRecorder.start()
        recordingInputLabel = describeRecordingInput(pcmRecorder.routedDevice)
    }

    private fun reportVoiceStopUnavailable() {
        val message = "Offline voice stop unavailable. Use Stop and save."
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        ButtonEventStore.record(ButtonEvent.recordingResult(message, false))
    }

    private fun prepareBluetoothInput(): AudioDeviceInfo? {
        if (handsFreePocketBluetoothRecording) {
            recorderStage = "confirm pocket Bluetooth recording route"
            return checkNotNull(pocketNoteInput?.input()) { "The selected Bluetooth microphone is unavailable." }
        }
        val input = findBluetoothMicrophone()
        recorderStage = "setCommunicationDevice"
        if (input == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val manager = getSystemService(AudioManager::class.java)
        // A communication output establishes the route. A preferred input alone does not.
        val output = manager.availableCommunicationDevices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        } ?: return null
        communicationRouteRequested = runCatching { manager.setCommunicationDevice(output) }.getOrDefault(false)
        return input.takeIf { communicationRouteRequested }
    }

    private fun describeRecordingInput(routed: AudioDeviceInfo?): String = when {
        routed == null -> "Microphone route unknown (Bluetooth not confirmed)"
        routed.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && routed.type == AudioDeviceInfo.TYPE_BLE_HEADSET) ->
            "Bluetooth routed (audio not yet validated): ${routed.productName}"
        else -> "Non-Bluetooth microphone: ${routed.productName}"
    }

    private fun releaseCapture() {
        speakerRecordingWatch?.let(handler::removeCallbacks)
        speakerRecordingWatch = null
        speakerRecordingPause = null
        speakerMicPrimed = false
        recordingWakeCue.cancel()
        handsFreeStopFallback?.close()
        handsFreeStopFallback = null
        runCatching { voiceRecorder?.release() }
        voiceRecorder = null
        runCatching { recordingSpeechActivity?.close() }
        recordingSpeechActivity = null
        handsFreeRecordingInactivity.cancel()
        runCatching { voiceStopDetector?.close() }
        voiceStopDetector = null
        runCatching { recorder?.release() }
        recorder = null
    }

    private fun failRecordingStart(
        message: String? = null,
        mediaResumeDelayMs: Long = 0L,
        lowStorage: Boolean = false,
        expectedLease: ControlLease? = recordingLease,
        deferMediaResume: Boolean = false
    ) {
        val lease = expectedLease?.takeIf(::isCurrentRecording) ?: return
        if (stopping) return
        stopping = true
        deferResumeUntilCallEnds = deferMediaResume
        val failedSpeaker = speakerRecordingTarget != null
        if (failedSpeaker) announcement.cancel()
        handler.removeCallbacks(beginAfterBeep)
        handler.removeCallbacks(announceHandsFreeRecordingStart)
        handler.removeCallbacks(callSafetyCheck)
        cancelRecordingDeadline()
        releaseStartTone()
        RecordingController.markFinishing(this, lease)
        releaseCapture()
        outputFile?.delete()
        outputFile = null
        recordingStarted = false
        if (topicOnly) {
            TopicLibraryRepository.clearPendingRecordingGroup(this)
            RecordingController.topicRecordingStartedAtElapsedMs = null
            sendBroadcast(Intent(ACTION_TOPIC_RECORDING_FINISHED).setPackage(packageName))
        } else if (!lowStorage) {
            MediaControlGateway.finishVoiceNote(this, delayMs = mediaResumeDelayMs, deferForCall = deferMediaResume)
        }
        message?.let { ButtonEventStore.record(ButtonEvent.recordingResult(it, false)) }
        releaseBluetoothRoute()
        if (lowStorage) {
            val status = "Recording did not start because phone storage is low. Free up space and try again."
            playStorageWarning(status, RecordingAnnouncement.Cue.STORAGE_FULL) {
                if (!isCurrentRecording(lease)) return@playStorageWarning
                if (!topicOnly) MediaControlGateway.finishVoiceNote(this, delayMs = mediaResumeDelayMs,
                    deferForCall = deferMediaResume)
                completeStop(lease)
            }
        } else if (failedSpeaker && !deferMediaResume && !handsFreeBatteryStopPending &&
            !CallControlGateway.hasOngoingCall(this) && recordingCueRoute.selectedSpeaker(requirePlayback = false)) {
            HandsFreeSession.updateMessage(message ?: "Recording unavailable.")
            announcement.playResource(R.raw.cue_hands_free_record_unavailable) {
                if (isCurrentRecording(lease)) completeStop(lease)
            }
        } else {
            completeStop(lease)
        }
    }

    private fun playStorageWarning(message: String, cue: RecordingAnnouncement.Cue, onFinished: () -> Unit) {
        DeviceStorageAlerts.show(message)
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        if (handsFreeRecording) HandsFreeSession.updateMessage(message)
        if (!topicOnly) updateNotification(message)
        announcement.play(cue, onFinished)
    }

    private fun stopAndSave(reason: String, deferMediaResume: Boolean = false, expectedLease: ControlLease? = recordingLease) {
        val lease = expectedLease?.takeIf(::isCurrentRecording) ?: return
        if (stopping) return
        stopping = true
        if (reason != "voice command") {
            recordingEndCommand = null
            recordingEndCommandFromPocketBluetooth = false
        }
        recordingEndCommandCanControlMedia = false
        RecordingController.markFinishing(this, lease)
        if (afterHandsFreeCaptureClosed != null) afterHandsFreeCaptureClosed = { resumeHandsFreeCommands() }
        handler.removeCallbacks(beginAfterBeep)
        handler.removeCallbacks(announceHandsFreeRecordingStart)
        releaseStartTone()
        handler.removeCallbacks(callSafetyCheck)
        cancelRecordingDeadline()
        announcement.cancel()
        recordingWakeCue.cancel()

        val file = outputFile
        var saved = false
        var size = 0L
        var storageStopped = reason == "low device storage"

        if (recordingStarted) {
            try {
                if (voiceControlled) voiceRecorder?.stop() else recorder?.stop()
                saved = file?.exists() == true && file.length() > (if (voiceControlled) WAV_HEADER_BYTES else 0L)
                size = file?.length() ?: 0L
            } catch (error: Exception) {
                storageStopped = storageStopped || DeviceStorage.isFull(error)
                file?.delete()
            }
        }

        releaseCapture()
        if (voiceControlled && !saved) file?.delete()
        recordingStarted = false
        outputFile = null
        storageStopped = storageStopped || DeviceStorage.recordingMustStop(filesDir)
        val mediaContext = if (topicOnly) null else MediaControlGateway.currentVoiceNoteContext()
        var metadataSaved = false
        var detailsBlockedByStorage = false
        if (saved && file != null) {
            try {
                val metadata = saveMetadata(file, mediaContext)
                metadataSaved = metadata == MetadataSave.SAVED
                detailsBlockedByStorage = metadata == MetadataSave.STORAGE_FULL
                TopicLibraryRepository.attachPendingRecording(
                    this,
                    file.name,
                    mediaContext?.title ?: if (topicOnly) {
                        "Topic recording · " + SimpleDateFormat(
                            "dd MMM yyyy, h:mm a",
                            Locale.getDefault()
                        ).format(Date())
                    } else file.nameWithoutExtension
                )
                if (!topicOnly) ScribTranscriber.enqueue(this, file)
            } catch (error: java.io.IOException) {
                val storageError = DeviceStorage.isFull(error)
                if (!storageStopped && !storageError) throw error
                metadataSaved = false
                detailsBlockedByStorage = detailsBlockedByStorage || storageError
                TopicLibraryRepository.clearPendingRecordingGroup(this)
            }
        } else {
            TopicLibraryRepository.clearPendingRecordingGroup(this)
        }
        if (topicOnly) {
            RecordingController.topicRecordingStartedAtElapsedMs = null
            sendBroadcast(Intent(ACTION_TOPIC_RECORDING_FINISHED).setPackage(packageName))
        }

        val source = if (mediaContext?.isStandalone == false) {
            " linked to ${mediaContext.appName}"
        } else {
            " as standalone thought"
        }
        val message = if (saved) {
            "Saved ${file?.name} (${size / 1024} KB)$source; stopped by $reason"
        } else {
            "Recording stopped before audio was saved"
        }
        ButtonEventStore.record(ButtonEvent.recordingResult(message, saved))

        deferResumeUntilCallEnds = deferMediaResume
        recordingEndCommandCanControlMedia = saved && metadataSaved &&
            !storageStopped && !detailsBlockedByStorage && !deferMediaResume
        // Release the microphone route first, but resume media only after the
        // spoken completion announcement.
        releaseBluetoothRoute()
        if (deferMediaResume) {
            // Calls have priority over completion beeps/speech. The note has
            // already been finalized; finish ownership without taking call audio.
            if (detailsBlockedByStorage) DeviceStorageAlerts.show(RecordingFeedback.audioSavedStorageWarning)
            finishRecordedNote(lease)
        } else if (detailsBlockedByStorage) {
            playStorageWarning(
                RecordingFeedback.audioSavedStorageWarning,
                RecordingAnnouncement.Cue.METADATA_STORAGE,
                { finishStopAfterAnnouncement(lease) }
            )
        } else if (storageStopped) {
            val status = if (saved) "${DeviceStorage.recordingStopped} The audio recorded so far was saved."
                else "Recording stopped because phone storage is low. No audio could be saved."
            val cue = if (saved) RecordingAnnouncement.Cue.STORAGE_STOPPED else RecordingAnnouncement.Cue.STORAGE_FULL
            playStorageWarning(status, cue) { finishStopAfterAnnouncement(lease) }
        } else if (handsFreeRecording && !saved && reason == "voice capture error") {
            announcement.playResource(R.raw.cue_hands_free_record_unavailable) { finishStopAfterAnnouncement(lease) }
        } else if (handsFreeRecording && reason == HANDS_FREE_RECORDING_LIMIT_REASON) {
            // Capture and metadata handling have already finished. Do not spend
            // extra recording time speaking the automatic-stop reason.
            stopHandler.postDelayed({
                if (!isCurrentRecording(lease)) return@postDelayed
                HandsFreeSession.updateMessage("Six-minute recording limit reached. Recording ended.")
                updateNotification(if (saved) "Six-minute limit reached · recording saved" else "Six-minute limit reached · recording ended")
                announcement.playResource(R.raw.cue_hands_free_recording_limit) {
                    if (isCurrentRecording(lease)) announceRecordEndedAndComplete(null, lease)
                }
            }, ROUTE_SETTLE_MS)
        } else if (handsFreeRecording && reason == HANDS_FREE_RECORDING_SILENCE_REASON) {
            stopHandler.postDelayed({
                if (!isCurrentRecording(lease)) return@postDelayed
                HandsFreeSession.updateMessage("No speech detected. Recording ended.")
                updateNotification(if (saved) "No speech for 5 seconds · recording saved" else "No speech detected · recording ended")
                announceRecordEndedAndComplete(null, lease)
            }, ROUTE_SETTLE_MS)
        } else if (handsFreeRecording && reason == HANDS_FREE_RECORDING_DECLINED_REASON) {
            stopHandler.postDelayed({
                if (isCurrentRecording(lease)) announceRecordEndedAndComplete(null, lease)
            }, ROUTE_SETTLE_MS)
        } else if (handsFreeRecording && reason == "voice command") {
            stopHandler.postDelayed({
                if (isCurrentRecording(lease)) {
                    announcement.playResource(R.raw.cue_hands_free_stop_beep) { announceRecordEndedAndComplete(null, lease) }
                }
            }, ROUTE_SETTLE_MS)
        } else {
            val assistantSessionToClose = assistantVoiceSessionId?.takeIf {
                metadataSaved && !deferMediaResume && (reason == "voice command" || reason == "remote press")
            }
            playStopConfirmation(
                autoStopped = reason == "40-second auto-stop",
                assistantSessionToClose = assistantSessionToClose,
                lease = lease
            )
        }
    }

    private fun playStartBeepAndSchedule(lease: ControlLease) {
        if (!isCurrentRecording(lease) || stopping || recorder != null || recordingStarted) return
        if (voiceRecorder != null && (speakerRecordingTarget == null || !speakerMicPrimed)) return
        val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 100) }.getOrNull()
        if (tone != null) handsFreeAudioMonitor?.beginMusicTone(START_BEEP_MS + START_BEEP_TAIL_MS)
        if (!isCurrentRecording(lease) || stopping) {
            tone?.release()
            return
        }
        val started = tone != null && runCatching {
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, START_BEEP_MS)
        }.getOrDefault(false)
        if (started) startTone = tone else tone?.release()
        // Keep the cue out of the microphone even when playback uses a headset.
        handler.postDelayed(beginAfterBeep, if (started) START_BEEP_MS + START_BEEP_TAIL_MS else 0L)
    }

    private fun releaseStartTone() {
        startTone?.release()
        startTone = null
    }

    private fun scheduleRecordingDeadline() {
        cancelRecordingDeadline()
        autoStopAtElapsedMs = SystemClock.elapsedRealtime() + MAX_RECORDING_MS
        ButtonEventStore.record(
            ButtonEvent.recordingResult(
                "RECORDING_TIMER_SCHEDULED: warning in 36 seconds, stop in 40 seconds",
                true
            )
        )
        handler.post(deadlineWatchdog)
        refreshRecordingWakeLock()
    }

    private fun scheduleHandsFreeRecordingLimit(lease: ControlLease, microphoneStartedAt: Long) {
        val deadline = handsFreeRecordingLimit.onMicrophoneStarted(lease, handsFreeRecording, microphoneStartedAt) ?: return
        armHandsFreeRecordingLimit(deadline)
    }

    private fun armHandsFreeRecordingLimit(deadline: HandsFreeRecordingLimit.Deadline) {
        handsFreeRecordingAutoStop?.let(handler::removeCallbacks)
        handsFreeRecordingWarning?.let(handler::removeCallbacks)
        val callback = object : Runnable {
            override fun run() {
                if (!isCurrentRecording(deadline.lease)) return
                val remaining = handsFreeRecordingLimit.remaining(
                    deadline, recordingLease, recordingStarted, stopping, SystemClock.elapsedRealtime()
                ) ?: return
                if (remaining == 0L) stopAtHandsFreeRecordingLimit(deadline)
                else handler.postDelayed(this, remaining)
            }
        }
        handsFreeRecordingAutoStop = callback
        handler.postDelayed(callback, (deadline.expiresAtElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        val warning = object : Runnable {
            override fun run() {
                if (!isCurrentRecording(deadline.lease)) return
                val now = SystemClock.elapsedRealtime()
                val remaining = handsFreeRecordingLimit.remaining(deadline, recordingLease, recordingStarted, stopping, now) ?: return
                if (remaining > HandsFreeRecordingLimit.WARNING_LEAD_MS) {
                    handler.postDelayed(this, remaining - HandsFreeRecordingLimit.WARNING_LEAD_MS)
                    return
                }
                if (!handsFreeRecordingLimit.claimWarning(deadline, now)) return
                if (voiceStopDetector?.queueContinuation(deadline.expiresAtElapsedMs) != true) {
                    HandsFreeSession.updateDiagnostics("Continuation question unavailable · recording will save at the six-minute deadline.")
                }
            }
        }
        handsFreeRecordingWarning = warning
        handler.postDelayed(warning, (deadline.expiresAtElapsedMs - HandsFreeRecordingLimit.WARNING_LEAD_MS -
            SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        ButtonEventStore.record(ButtonEvent.recordingResult(
            "HANDS_FREE_RECORDING_LIMIT_SCHEDULED: warning 30 seconds before six-minute deadline; explicit Yes renews", true
        ))
    }

    private fun stopAtHandsFreeRecordingLimit(
        deadline: HandsFreeRecordingLimit.Deadline? = handsFreeRecordingLimit.activeDeadline
    ): Boolean {
        if (deadline == null || !isCurrentRecording(deadline.lease) ||
            !handsFreeRecordingLimit.claimExpired(
                deadline, recordingLease, recordingStarted, stopping, SystemClock.elapsedRealtime()
            )) return false
        stopAndSave(
            HANDS_FREE_RECORDING_LIMIT_REASON,
            deferMediaResume = recordingMediaResumeMustWaitForCall(),
            expectedLease = deadline.lease
        )
        return true
    }

    private fun recordingMediaResumeMustWaitForCall(): Boolean {
        val audioMode = getSystemService(AudioManager::class.java).mode
        return audioMode == AudioManager.MODE_IN_CALL || audioMode == AudioManager.MODE_RINGTONE ||
            CallControlGateway.hasOngoingCall(this)
    }

    private fun openExtensionWindow() {
        if (RecordingController.isExtensionWindowOpen || !recordingStarted || stopping) return
        RecordingController.isExtensionWindowOpen = true
        warningBeepCount = 0
        updateNotification("Recording ends in 4 seconds — double press to extend")
        ButtonEventStore.record(
            ButtonEvent.recordingResult(
                "RECORDING_EXTENSION_WINDOW_OPEN: double press to add 40 seconds",
                true
            )
        )
        playNextWarningBeep()
    }

    private fun playVoiceRecordingWarning() {
        if (!voiceControlled || !recordingStarted || stopping) return
        val tone = runCatching { ToneGenerator(recordingCueRoute.stream(), 100) }.getOrNull()
        if (tone != null) {
            voiceWarningTone = tone
            if (recordingCueRoute.stream() == AudioManager.STREAM_MUSIC) {
                handsFreeAudioMonitor?.beginMusicTone(WARNING_BEEP_MS + 50L)
            } else handsFreeAudioMonitor?.beginInternalAudio(WARNING_BEEP_MS + 50L)
            if (!recordingStarted || stopping) {
                releaseVoiceWarningTone()
                return
            }
            runCatching { tone.startTone(ToneGenerator.TONE_PROP_BEEP, WARNING_BEEP_MS) }
            handler.postDelayed(releaseVoiceWarning, WARNING_BEEP_MS + 50L)
        }
        ButtonEventStore.record(ButtonEvent.recordingResult(
            if (handsFreeRecording) "Voice note continues · a spoken Yes can renew the six-minute recording window" else "Voice note continues until stopped", true
        ))
    }

    private fun releaseVoiceWarningTone() {
        voiceWarningTone?.release()
        voiceWarningTone = null
    }

    private fun cancelRecordingDeadline(updateController: Boolean = true) {
        handsFreeRecordingAutoStop?.let(handler::removeCallbacks)
        handsFreeRecordingAutoStop = null
        handsFreeRecordingWarning?.let(handler::removeCallbacks)
        handsFreeRecordingWarning = null
        handsFreeRecordingLimit.cancel()
        handsFreeRecordingInactivity.cancel()
        handler.removeCallbacks(deadlineWatchdog)
        handler.removeCallbacks(warningBeep)
        handler.removeCallbacks(voiceWarning)
        handler.removeCallbacks(releaseVoiceWarning)
        releaseVoiceWarningTone()
        warningBeepCount = 0
        autoStopAtElapsedMs = 0L
        if (updateController) RecordingController.isExtensionWindowOpen = false
    }

    private fun playNextWarningBeep() {
        val lease = recordingLease?.takeIf(::isCurrentRecording) ?: return
        if (!RecordingController.isExtensionWindowOpen ||
            !recordingStarted ||
            stopping ||
            warningBeepCount >= WARNING_BEEP_COUNT
        ) return

        warningBeepCount += 1
        ToneGenerator(recordingCueRoute.stream(), 100).apply {
            if (recordingCueRoute.stream() == AudioManager.STREAM_MUSIC) {
                handsFreeAudioMonitor?.beginMusicTone(WARNING_BEEP_MS + 50L)
            } else handsFreeAudioMonitor?.beginInternalAudio(WARNING_BEEP_MS + 50L)
            if (!isCurrentRecording(lease) || !recordingStarted || stopping) {
                release()
                return
            }
            startTone(ToneGenerator.TONE_PROP_BEEP, WARNING_BEEP_MS)
            handler.postDelayed({ release() }, WARNING_BEEP_MS + 50L)
        }
        ButtonEventStore.record(
            ButtonEvent.recordingResult(
                "RECORDING_END_WARNING: $warningBeepCount/$WARNING_BEEP_COUNT",
                true
            )
        )
        if (warningBeepCount < WARNING_BEEP_COUNT) {
            handler.postDelayed(warningBeep, WARNING_BEEP_STEP_MS)
        }
    }

    private fun extendRecording() {
        if (voiceControlled || !recordingStarted || stopping) {
            ButtonEventStore.record(
                ButtonEvent.recordingResult("Recording extension ignored outside warning window", false)
            )
            return
        }
        scheduleRecordingDeadline()
        updateNotification("Recording extended by 40 seconds")
        ButtonEventStore.record(
            ButtonEvent.recordingResult("Recording extended by another 40 seconds", true)
        )
    }

    private fun holdAutoStopForGesture() {
        if (!recordingStarted || stopping || !RecordingController.isExtensionWindowOpen) return
        val now = SystemClock.elapsedRealtime()
        val remaining = (autoStopAtElapsedMs - now).coerceAtLeast(0L)
        val delay = maxOf(remaining, GESTURE_RESOLUTION_GRACE_MS)
        autoStopAtElapsedMs = now + delay
        handler.removeCallbacks(deadlineWatchdog)
        handler.post(deadlineWatchdog)
    }

    private fun playStopConfirmation(autoStopped: Boolean, assistantSessionToClose: String?, lease: ControlLease) {
        val count = if (autoStopped) 6 else 1
        // Keep the foreground service and wake lock alive until every beep
        // finishes, including when the screen is off.
        stopHandler.postDelayed({
            if (!isCurrentRecording(lease)) return@postDelayed
            val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 100) }
                .getOrNull()
            if (tone == null) {
                ButtonEventStore.record(ButtonEvent.recordingResult("RECORDING_END_BEEP: tone unavailable", false))
                announceRecordEndedAndComplete(assistantSessionToClose, lease)
                return@postDelayed
            }
            stopTone = tone
            repeat(count) { index ->
                stopHandler.postDelayed(beep@{
                    if (!isCurrentRecording(lease)) return@beep
                    handsFreeAudioMonitor?.beginMusicTone(END_BEEP_MS + 100L)
                    if (!isCurrentRecording(lease) || deferResumeUntilCallEnds) return@beep
                    val started = runCatching {
                        tone.startTone(ToneGenerator.TONE_PROP_BEEP, END_BEEP_MS)
                    }.getOrDefault(false)
                    ButtonEventStore.record(
                        ButtonEvent.recordingResult(
                            "RECORDING_END_BEEP: ${index + 1}/$count, autoStop=$autoStopped, started=$started",
                            started
                        )
                    )
                }, index * END_BEEP_STEP_MS)
            }
            stopHandler.postDelayed(finished@{
                if (!isCurrentRecording(lease)) return@finished
                releaseStopTone()
                announceRecordEndedAndComplete(assistantSessionToClose, lease)
            }, (count - 1) * END_BEEP_STEP_MS + END_BEEP_MS + 100L)
        }, ROUTE_SETTLE_MS)
    }

    private fun releaseStopTone() {
        stopTone?.release()
        stopTone = null
    }

    private fun announceRecordEndedAndComplete(assistantSessionToClose: String?, lease: ControlLease) {
        if (!isCurrentRecording(lease) || stopCompletionStarted) return
        stopCompletionStarted = true
        announcement.play(RecordingAnnouncement.Cue.ENDED) {
            if (!isCurrentRecording(lease)) return@play
            if (assistantSessionToClose == null ||
                recordingExitRequest.commandFor(lease, recordingEndCommand) == VoiceCommand.ExitHandsFree) {
                // Exit owns the one closing cue after the saved-note announcement.
                if (assistantSessionToClose != null) completedAssistantVoiceSessionId = assistantSessionToClose
                finishStopAfterAnnouncement(lease)
            } else {
                announcement.playResource(R.raw.cue_voice_session_close) {
                    if (!isCurrentRecording(lease)) return@playResource
                    completedAssistantVoiceSessionId = assistantSessionToClose
                    finishStopAfterAnnouncement(lease)
                }
            }
        }
    }

    private fun finishStopAfterAnnouncement(lease: ControlLease) {
        if (!isCurrentRecording(lease)) return
        if (recordingExitRequest.commandFor(lease, recordingEndCommand) == VoiceCommand.ExitHandsFree) {
            // The normal save/error path has completed before reaching here.
            // Disable wake resumption while retaining recording ownership through
            // the closing cue and normal media restoration/cleanup.
            finishHandsFreeSession(HANDS_FREE_EXIT_MESSAGE)
            announcement.playResource(R.raw.cue_voice_session_close) {
                if (isCurrentRecording(lease)) finishRecordedNote(lease)
            }
            return
        }
        if (handsFreeRecording && handsFreeStartedAt != 0L &&
            (handsFreeBatteryStopPending || HandsFreeSession.batteryTooLow(this))
        ) {
            finishHandsFreeSession(HANDS_FREE_BATTERY_MESSAGE)
            announcement.playResource(R.raw.cue_hands_free_low_battery) { finishRecordedNote(lease) }
        } else {
            finishRecordedNote(lease)
        }
    }

    private fun finishRecordedNote(lease: ControlLease) {
        if (!isCurrentRecording(lease)) return
        val command = recordingExitRequest.commandFor(lease, recordingEndCommand)
        if (!topicOnly && command != null && command != VoiceCommand.Stop && command != VoiceCommand.ExitHandsFree) {
            // Explicit media choices replace the recording's delayed automatic
            // resume. Consume that context even for standalone notes or a failed
            // save, so Pause can never be undone by an older resume callback.
            val playFromPocket = command == VoiceCommand.Play && recordingEndCommandFromPocketBluetooth
            val resumeStandaloneMedia = command == VoiceCommand.Play && handsFreePocketBluetoothRecording
            val target = MediaControlGateway.finishVoiceNoteForCommand(lease) ?:
                if (playFromPocket || resumeStandaloneMedia) MediaControlGateway.voicePlaybackTarget(this, requireIdentifiedPaused = true) else null
            val mayControlMedia = recordingEndCommandCanControlMedia &&
                !deferResumeUntilCallEnds && !handsFreeBatteryStopPending &&
                !HandsFreeSession.batteryTooLow(this) && !CallControlGateway.hasOngoingCall(this)
            if (target != null && mayControlMedia) {
                val playbackLease = RecordingController.completeForPlayback(this, lease)
                if (playbackLease != null) {
                    // This is an atomic ownership handoff, with a new token. The
                    // old recorder's callbacks cannot affect the media command.
                    clearRecordingFlowState(releaseWakeLock = false)
                    recordedNotePlaybackLease = playbackLease
                    handsFreeCommandLease = playbackLease
                    if (playFromPocket) handsFreePocketPlayExitLease = playbackLease
                    ControlOwnership.markActive(playbackLease)
                    publishCompletedAssistantSession()
                    updateNotification("Recording ended · completing media command…")
                    try {
                        handsFreePlayback.performForRecordedNote(command, playbackLease, target) { result ->
                            if (handsFreeCommandLease == playbackLease && ControlOwnership.isCurrent(playbackLease)) {
                                HandsFreeSession.updateMessage(result.message)
                                finishPocketPlayIfNeeded(playbackLease, playFromPocket, result)
                            }
                            finishHandsFreeCommand(playbackLease)
                        }
                    } catch (_: RuntimeException) {
                        handsFreePlayback.cancel()
                        if (handsFreePocketPlayExitLease == playbackLease) {
                            handsFreePocketPlayExitLease = null
                            handsFreeAudioMonitor?.refresh()
                            updateHandsFreeAvailability()
                        }
                        HandsFreeSession.updateMessage("Recording ended. The media command could not complete.")
                        finishHandsFreeCommand(playbackLease)
                    }
                    return
                }
            }
            completeStop(lease)
            return
        }
        if (!topicOnly) {
            MediaControlGateway.finishVoiceNote(
                this,
                delayMs = RESUME_DELAY_MS,
                deferForCall = deferResumeUntilCallEnds
            )
        }
        completeStop(lease)
    }

    private fun completeStop(lease: ControlLease) {
        if (!isCurrentRecording(lease)) return
        if (afterHandsFreeCaptureClosed != null) {
            // An emergency Stop can arrive while the idle wake microphone is
            // handing off. Keep ownership until that close actually completes.
            afterHandsFreeCaptureClosed = { completeStop(lease) }
            return
        }
        val stoppedForCall = deferResumeUntilCallEnds
        clearRecordingFlowState()
        // Release only after the recorder, save and acknowledgement have finished.
        RecordingController.markStopped(this, lease)
        publishCompletedAssistantSession()
        if (handsFreeStartedAt != 0L) {
            if (handsFreeBatteryStopPending || HandsFreeSession.batteryTooLow(this)) {
                endHandsFreeListening(HANDS_FREE_BATTERY_MESSAGE, lowBattery = true)
            } else if (stoppedForCall || CallControlGateway.hasOngoingCall(this)) {
                endHandsFreeListening("Hands-free listening stopped for a call.")
            } else {
                updateNotification("Returning to hands-free listening…")
                resumeHandsFreeCommands()
            }
            return
        }
        handsFreeForeground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun clearRecordingFlowState(releaseWakeLock: Boolean = true) {
        if (releaseWakeLock) releaseRecordingWakeLock()
        handler.removeCallbacks(beginAfterBeep)
        handler.removeCallbacks(announceHandsFreeRecordingStart)
        handler.removeCallbacks(callSafetyCheck)
        cancelRecordingDeadline()
        stopHandler.removeCallbacksAndMessages(null)
        releaseStopTone()
        recordingLease?.let(recordingExitRequest::clear)
        recordingLease = null
        recordingEndCommand = null
        recordingEndCommandCanControlMedia = false
        recordingEndCommandFromPocketBluetooth = false
        handsFreePocketBluetoothRecording = false
        handsFreePocketBluetoothAddress = null
        handsFreeRecording = false
        speakerRecordingTarget = null
        recordingFlowRequestedAtElapsedMs = 0L
        pauseRetryDeadlineElapsedMs = 0L
        recorderStage = "not started"
        stopping = false
        stopCompletionStarted = false
        voiceControlled = false
        topicOnly = false
        assistantVoiceSessionId = null
        deferResumeUntilCallEnds = false
    }

    private fun publishCompletedAssistantSession() {
        val sessionId = completedAssistantVoiceSessionId ?: return
        completedAssistantVoiceSessionId = null
        sendBroadcast(
            Intent(ACTION_ASSISTANT_VOICE_SESSION_COMPLETED)
                .setPackage(packageName)
                .putExtra(EXTRA_ASSISTANT_VOICE_SESSION_ID, sessionId)
        )
    }

    private fun saveMetadata(
        audioFile: File,
        mediaContext: MediaControlGateway.VoiceNoteMediaContext?
    ): MetadataSave =
        try {
            val recordedAt = System.currentTimeMillis()
            val standaloneTitle = SimpleDateFormat(
                "dd MMM yyyy, h:mm a",
                Locale.getDefault()
            ).format(Date(recordedAt))

            val json = JSONObject()
                .put("audioFile", audioFile.name)
                .put("metadataVersion", 5)
                .put("recordedAtEpochMs", recordedAt)
                .put("type", if (topicOnly) "TOPIC_ONLY" else if (mediaContext?.isStandalone == false) "MEDIA_LINKED" else "STANDALONE")
                .put("topicOnly", topicOnly)
                .put("title", mediaContext?.title ?: standaloneTitle)
                .put("sourcePackage", mediaContext?.packageName ?: JSONObject.NULL)
                .put("sourceApp", mediaContext?.appName ?: JSONObject.NULL)
                .put("module", mediaContext?.module ?: JSONObject.NULL)
                .put("subtitleOrChapter", mediaContext?.subtitle ?: JSONObject.NULL)
                .put("author", mediaContext?.author ?: JSONObject.NULL)
                .put("playbackPositionMs", mediaContext?.playbackPositionMs ?: JSONObject.NULL)
                .put("sourceUrl", mediaContext?.sourceUrl ?: JSONObject.NULL)
                .put("recordingInput", recordingInputLabel)
                .put("originDeviceId", SyncRevisionStore.deviceId(this))
                .put("originDeviceName", SyncRevisionStore.deviceName())
                .put("originDeviceType", "ANDROID")
                .put("transcriptionStatus", if (topicOnly) "NOT_REQUESTED" else "PENDING")

            val metadataFile = File(
                audioFile.parentFile,
                audioFile.nameWithoutExtension + ".json"
            )
            val data = json.toString(2).toByteArray(Charsets.UTF_8)
            DeviceStorage.writeAtomically(metadataFile, data.size.toLong(), keepReserve = false) { it.write(data) }
            val baseName = audioFile.nameWithoutExtension
            DeltaChangeJournal.recordFile(
                this,
                "recording-audio:$baseName",
                DeltaEntityKind.RECORDING_AUDIO,
                audioFile,
                "recordings/${audioFile.name}"
            )
            DeltaChangeJournal.recordFile(
                this,
                "recording-metadata:$baseName",
                DeltaEntityKind.RECORDING_METADATA,
                metadataFile,
                "recordings/${metadataFile.name}"
            )
            SyncRevisionStore.markLocalModified(this)
            MetadataSave.SAVED
        } catch (error: Exception) {
            ButtonEventStore.record(
                ButtonEvent.recordingResult(
                    "Audio saved, but metadata failed: ${error.javaClass.simpleName}",
                    false
                )
            )
            if (DeviceStorage.isFull(error)) MetadataSave.STORAGE_FULL else MetadataSave.FAILED
        }

    @Suppress("DEPRECATION")
    private fun acquireRecordingWakeLock() {
        if (recordingWakeLock?.isHeld == true) return
        val wakeFlags = if (topicOnly || voiceControlled) {
            PowerManager.PARTIAL_WAKE_LOCK
        } else {
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP
        }
        recordingWakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(
                wakeFlags,
                "${packageName}:voice-note-recording"
            )
            .apply {
                setReferenceCounted(false)
                when {
                    voiceControlled -> acquire()
                    topicOnly -> acquire(TOPIC_RECORDING_MAX_WAKE_MS)
                    else -> acquire(MAX_RECORDING_MS + WAKE_LOCK_SAFETY_MS)
                }
            }
    }

    private fun refreshRecordingWakeLock() {
        recordingWakeLock?.takeIf { it.isHeld }?.release()
        recordingWakeLock = null
        acquireRecordingWakeLock()
    }

    private fun releaseRecordingWakeLock() {
        recordingWakeLock?.takeIf { it.isHeld }?.release()
        recordingWakeLock = null
    }

    private fun releaseBluetoothRoute() {
        pocketNoteInput = null
        pocketNoteInputDeadline = 0L
        if (communicationRouteRequested && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!serviceDestroyed) beginPocketBluetoothHandoff(
                handsFreePocketBluetoothAddress ?: handsFreeAudioState.selectedBluetoothAddress)
            getSystemService(AudioManager::class.java).clearCommunicationDevice()
        }
        communicationRouteRequested = false
    }

    private fun findBluetoothMicrophone(): AudioDeviceInfo? {
        val audioManager = getSystemService(AudioManager::class.java)
        return audioManager
            .getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { device ->
                device.isSource && (
                    device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        (
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                device.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                        )
                    )
            }
    }

    private fun safeFilePart(value: String): String {
        val cleaned = value
            .replace(Regex("[^A-Za-z0-9]+"), "-")
            .trim('-')
            .take(40)
        return cleaned.ifBlank { "Media" }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Voice-note recording",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows when Rider Notes is using the microphone"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Rider Notes")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .apply {
                val listeningStartedAt = handsFreeStartedAt
                val lease = recordingLease?.takeIf(::isCurrentRecording)
                ControlOwnership.snapshot.lease?.let { setSubText("Control: ${ownerLabel(it.owner)}") }
                if (lease != null) {
                    addAction(
                        android.R.drawable.ic_media_pause,
                        "Stop and save",
                        PendingIntent.getService(
                            this@VoiceRecordingService,
                            2002,
                            Intent(this@VoiceRecordingService, VoiceRecordingService::class.java)
                                .setAction(ACTION_STOP)
                                .setData(Uri.fromParts("ridernotes", "stop-recording", lease.id))
                                .putExtra(EXTRA_CONTROL_LEASE_ID, lease.id)
                                .putExtra(EXTRA_CONTROL_OWNER, lease.owner.name)
                                .putExtra(EXTRA_CONTROL_OVERRIDE, true),
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                    )
                }
                if (listeningStartedAt != 0L) {
                    // This action targets the live reader. Opening the main activity
                    // would end listening and discard its RAM-only history.
                    val token = HandsFreeSession.state.value.missedWakeToken
                    if (token != null && token == handsFreeCapture?.missedWakeToken &&
                        recordingLease == null && !handsFreeEnvironmentSuspended &&
                        afterHandsFreeCaptureClosed == null) {
                        setContentTitle("Rider Notes · Listening with FN enabled")
                        addAction(android.R.drawable.ic_menu_save, "Missed wake (FN)",
                            PendingIntent.getService(this@VoiceRecordingService, 2005,
                                missedWakeIntent(this@VoiceRecordingService, listeningStartedAt, token),
                                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                    }
                    addAction(
                        android.R.drawable.ic_media_pause,
                        "End listening",
                        PendingIntent.getService(
                            this@VoiceRecordingService,
                            2004,
                            Intent(this@VoiceRecordingService, VoiceRecordingService::class.java)
                                .setAction(ACTION_END_HANDS_FREE)
                                .setData(Uri.fromParts("ridernotes", "end-hands-free", listeningStartedAt.toString()))
                                .putExtra(EXTRA_HANDS_FREE_STARTED_AT, listeningStartedAt),
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                    )
                }
                if (lease?.owner == ControlOwner.MANUAL && RecordingController.isExtensionWindowOpen) {
                    addAction(
                        android.R.drawable.ic_input_add,
                        "Extend 40 seconds",
                        PendingIntent.getService(
                            this@VoiceRecordingService,
                            2003,
                            Intent(this@VoiceRecordingService, VoiceRecordingService::class.java)
                                .setAction(ACTION_EXTEND)
                                .setData(Uri.fromParts("ridernotes", "extend-recording", lease.id))
                                .putExtra(EXTRA_CONTROL_LEASE_ID, lease.id)
                                .putExtra(EXTRA_CONTROL_OWNER, ControlOwner.MANUAL.name),
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                    )
                }
            }
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(text))
        RiderRecordTileService.refresh(this)
    }

    override fun onDestroy() {
        val ownedRecording = recordingLease?.takeIf(::isCurrentRecording)
        serviceDestroyed = true
        removeOwnershipListener?.invoke()
        removeOwnershipListener = null
        finishHandsFreeSession(null)
        // A recording-end action can outlive the background listening session.
        // Always dispose that accepted action on actual service destruction.
        handsFreePlayback.cancel()
        handsFreeCommandLease?.let(ControlOwnership::release)
        handsFreeCommandLease = null
        recordedNotePlaybackLease = null
        cancelHandsFreeExpiration()
        handler.removeCallbacks(handsFreeHandoffTimeout)
        afterHandsFreeCaptureClosed = null
        handsFreeCapture?.close()
        recordingStarted = false
        handler.removeCallbacks(beginAfterBeep)
        handler.removeCallbacks(announceHandsFreeRecordingStart)
        releaseStartTone()
        handler.removeCallbacks(callSafetyCheck)
        cancelRecordingDeadline(updateController = ownedRecording != null)
        stopHandler.removeCallbacksAndMessages(null)
        releaseStopTone()
        announcement.cancel()
        releaseCapture()
        releaseBluetoothRoute()
        releaseRecordingWakeLock()
        if (ownedRecording != null) {
            if (topicOnly && !stopping) {
                TopicLibraryRepository.clearPendingRecordingGroup(this)
                sendBroadcast(Intent(ACTION_TOPIC_RECORDING_FINISHED).setPackage(packageName))
            } else if (!topicOnly && MediaControlGateway.currentVoiceNoteContext() != null) {
                // A service teardown can interrupt a spoken storage warning before it releases the old player.
                MediaControlGateway.finishVoiceNote(this, deferForCall = deferResumeUntilCallEnds)
            }
        }
        if (ownedRecording != null) RecordingController.markStopped(this, ownedRecording)
        recordingLease?.let(recordingExitRequest::clear)
        recordingLease = null
        publishCompletedAssistantSession()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val ACTION_MISSED_WAKE = "com.praveen.ridernotes.action.MISSED_WAKE"
        internal fun missedWakeIntent(context: Context, startedAt: Long, token: String) =
            Intent(context, VoiceRecordingService::class.java)
                .setAction(ACTION_MISSED_WAKE)
                .setData(Uri.fromParts("ridernotes", "missed-wake", token))
                .putExtra(EXTRA_HANDS_FREE_STARTED_AT, startedAt)

        const val ACTION_START = "com.praveen.ridernotes.action.START_RECORDING"
        internal const val ACTION_ARM_HANDS_FREE = "com.praveen.ridernotes.action.ARM_HANDS_FREE"
        internal const val ACTION_END_HANDS_FREE = "com.praveen.ridernotes.action.END_HANDS_FREE"
        internal const val EXTRA_HANDS_FREE_STARTED_AT = "com.praveen.ridernotes.extra.HANDS_FREE_STARTED_AT"
        internal const val EXTRA_HANDS_FREE_END_REASON = "com.praveen.ridernotes.extra.HANDS_FREE_END_REASON"
        internal const val EXTRA_CONTROL_LEASE_ID = "com.praveen.ridernotes.extra.CONTROL_LEASE_ID"
        internal const val EXTRA_CONTROL_OWNER = "com.praveen.ridernotes.extra.CONTROL_OWNER"
        internal const val EXTRA_CONTROL_OVERRIDE = "com.praveen.ridernotes.extra.CONTROL_OVERRIDE"
        const val EXTRA_TOPIC_ONLY = "com.praveen.ridernotes.extra.TOPIC_ONLY"
        internal const val EXTRA_VOICE_CONTROLLED = "com.praveen.ridernotes.extra.VOICE_CONTROLLED"
        internal const val EXTRA_ASSISTANT_VOICE_SESSION_ID =
            "com.praveen.ridernotes.extra.ASSISTANT_VOICE_SESSION_ID"
        internal const val ACTION_ASSISTANT_VOICE_SESSION_COMPLETED =
            "com.praveen.ridernotes.action.ASSISTANT_VOICE_SESSION_COMPLETED"
        const val EXTRA_STARTED_AT_ELAPSED_MS = "com.praveen.ridernotes.extra.STARTED_AT_ELAPSED_MS"
        const val ACTION_TOPIC_RECORDING_STARTED =
            "com.praveen.ridernotes.action.TOPIC_RECORDING_STARTED"
        const val ACTION_TOPIC_RECORDING_FINISHED =
            "com.praveen.ridernotes.action.TOPIC_RECORDING_FINISHED"
        const val ACTION_STOP = "com.praveen.ridernotes.action.STOP_RECORDING"
        const val ACTION_STOP_FOR_CALL =
            "com.praveen.ridernotes.action.STOP_RECORDING_FOR_CALL"
        const val ACTION_EXTEND = "com.praveen.ridernotes.action.EXTEND_RECORDING"
        const val ACTION_HOLD_AUTO_STOP =
            "com.praveen.ridernotes.action.HOLD_RECORDING_AUTO_STOP"

        private const val CHANNEL_ID = "rider_notes_recording"
        private const val NOTIFICATION_ID = 2001
        private const val VOICE_RECORDING_NOTIFICATION = "Recording · wake, then Stop, Pause, Play or Back after the beep"
        private const val WAV_HEADER_BYTES = 44L
        private const val MAX_RECORDING_MS = 40_000L
        private const val HANDS_FREE_RECORDING_LIMIT_REASON = "six-minute hands-free recording limit"
        private const val HANDS_FREE_RECORDING_SILENCE_REASON = "5 seconds without speech"
        private const val HANDS_FREE_RECORDING_DECLINED_REASON = "recording continuation declined"
        private const val CALL_SAFETY_CHECK_MS = 500L
        private const val WARNING_WINDOW_MS = 4_000L
        private const val WARNING_BEEP_COUNT = 8
        private const val WARNING_BEEP_MS = 160
        private const val WARNING_BEEP_STEP_MS = 500L
        private const val GESTURE_RESOLUTION_GRACE_MS = 1_100L
        private const val DEADLINE_CHECK_MS = 250L
        private const val WAKE_LOCK_SAFETY_MS = 10_000L
        private const val TOPIC_RECORDING_MAX_WAKE_MS = 12 * 60 * 60 * 1_000L
        private const val START_BEEP_MS = 120
        private const val START_BEEP_TAIL_MS = 100L
        private const val RESUME_DELAY_MS = 1_500L
        private const val ROUTE_SETTLE_MS = 300L
        private const val END_BEEP_MS = 160
        private const val END_BEEP_STEP_MS = 320L
        private const val PAUSE_RETRY_MS = 300L
        private const val MEDIA_PAUSE_WAIT_MS = 3_000L
        private const val HANDS_FREE_SAFETY_CHECK_MS = 10_000L
        private const val HANDS_FREE_HANDOFF_TIMEOUT_MS = 5_000L
        private const val HANDS_FREE_BATTERY_MESSAGE = "Hands-free listening stopped. Battery is below 15% and no charger is connected."
        private const val HANDS_FREE_EXIT_MESSAGE = "Hands-free listening ended by voice."
    }
}

