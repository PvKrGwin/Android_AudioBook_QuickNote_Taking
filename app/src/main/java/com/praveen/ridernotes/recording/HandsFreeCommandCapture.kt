package com.praveen.ridernotes.recording

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import com.praveen.ridernotes.media.MediaControlGateway
import com.praveen.ridernotes.voice.VoiceCommand
import com.praveen.ridernotes.voice.ChitChatWakePcm
import com.praveen.ridernotes.voice.CommandWindowPcm
import com.praveen.ridernotes.voice.CommandFallbacks
import com.praveen.ridernotes.voice.CommandRecovery
import com.praveen.ridernotes.voice.GoogleCommandProbe
import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.VoiceSignatureRoute
import com.praveen.ridernotes.voice.VoiceSignatureVerifier
import com.praveen.ridernotes.voice.VoiceSignatureTextEngine
import com.praveen.ridernotes.voice.VoiceSignatureLearnedCommands
import com.praveen.ridernotes.voice.WakeListeningPreferences
import com.praveen.ridernotes.voice.RecentVoiceSamples
import kotlin.math.sqrt
import kotlin.math.log10
import com.praveen.ridernotes.voice.LockScreenVoiceCommandDetector
import com.praveen.ridernotes.voice.ScribCommandProbe
import java.util.concurrent.atomic.AtomicBoolean

/** Waits for a command. Manually marked misses use a separate idle-only history. */
internal class HandsFreeCommandCapture(
    context: Context,
    private val onResult: (LockScreenVoiceCommandDetector.Result, ControlLease) -> Unit,
    private val onReady: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onClosed: () -> Unit,
    private val onCommandWindowExpired: (ControlLease) -> Unit,
    private val onDiagnostics: (String) -> Unit = {},
    private val onWakeStatus: (String) -> Unit = {},
    private val onWakeDetected: (String) -> Unit = {},
    private val onCommandDecoded: (String, String, Long, String) -> Unit = { _, _, _, _ -> },
    val preferBluetoothWake: Boolean = false,
    val pocketBluetoothAddress: String? = null,
    startPaused: Boolean = false,
    private val onInternalAudioChanged: (Boolean) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    // The first microphone can report readiness without admitting the enable prompt.
    private val paused = AtomicBoolean(startPaused)
    private val resetRequested = AtomicBoolean(false)
    private val wakeQueued = AtomicBoolean(false)
    // A speculative Scrib lookup must never reserve the live keyword detector.
    private val wakeProbePending = AtomicBoolean(false)
    // The microphone reader also owns the detector, including its release.
    private var lastDiagnosticAt = 0L
    private var energy = 0.0
    private var sampleCount = 0L
    private var peak = 0
    private var sessionPeak = 0
    private val wakeOptions = WakeListeningPreferences.read(context)
    private val wakeLog = WakeLog(appContext, wakeOptions, inNote = false, pocketBluetooth = preferBluetoothWake)
    private val missed = if (wakeLog.allowMissed) MissedWakeHistory() else null
    val missedWakeToken = missed?.let { java.util.UUID.randomUUID().toString() }
    private val wakeHistory = if (wakeLog.enabled) RecordingWakeLevels() else null
    private val speakerWakeLevel = SpeakerWakeLevel.create(wakeOptions, preferBluetoothWake,
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU)
    // Separate from the continuously running native stream. A completed clip
    // must not erase the next keyword's history.
    // Measure also when logging without a level filter. Only the user's
    // configured speaker filter can act on the measured result.
    private val liveMeter = speakerWakeLevel?.live ?: if (wakeLog.enabled) SpeakerWakeLevel.Meter() else null
    private val endpointMeter = liveMeter?.let { SpeakerWakeLevel.Meter() }
    private val sourceSession = HandsFreeSession.state.value.startedAtElapsedMs
    private var sourceStream = Any()
    private val sourceMonitor get() = WakeSourceMonitor.active?.takeIf { it.session == sourceSession }
    private val personalVoice = if (wakeOptions.personalVoiceEnabled)
        VoiceSignatureVerifier(appContext, wakeOptions.personalVoiceThreshold) else null
    @Volatile private var personalVoiceStatus = if (personalVoice != null) "Personal voice signature on · waiting for a candidate" else "Personal voice signature off"
    private var microphoneLabel = "Microphone route pending"
    @Volatile private var scribText = "No Scrib result yet"
    @Volatile private var lastWakePhrase = "No wake phrase detected yet"
    @Volatile private var lastWakeAt: Long? = null
    @Volatile private var savedWakeStatus = ""
    @Volatile private var localWords = "No command words decoded yet"
    @Volatile private var localStatus = "Local command recognizer starting"
    @Volatile private var lastScribWords = "No fallback words decoded yet"
    private val manager = context.getSystemService(AudioManager::class.java)
    private val speakerGate = if (wakeOptions.lowerSpeakerForWake && !preferBluetoothWake &&
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) SpeakerWakeGate() else null
    private val speakerPlayback = speakerGate?.let { SpeakerWakePlayback(manager, main, appContext) }
    private var speakerSpeechHint = RecordingSpeechActivity.UNAVAILABLE
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).build())
        .setOnAudioFocusChangeListener { }.build()
    // Only an accepted wake during verified phone playback may ask other
    // players to yield. Ordinary listening, headphones and retries keep their focus policy.
    private val speakerFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        .setOnAudioFocusChangeListener { }.build()
    private val wakeRoute = VoiceCueAudioRoute(context)
    private var heldFocus: AudioFocusRequest? = null
    private var speakerWake = false
    private var speakerTurnLease: ControlLease? = null
    private var speakerWatch: Runnable? = null
    @Volatile private var wakeFocusStatus = ""
    private val wakeAcknowledgement = RequiredWakeAcknowledgement(context, onInternalAudioChanged)
    @Volatile private var microphoneRouteRevision = 0L
    @Volatile private var wakeCueStatus = "Not triggered yet"
    @Volatile private var commandUntil = 0L
    @Volatile private var commandAfter = 0L
    @Volatile private var submitted = false
    @Volatile private var directBackWindow = false
    @Volatile private var awaitingRewindDuration = false
    private val windowLock = Any()
    private var windowGeneration = 0L
    private var audioPreparationGeneration = 0L
    private var windowLease: ControlLease? = null
    private var commandPlaybackTarget: Pair<ControlLease, MediaControlGateway.VoicePlaybackTarget>? = null
    private var commandVolumeTarget: Pair<ControlLease, MediaControlGateway.VoicePlaybackTarget>? = null
    private val commandTurn = HandsFreeCommandTurn()
    // A turn outlives individual decoding windows (e.g. Back → how many
    // seconds?). A stale timeout must never finish another turn's review.
    private val loggedTurn = WakeLogTurn<WakeLog.Event>()
    @Volatile private var lastSpeakerDipAt: Long? = null
    private class WakeHit(
        val phrase: String, val engine: String, val words: String?, val check: String?,
        val level: Double?, val floor: Double?, val audio: FloatArray?,
        val reference: String?, val preWakeFloor: Double?,
        val localHint: String? = null, val capturedAt: Long? = null,
        val input: VoiceSignatureRoute?, val path: MicrophoneCapturePath? = null
    )
    private var turnExpiry: Runnable? = null
    private var cooldownObserved = false // Reader-thread-owned.
    private var scribProbe: ScribCommandProbe? = null // Main-thread-owned, one per submission.
    private var googleProbe: GoogleCommandProbe? = null
    private val googleStandby = when {
        android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S -> "Google on-device · Android 12+ required"
        wakeOptions.googleCommands -> "Google on-device · standby for missed commands"
        else -> "Google on-device · off"
    }
    @Volatile private var googleStatus = googleStandby
    private var personalWakeProbe: ScribCommandProbe? = null // Main-thread-owned, bounded secondary candidate.
    private var personalWakeLogAudio: FloatArray? = null
    // A verified array is optional. Even a single phone channel can retry a
    // quiet utterance on the worker without interrupting the native stream.
    private val enhancement = if (!preferBluetoothWake)
        WakeEnhancementWorker(appContext, wakeOptions, logAcceptedWake = wakeLog.enabled) else null
    private val enhancementWindow = enhancement?.let { WakeEnhancementWindow() }
    @Volatile private var enhancementStatus = when {
        preferBluetoothWake -> "Bluetooth wake · direction unavailable"
        !wakeOptions.beamforming -> "Phone wake · single channel · direction off"
        else -> "Enhanced wake · waiting for likely speech"
    }
    // The baseline gate always receives the original channel. A second
    // independent gate can rescue a wake when the first mic is occluded.
    private var otherWakeVad: HandsFreeSpeechActivityDetector? = null
    private val primarySpeech = WakeSpeechWindow()
    private val otherSpeech = WakeSpeechWindow()
    private var otherWakeVadAttempted = false
    private val personalWakeSpeech = PersonalWakeSpeechCandidate()
    // Only read for an endpoint labelled by this same enrolled native hit.
    private var enrolledWakeLevel: Double? = null
    private var enrolledWakeWords: String? = null
    private var personalWakeVad: HandsFreeSpeechActivityDetector? = null
    private var personalWakeVadAttempted = false
    private var cachedWakeRoute: VoiceSignatureRoute? = null
    private var hasWakeEnrollment = false
    @Volatile private var wakeSpeechStatus = if (personalVoice != null)
        "Stage 1 · native keyword detector" else "Standard native wake detection"
    @Volatile private var wakeCandidateWords = "No secondary wake candidate yet"
    private val commandAudio = RecentVoiceSamples(16000 * 4)
    private val commandBoundary = CommandSpeechBoundary()
    private val speakerNoiseFloor = SpeakerResidualNoiseFloor()
    @Volatile private var wakeSpeakerFloorDbfs: Double? = null
    private var admittedCommandDbfs: Double? = null
    @Volatile private var commandLevelStatus = "Command level gate waiting for wake acknowledgement"
    @Volatile private var lastCommandCapture = ""
    private val inlineBackAudio = InlineBackCommandCapture()
    private var speechStart = -1L
    private var expiry: Runnable? = null

    /** This timer remains live while the rewind question has paused capture. */
    private fun scheduleTurnExpiry(turn: HandsFreeCommandTurn.Turn) {
        if (!commandTurn.isCurrent(turn) || closed.get()) return
        turnExpiry?.let(main::removeCallbacks)
        val check = object : Runnable {
            override fun run() {
                if (!commandTurn.isCurrent(turn) || closed.get()) return
                val now = SystemClock.elapsedRealtime()
                if (now < turn.deadlineMs) {
                    main.postDelayed(this, turn.deadlineMs - now)
                    return
                }
                if (!canExpireHandsFreeTurn(ControlOwnership.snapshot, turn,
                        currentTurn = commandTurn.current(), nowMs = now, captureClosed = closed.get())) {
                    // A promoted recording or playback command owns its own
                    // lifetime. This old input timer must not interrupt it.
                    commandTurn.cancel(turn.lease)
                    return
                }
                paused.set(true)
                endWindow(releaseLease = false)
                scribText = "Wake interaction reached its total time limit"
                onCommandWindowExpired(turn.lease)
            }
        }
        turnExpiry = check
        main.postDelayed(check, (turn.deadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }

    private fun cancelTurnExpiry() {
        turnExpiry?.let(main::removeCallbacks)
        turnExpiry = null
    }

    private fun scheduleWindowExpiry(generation: Long) {
        expiry?.let(main::removeCallbacks)
        expiry = Runnable {
            val now = SystemClock.elapsedRealtime()
            val early = synchronized(windowLock) {
                windowGeneration == generation && commandUntil != 0L && now < commandUntil
            }
            if (early) {
                scheduleWindowExpiry(generation)
                return@Runnable
            }
            if (failPendingWake(generation, "Wake acknowledgement or microphone preparation timed out")) return@Runnable
            val expiredLease = synchronized(windowLock) {
                val lease = windowLease
                if (lease != null && canAnnounceHandsFreeTimeout(
                        ControlOwnership.snapshot, lease,
                        expectedGeneration = generation, currentGeneration = windowGeneration,
                        deadlineMs = commandUntil, nowMs = now,
                        capturePaused = paused.get(), captureClosed = closed.get(),
                        commandWindowOpen = !directBackWindow && commandAfter != Long.MAX_VALUE
                    ) && paused.compareAndSet(false, true)) {
                    // Atomically invalidate the window while retaining its exact
                    // input lease. A stale decode/cancel cannot claim this cue.
                    check(endWindow(releaseLease = false, expectedGeneration = generation))
                    lease
                } else null
            }
            if (expiredLease != null) {
                onCommandWindowExpired(expiredLease)
            } else if (endWindow(expectedGeneration = generation) && !paused.get() && !closed.get()) {
                onWakeStatus("Waiting for Chit-Chat Notes, Tik-Tik Notes, Panda Notes, Hey Notes or Rider Notes.")
            }
        }.also { main.postDelayed(it, (commandUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0L)) }
    }

    private fun finishLog(lease: ControlLease?, outcome: String, command: VoiceCommand? = null) {
        val event = synchronized(windowLock) { loggedTurn.take(lease) } ?: return
        event.finish(outcome, command?.toString())
    }

    /** Capture only this detection's evidence, before taking focus or
     * requesting a headset microphone. Never copy session-wide last results. */
    private fun startLog(lease: ControlLease, hit: WakeHit) {
        val event = wakeLog.begin(hit.phrase,
            "wakeEngine" to hit.engine,
            "wakeReferencePhrase" to hit.reference,
            "wakeInput" to hit.input?.name,
            "wakeClipPeak20Dbfs" to if (hit.input == VoiceSignatureRoute.PHONE) hit.audio?.let(::clipPeak20Dbfs) else null,
            "wakeVoiceCheck" to hit.check,
            "wakeDbfs" to hit.level,
            "speakerFloorDbfs" to hit.floor,
            "preWakeFloorDbfs" to hit.preWakeFloor,
            "speakerActive" to microphone.selectedSpeakerPlaying,
            "candidateAgeMs" to hit.capturedAt?.let { SystemClock.elapsedRealtime() - it },
            wakeAudio = hit.audio) ?: return
        hit.path?.let { event.add(*it.fields("wake")) }
        loggedTurn.start(lease, event)?.finish("cancelled")
        event.media(commandPlaybackTarget?.second)
        lastSpeakerDipAt?.let { time ->
            val age = SystemClock.elapsedRealtime() - time
            if (age in 0L..SpeakerWakeVolume.WINDOW_MS)
                event.add("speakerDipAgeMs" to age, "speakerDip" to speakerPlayback?.detail)
        }
        hit.localHint?.let { event.transcript("wake_local", it, "Scrib verification requested") }
        event.transcript(hit.engine, hit.words, hit.check)
    }

    /** Called under windowLock. Only actual wake-listening PCM is eligible.
     * The mic clears its live route even on an empty read, so use the route
     * recorded with the last nonempty read and check the route revision here. */
    private fun missedScope(now: Long): MissedWakeHistory.Scope? {
        if (closed.get() || paused.get() || resetRequested.get() || commandUntil != 0L ||
            windowLease != null || directBackWindow || awaitingRewindDuration ||
            !commandTurn.canWake(now)) return null
        val owner = ControlOwnership.snapshot
        if (owner.lease != null) return null
        return MissedWakeHistory.Scope(windowGeneration, microphoneRouteRevision, owner.revision)
    }

    fun markMissedWake(): Boolean {
        val history = missed ?: return false
        val (report, path) = synchronized(windowLock) {
            if (wakeQueued.get()) return false
            val now = SystemClock.elapsedRealtime()
            val clip = history.take(missedScope(now), now, wakeProbePending.get()) ?: return false
            clip to microphone.capturePath?.takeIf { it.route?.name == clip.input }
        }
        wakeLog.markMissed(report, path)
        return true
    }

    private fun rejectedWake(generation: Long, epoch: Long?, phrase: String, level: Double?, reason: String,
                             capturedAt: Long? = null) {
        val history = missed ?: return
        synchronized(windowLock) {
            val now = SystemClock.elapsedRealtime()
            val scope = missedScope(now) ?: return
            if (generation == scope.window && (epoch == null || scope.route == epoch))
                history.rejected(scope, MissedWakeRejection(capturedAt ?: now, phrase, level, reason))
        }
    }

    private fun beginWindow(directBack: Boolean, after: Long, until: Long, hit: WakeHit?): Long? =
        synchronized(windowLock) {
            val now = SystemClock.elapsedRealtime()
            if (closed.get() || paused.get() || commandUntil != 0L || !commandTurn.canWake(now)) return@synchronized null
            val lease = ControlOwnership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT)
                ?: return@synchronized null
            val turn = commandTurn.begin(lease, now)
            if (turn == null) {
                ControlOwnership.release(lease)
                return@synchronized null
            }
            missed?.reset()
            windowGeneration++
            windowLease = lease
            speakerTurnLease = null
            // Some players pause as soon as the wake cue takes transient focus.
            // Preserve the original item and play state for this whole wake turn.
            commandPlaybackTarget = lease to MediaControlGateway.voicePlaybackTarget(appContext, rememberPlaying = !directBack && !preferBluetoothWake)
            commandVolumeTarget = lease to MediaControlGateway.voicePlaybackTarget(appContext, requireIdentifiedPaused = true)
            if (hit != null) startLog(lease, hit)
            directBackWindow = directBack
            awaitingRewindDuration = false
            commandAfter = after
            commandUntil = minOf(until, turn.deadlineMs)
            submitted = false
            postIfOpen { scheduleTurnExpiry(turn) }
            windowGeneration
        }

    private fun isCurrentWindow(generation: Long): Boolean = synchronized(windowLock) {
        windowGeneration == generation && commandUntil != 0L &&
            windowLease?.let(ControlOwnership::isCurrent) == true &&
            !closed.get() && !paused.get() && SystemClock.elapsedRealtime() < commandUntil
    }

    private fun finishCommand(generation: Long, command: VoiceCommand?) {
        if (!isCurrentWindow(generation)) return
        val lease = synchronized(windowLock) { windowLease } ?: return
        if (command == null && commandTurn.canContinueAfterMiss(lease, SystemClock.elapsedRealtime())) {
            // Keep the original deadline, focus, speaker pause and microphone.
            // Retire both probes before admitting fresh PCM on the reader thread.
            val oldScrib = scribProbe
            val oldGoogle = googleProbe
            scribProbe = null
            googleProbe = null
            oldScrib?.close()
            oldGoogle?.close()
            resetRequested.set(true)
            submitted = false
            return
        }
        if (!paused.compareAndSet(false, true)) return
        // The service keeps this exact input lease through command acknowledgement
        // or promotes it into a recording. Closing this window must not release it.
        endWindow(releaseLease = false)
        if (command != null && command != VoiceCommand.RequestRewindDuration) {
            commandTurn.cancel(lease)
            cancelTurnExpiry()
            finishLog(lease, "command", command)
        } else if (command == VoiceCommand.RequestRewindDuration) {
            loggedTurn.event?.add("rewindRequested" to true)
        }
        if (command != null) onResult(LockScreenVoiceCommandDetector.Result.Command(command), lease)
        else onResult(LockScreenVoiceCommandDetector.Result.Unclear, lease)
    }

    private fun claimSubmission(directBack: Boolean): Long? = synchronized(windowLock) {
        if (closed.get() || paused.get() || submitted || commandUntil == 0L ||
            directBackWindow != directBack) return@synchronized null
        submitted = true
        windowGeneration
    }

    /** Reader-thread endpoint. Only an unresolved transcript needs the other engines. */
    private fun submitAudio(samples: FloatArray, directBack: Boolean) {
        val generation = claimSubmission(directBack) ?: return samples.fill(0f)
        val event = if (wakeLog.enabled) synchronized(windowLock) {
            if (generation == windowGeneration) loggedTurn.event else null
        } else null
        event?.commandAudio(samples)
        if (event != null) microphone.capturePath?.let { event.add(*it.fields("command")) }
        event?.add("commandInput" to microphone.signatureRoute?.name,
            "commandClipPeak20Dbfs" to if (microphone.signatureRoute == VoiceSignatureRoute.PHONE)
                clipPeak20Dbfs(samples) else null,
            "commandGainRetry" to null, "commandGainRetrySelected" to null,
            "commandClipMs" to samples.size / 16, "commandStage" to when {
                directBack -> "inline_back"
                awaitingRewindDuration -> "rewind_duration"
                else -> "command"
            })
        // Capture the route-specific embedding on the reader thread, once for
        // this exact utterance. Both local and Scrib results share this evidence.
        val voiceEvidence = personalVoice?.evidence(microphone.signatureRoute, samples,
            admittedCommandDbfs = if (directBack) null else admittedCommandDbfs)
        val decodeStartedAt = SystemClock.elapsedRealtime()
        var gainRetry = false
        var originalWords: String? = null
        var retryWords: String? = null
        val text = commandRecognizer?.let { recognizer ->
            runCatching {
                if (directBack) {
                    // This shortcut includes its spoken address. Replay the bounded
                    // retained utterance because the local command decoder is idle
                    // until a wake window has been accepted.
                    recognizer.reset()
                    val pcm = ShortArray(samples.size) { (samples[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort() }
                    recognizer.accept(pcm, pcm.size)
                }
                val original = recognizer.finish().trim()
                originalWords = original
                if (directBack) return@runCatching original
                val local = VoiceSignatureLearnedCommands.resolveHybrid(voiceEvidence?.profile,
                    VoiceSignatureTextEngine.LOCAL, original, false, awaitingRewindDuration)
                // Never reinterpret a valid command or a conflicting learned
                // alias. Retry only this complete recording, never a prefix.
                if (local.command != null || local.conflict) return@runCatching original
                val levelled = CommandRecovery.normalizedPcm(samples, admittedCommandDbfs)
                    ?: return@runCatching original
                try {
                    recognizer.reset()
                    recognizer.accept(levelled, levelled.size)
                    val second = recognizer.finish().trim()
                    retryWords = second
                    if (CommandRecovery.literal(second, awaitingRewindDuration) == null) original
                    else {
                        gainRetry = true
                        second
                    }
                } finally { levelled.fill(0) }
            }.getOrElse { error ->
                disableLocalRecognizer(error)
                ""
            }
        }.orEmpty()
        val decodeMs = SystemClock.elapsedRealtime() - decodeStartedAt
        localWords = if (text.isBlank()) "No final text" else "Final · $text"
        val command = when {
            directBack -> VoiceCommand.parseShortBack(text)
            awaitingRewindDuration -> VoiceCommand.parseRewindDuration(text)
            else -> VoiceCommand.parseAfterWake(text)
        }
        localStatus = when {
            personalVoice != null -> "Local words decoded · checking default and learned vocabulary"
            command != null -> "Local command accepted · final decode ${decodeMs} ms"
            commandRecognizer != null -> "Local words were not a complete command · trying fallback"
            else -> localStatus
        }
        main.post {
            try {
                if (!isCurrentWindow(generation) || !submitted) return@post
                val verified = if (personalVoice == null) command else
                    verifyPersonalCommand(text, voiceEvidence, directBack, VoiceSignatureTextEngine.LOCAL)
                val label = if (gainRetry) "Local · quiet retry" else "Local"
                if (event != null) {
                    val decision = commandVerdict(verified)
                    if (verified != null) event.add("commandSource" to label)
                    event.add("localDecodeMs" to decodeMs, "commandDecision" to decision,
                        "commandGainRetry" to (retryWords != null), "commandGainRetrySelected" to gainRetry)
                    event.transcript("command_local", originalWords, when {
                        originalWords == null -> "Local decoder unavailable"
                        gainRetry -> "No complete command before gain retry"
                        else -> decision
                    })
                    retryWords?.let { event.transcript("command_local_retry", it,
                        if (gainRetry) decision else "No supported command on gain retry") }
                }
                if (text.isNotBlank()) reportCommand(text, label, decodeMs, verified)
                onDiagnostics(commandDiagnostics())
                // Never let a different spelling of the same rejected voice
                // escape its enrollment requirement via another recognizer.
                if (verified != null || voiceEvidence?.commandRejected == true)
                    finishCommand(generation, verified)
                else submitFallbacks(generation, samples, directBack, voiceEvidence)
            } finally { samples.fill(0f) }
        }
    }

    private fun submitFallbacks(generation: Long, samples: FloatArray, directBack: Boolean,
                                voiceEvidence: VoiceSignatureVerifier.Evidence?) {
        if (!isCurrentWindow(generation)) return
        // A callback belongs to exactly this window. Closing/recreating the probe also
        // prevents its old 12-second lease from swallowing a later request.
        scribProbe?.close()
        googleProbe?.close()
        googleProbe = null
        val decodeStartedAt = SystemClock.elapsedRealtime()
        val useGoogle = wakeOptions.googleCommands && !directBack &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
        val fallbacks = CommandFallbacks(useGoogle)
        val event = loggedTurn.event
        event?.add("googleRequested" to useGoogle)
        if (useGoogle) {
            googleStatus = "Google on-device · checking this command"
            val google = GoogleCommandProbe(appContext)
            googleProbe = google
            google.submit(samples) result@{ words, status ->
                if (!isCurrentWindow(generation) || !submitted || googleProbe !== google) return@result
                googleProbe = null
                val literal = words?.let { CommandRecovery.literal(it, awaitingRewindDuration) }
                if (words != null && literal == null && personalVoice != null)
                    personalVoiceStatus = "Google words were not a complete supported command"
                val verified = if (literal == null || words == null || personalVoice == null) literal else
                    verifyPersonalCommand(words, voiceEvidence, false, VoiceSignatureTextEngine.GOOGLE)
                googleStatus = if (words == null) status else
                    "Google on-device · $words · " + if (verified == null) "rejected" else "accepted"
                if (event != null) {
                    val decision = if (words == null) status else commandVerdict(verified)
                    if (verified != null) event.add("commandSource" to "Google on-device")
                    event.add("googleDecodeMs" to (SystemClock.elapsedRealtime() - decodeStartedAt),
                        "commandDecision" to decision)
                    event.transcript("command_google", words, decision)
                }
                if (words != null) reportCommand(words, "Google on-device",
                    SystemClock.elapsedRealtime() - decodeStartedAt, verified)
                onDiagnostics(commandDiagnostics())
                if (voiceEvidence?.commandRejected == true ||
                    fallbacks.shouldFinish(VoiceSignatureTextEngine.GOOGLE, verified))
                    finishCommand(generation, verified)
            }
        }
        if (!isCurrentWindow(generation) || !submitted) return
        lateinit var probe: ScribCommandProbe
        probe = ScribCommandProbe(appContext, timeoutMs = if (directBack) 12_000L else 4_000L) { text ->
            if (!isCurrentWindow(generation) || !submitted || scribProbe !== probe) return@ScribCommandProbe
            scribText = text
            if (text == "Scrib: decoding…") {
                onDiagnostics(commandDiagnostics())
                return@ScribCommandProbe
            }
            val decoded = isDecodedScribText(text)
            val decodeMs = SystemClock.elapsedRealtime() - decodeStartedAt
            val verified = when {
                !decoded -> null
                personalVoice != null -> verifyPersonalCommand(text, voiceEvidence, directBack, VoiceSignatureTextEngine.SCRIB)
                directBack -> VoiceCommand.parseShortBack(text)
                awaitingRewindDuration -> VoiceCommand.parseRewindDuration(text)
                else -> VoiceCommand.parseAfterWake(text)
            }
            if (event != null) {
                val decision = if (decoded) commandVerdict(verified) else text
                if (verified != null) event.add("commandSource" to "Scrib fallback")
                event.add("scribDecodeMs" to decodeMs, "commandDecision" to decision)
                event.transcript("command_scrib", text.takeIf { decoded }, decision)
            }
            if (decoded) {
                lastScribWords = text
                reportCommand(text, "Scrib fallback", decodeMs, verified)
            }
            onDiagnostics(commandDiagnostics())
            if (voiceEvidence?.commandRejected == true ||
                fallbacks.shouldFinish(VoiceSignatureTextEngine.SCRIB, verified))
                finishCommand(generation, verified)
        }
        scribProbe = probe
        event?.add("scribRequested" to true)
        probe.submit(samples)
    }

    /** Publish the transcript with its own verdict. Idle wake diagnostics can
     * change immediately after the turn and must not overwrite this decision. */
    private fun reportCommand(text: String, engine: String, decodeMs: Long, command: VoiceCommand?) {
        onCommandDecoded(text, engine, decodeMs, commandVerdict(command))
    }

    private fun commandVerdict(command: VoiceCommand?): String {
        val verdict = if (command == null) "Rejected by recognizer" else "Recognized · $command"
        val detail = when {
            personalVoice != null -> " · $personalVoiceStatus"
            command == null -> " · no complete command in this window"
            else -> ""
        }
        return verdict + detail
    }

    private fun verifyPersonalCommand(
        text: String,
        evidence: VoiceSignatureVerifier.Evidence?,
        directBack: Boolean,
        textEngine: VoiceSignatureTextEngine
    ): VoiceCommand? {
        val verifier = personalVoice ?: return null
        val resolution = VoiceSignatureLearnedCommands.resolveHybrid(evidence?.profile, textEngine,
            text, directBack, awaitingRewindDuration)
        if (resolution.conflict || resolution.command == null || resolution.group == null) {
            personalVoiceStatus = if (resolution.conflict)
                "Personal voice · ambiguous learned words '$text' · retry or other decoder required"
            else "Personal voice · '$text' not found in default or saved vocabulary"
            onDiagnostics(commandDiagnostics())
            return null
        }
        val ids = resolution.phraseIds.orEmpty()
        if (ids.isEmpty()) {
            personalVoiceStatus = "Default vocabulary · no applicable enrollment for this microphone"
            onDiagnostics(commandDiagnostics())
            return resolution.command
        }
        personalVoiceStatus = verifier.verify(evidence, resolution.group, text, ids)
        if (evidence != null && !evidence.decisionAccepted) evidence.commandRejected = true
        if (evidence?.decisionAccepted == true)
            personalVoiceStatus += " · default or learned ${textEngine.name.lowercase()} vocabulary"
        onDiagnostics(commandDiagnostics())
        return resolution.command.takeIf { evidence?.decisionAccepted == true }
    }

    private fun rejectIncompleteCommand(directBack: Boolean) {
        val generation = claimSubmission(directBack) ?: return
        postIfOpen {
            if (isCurrentWindow(generation))
                loggedTurn.event?.add("commandDecision" to "Incomplete utterance")
            finishCommand(generation, null)
        }
    }

    // Reader-owned history. Freeze it before handing a candidate to asynchronous Scrib.
    private fun measuredSpeakerFloor() = if (microphone.speakerPlaybackActive) speakerNoiseFloor.estimate() else null

    private fun wake(phrase: String, level: Double?, expectedGeneration: Long? = null, expectedEpoch: Long? = null,
                     speakerFloor: Double? = measuredSpeakerFloor(),
                     wakeInput: VoiceSignatureRoute? = microphone.signatureRoute,
                     engine: String = "wake_native", words: String? = phrase, check: String? = null,
                     audio: FloatArray? = null, localHint: String? = null, capturedAt: Long? = null,
                     reference: String? = phrase, preWakeFloor: Double? = wakeHistory?.floorDbfs()) {
        if (!wakeQueued.compareAndSet(false, true)) return
        val phoneInput = wakeInput == VoiceSignatureRoute.PHONE
        val idleGeneration = synchronized(windowLock) { expectedGeneration ?: windowGeneration }
        // The native detector, worker and Scrib each clear their own PCM as soon
        // as their callback returns. Retain the winning clip until admission only.
        val hit = if (wakeLog.enabled) WakeHit(phrase, engine, words, check, level,
            speakerFloor, audio?.takeIf { it.isNotEmpty() }?.copyOf(), reference, preWakeFloor, localHint, capturedAt,
            input = wakeInput, path = microphone.capturePath?.takeIf { it.route == wakeInput }) else null
        main.post {
            // Hold the single admission until the command turn owns the mic.
            // A concurrent detector must not see an idle gap before beginWindow.
            try {
                if (closed.get() || synchronized(windowLock) { windowGeneration != idleGeneration ||
                        (expectedEpoch != null && microphoneRouteRevision != expectedEpoch) }) return@post
                // Check the actual output before reserving input, pausing a player or
                // moving to the command mic. A2DP can still use the built-in mic.
                if (speakerWakeLevel != null && !speakerWakeLevel.accepts(level, phoneInput,
                        phoneInput && wakeRoute.selectedSpeaker(requirePlayback = false))) {
                    wakeCandidateWords = "Below wake minimum or level unavailable · $phrase"
                    rejectedWake(idleGeneration, expectedEpoch, phrase, level, speakerWakeLevel.detail, capturedAt)
                    onDiagnostics(commandDiagnostics())
                    return@post
                }
                admitWake(phrase, speakerFloor, hit)
            } finally {
                hit?.audio?.fill(0f)
                wakeQueued.set(false)
            }
        }
    }

    /** Main thread only: existing microphone preparation and required-cue admission. */
    private fun admitWake(phrase: String, measuredSpeakerFloor: Double?, hit: WakeHit?) {
            // Do not feed the acknowledgement sound into command recognition.
            val generation = beginWindow(false, Long.MAX_VALUE, SystemClock.elapsedRealtime() + 20000L, hit)
                ?: return
            cancelPersonalWakeProbe()
            wakeSpeakerFloorDbfs = measuredSpeakerFloor
            lastWakePhrase = phrase
            clearCommandReadout()
            lastWakeAt = SystemClock.elapsedRealtime()
            wakeSpeechStatus = "Wake accepted · command follows the cue"
            wakeCandidateWords = "Accepted wake · $phrase"
            wakeCueStatus = "Wake accepted · preparing command microphone"
            wakeFocusStatus = ""
            onWakeDetected(phrase)
            onDiagnostics(commandDiagnostics())
            if (!isCurrentWindow(generation)) return
            scheduleWindowExpiry(generation)
            resetRequested.set(true)
            speakerWake = !preferBluetoothWake && wakeRoute.selectedSpeaker(requirePlayback = true)
            loggedTurn.event?.let { event ->
                event.add("speakerActive" to speakerWake)
                if (speakerWake || (!preferBluetoothWake && wakeRoute.selectedSpeaker(requirePlayback = false)))
                    event.add("output" to "phone_speaker", "phoneSpeakerSelected" to true)
                else if (preferBluetoothWake) event.add("phoneSpeakerSelected" to false)
                if (speakerWakeLevel != null) event.add("wakeLevelCheck" to speakerWakeLevel.detail)
            }
            // Pause the pre-focus item first. Transient focus alone can be
            // delayed or cause playback to come back during Record handoff.
            val quiet = if (speakerWake) {
                val lease = windowLease ?: return
                speakerTurnLease = lease
                val now = SystemClock.elapsedRealtime()
                SpeakerMediaPause(now).also {
                    it.observed(MediaControlGateway.checkSpeakerMedia(appContext, lease, playbackTargetFor(lease),
                        requestPause = true, duringWake = true), now, requested = true)
                }
            } else null
            val granted = requestFocus(if (speakerWake) speakerFocus else focus)
            if (!speakerWake) speakerPlayback?.restore()
            val mode = if (speakerWake) "speaker · transient" else "allow ducking"
            wakeFocusStatus = "Wake audio focus · $mode · " + if (granted) "granted" else "unavailable"
            loggedTurn.event?.add("audioFocus" to wakeFocusStatus)
            onDiagnostics(commandDiagnostics())
            onWakeStatus("Wake detected · preparing command microphone")
            val audioGeneration = synchronized(windowLock) { ++audioPreparationGeneration }
            val requested = microphone.requestCommandInput {
                postIfOpen microphoneReady@{
                    if (synchronized(windowLock) { audioPreparationGeneration != audioGeneration } ||
                        !isCurrentWindow(generation)) return@microphoneReady
                    if (quiet != null) awaitSpeakerQuiet(generation, quiet) else playWakeCue(generation)
                }
            }
            if (!requested) failPendingWake(generation, "Command microphone request unavailable")
    }

    /** Keep checking only the original player through the cue and answer.
     * The app's own chime can mark music active, so check the system-wide
     * playback bit only before the cue. Never wait forever for a media app. */
    private fun awaitSpeakerQuiet(generation: Long, quiet: SpeakerMediaPause, afterPrompt: Boolean = false) {
        val lease = speakerTurnLease ?: return
        val target = playbackTargetFor(lease)
        val watch = object : Runnable {
            private var cueStarted = afterPrompt
            override fun run() {
                if (speakerWatch !== this || !isCurrentWindow(generation) || speakerTurnLease != lease) return
                val now = SystemClock.elapsedRealtime()
                val request = quiet.mayRequestPause(now)
                val state = MediaControlGateway.checkSpeakerMedia(appContext, lease, target, request, duringWake = true)
                quiet.observed(state, now, request)
                if (cueStarted && commandAfter != Long.MAX_VALUE) {
                    quiet.commandObservation(state)
                    loggedTurn.event?.let { event ->
                        val prefix = if (afterPrompt) "rewind" else "speaker"
                        event.add("${prefix}MediaAtCommand" to quiet.atCommand,
                            "${prefix}MediaLast" to state,
                            "${prefix}PlayingDuringCommand" to quiet.playingDuringCommand)
                    }
                }
                if (state == SpeakerMediaState.ROUTE_CHANGED) {
                    speakerWatch = null
                    if (!cueStarted) failPendingWake(generation, "Phone speaker route changed")
                    return
                }
                if (!cueStarted) {
                    val music = runCatching { manager.isMusicActive }.getOrDefault(true)
                    when (quiet.wake(state, music, now)) {
                        SpeakerMediaPause.Wake.CANCEL -> {
                            failPendingWake(generation, "Phone speaker route unavailable")
                            return
                        }
                        SpeakerMediaPause.Wake.WAIT -> {
                            main.postDelayed(this, 60L)
                            return
                        }
                        SpeakerMediaPause.Wake.READY -> {
                            speakerPlayback?.restore()
                            wakeFocusStatus += " · quiet before chime"
                        }
                        SpeakerMediaPause.Wake.FOCUS_ONLY -> {
                            // Preserve the bounded dip for an uncooperative player.
                            wakeFocusStatus += " · player quiet unconfirmed"
                        }
                    }
                    loggedTurn.event?.add("speakerMediaAtCue" to state)
                    cueStarted = true
                    playWakeCue(generation)
                }
                if (speakerWatch === this && target is MediaControlGateway.VoicePlaybackTarget.Available &&
                    target.wasPlaying && target.media.item != null) main.postDelayed(this, 200L)
            }
        }
        speakerWatch = watch
        watch.run()
    }

    private fun requestFocus(request: AudioFocusRequest): Boolean {
        val granted = runCatching {
            manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }.getOrDefault(false)
        if (granted) heldFocus = request
        return granted
    }

    /** Existing native acoustic grammar is stage 1. All its default aliases remain
     * valid. Only an enrolled wake on the actual mic enters speaker verification. */
    private fun checkNativePersonalWake(keyword: String?, phrase: String, audio: FloatArray?,
                                        level: Double?, completeUtterance: Boolean = false): Boolean {
        val verifier = personalVoice ?: return false
        val address = VoiceWakeAddress.fromKeyword(keyword) ?: return false
        val route = microphone.signatureRoute
        val epoch = microphoneRouteRevision
        val generation = synchronized(windowLock) { windowGeneration }
        val profile = verifier.profile(route)
        val ids = VoiceSignatureLearnedCommands.savedWakeIds(profile, address.wakeKeyword)
        if (completeUtterance && ids.isEmpty()) return false
        wakeCandidateWords = if (completeUtterance) "Native wake · full speech retry · $phrase"
            else "Native candidate: $phrase"
        if (ids.isEmpty()) {
            if (wakeOptions.requiresEnrolledWake) {
                personalVoiceStatus = "Saved wakes only · enroll ${address.displayName} on the current microphone"
                rejectedWake(generation, epoch, address.displayName, level, personalVoiceStatus)
                return false
            }
            personalVoiceStatus = "Native keyword matched · default vocabulary, no enrollment for this microphone"
            if (idleCandidateCurrent(epoch, generation)) wake(address.displayName, level, generation, epoch,
                words = phrase, check = personalVoiceStatus)
            return false
        }
        personalVoiceStatus = "Stage 2 · checking native wake speaker"
        postIfOpen { onDiagnostics(commandDiagnostics()) }
        val evidence = verifier.evidence(route, audio)
        personalVoiceStatus = verifier.verifyWake(evidence, address.wakeKeyword, phrase, ids, audio,
            requireSpectrum = false)
        if (!evidence.decisionAccepted)
            rejectedWake(generation, epoch, address.displayName, level, personalVoiceStatus)
        postIfOpen { onDiagnostics(commandDiagnostics()) }
        if (evidence.decisionAccepted && idleCandidateCurrent(epoch, generation)) wake(address.displayName, level, generation, epoch,
            engine = if (completeUtterance) "wake_native_retry" else "wake_native",
            words = if (completeUtterance) enrolledWakeWords else phrase,
            check = personalVoiceStatus, audio = audio.takeIf { completeUtterance })
        // A measured mismatch must not be rescued by surrounding conversation.
        return evidence.compared && !evidence.decisionAccepted
    }

    private fun idleCandidateCurrent(epoch: Long, generation: Long): Boolean = synchronized(windowLock) {
        !closed.get() && !paused.get() && !wakeQueued.get() && commandUntil == 0L &&
            windowGeneration == generation && microphoneRouteRevision == epoch &&
            commandTurn.canWake(SystemClock.elapsedRealtime()) && ControlOwnership.snapshot.lease == null
    }

    private class SpeechBatch(val secondary: FloatArray?, val nativeGroup: String?,
                              var enhanced: WakeEnhancementWindow.Clip?)

    /** Run only in the idle wake path. A speculative dip never opens a command
     * window, resets the recognizer or grants a wake. Keep Binder calls off PCM. */
    private fun checkSpeakerWake(samples: ShortArray, count: Int, now: Long): Boolean {
        val gate = speakerGate ?: return false
        val hint = speakerSpeechHint
        speakerSpeechHint = RecordingSpeechActivity.UNAVAILABLE
        if (!microphone.selectedSpeakerPlaying || ControlOwnership.snapshot.lease != null) {
            gate.reset()
            return false
        }
        if (!gate.observe(samples, count, hint, now)) return false
        val epoch = microphoneRouteRevision
        val generation = synchronized(windowLock) { windowGeneration }
        postIfOpen {
            if (SystemClock.elapsedRealtime() - now in 0L..250L && !resetRequested.get() &&
                microphone.selectedSpeakerPlaying && idleCandidateCurrent(epoch, generation)) {
                // Observe the existing reduction only on a verified phone input.
                // This comparison has no authority to request or extend a dip.
                val dipObserver = if (microphone.signatureRoute == VoiceSignatureRoute.PHONE)
                    wakeLog.comparison?.dips else null
                speakerPlayback?.lower(dipObserver)
                if (wakeLog.enabled) lastSpeakerDipAt = SystemClock.elapsedRealtime()
            }
        }
        return true
    }

    /** Voice activity is a scheduling hint, never evidence of identity or distance. */
    private fun observePersonalWakeSpeech(samples: ShortArray, count: Int, now: Long,
                                          other: ShortArray?, lag: Int, nativeGroup: String?,
                                          nativeLevel: Double?,
                                          speakerRejected: Boolean, foregroundOnset: Boolean): SpeechBatch? {
        val route = microphone.signatureRoute
        val enhance = enhancementWindow != null && route == VoiceSignatureRoute.PHONE
        if (personalVoice == null && !enhance) return null
        if (route != cachedWakeRoute) {
            cachedWakeRoute = route
            val profile = personalVoice?.profile(route)
            val saved = VoiceWakeAddress.entries.filter {
                VoiceSignatureLearnedCommands.savedWakeIds(profile, it.wakeKeyword).isNotEmpty()
            }
            hasWakeEnrollment = saved.isNotEmpty()
            savedWakeStatus = if (personalVoice == null) "" else
                "Saved wakes · ${route?.displayName ?: "unknown mic"} · " +
                    saved.joinToString { it.displayName }.ifBlank { "none available" } +
                    (if (wakeOptions.requiresEnrolledWake) " · saved wakes only" else "")
            personalWakeSpeech.reset()
            enrolledWakeLevel = null
            enrolledWakeWords = null
            primarySpeech.reset()
            otherSpeech.reset()
            enhancementWindow?.reset()
            personalWakeVad?.accept(samples, 0, eligible = false)
            otherWakeVad?.accept(samples, 0, eligible = false)
        }
        if (!hasWakeEnrollment && !enhance) {
            wakeSpeechStatus = "Stage 1 · native keywords · no saved wake for this microphone"
            return null
        }
        if (!personalWakeVadAttempted) {
            personalWakeVadAttempted = true
            personalWakeVad = runCatching { HandsFreeSpeechActivityDetector(appContext) }.getOrNull()
        }
        val detector = personalWakeVad
        if (detector == null) {
            wakeSpeechStatus = "Stage 1 · speech activity unavailable · native keywords remain active"
            return null
        }
        val activity = primarySpeech.classify(detector, samples, count)
        if (microphone.selectedSpeakerPlaying && !speakerRejected) speakerSpeechHint = activity
        val enrolledGroup = nativeGroup?.takeIf { group ->
            VoiceSignatureLearnedCommands.savedWakeIds(personalVoice?.profile(route), group).isNotEmpty()
        }
        if (enrolledGroup != null) {
            enrolledWakeLevel = nativeLevel
            if (wakeLog.enabled) enrolledWakeWords = this.detector?.lastMatchedText
        }
        val candidate = if (hasWakeEnrollment)
            personalWakeSpeech.accept(samples, count, activity, now, enrolledGroup, speakerRejected) else null
        val enhanced = if (enhance) {
            if (other != null && !otherWakeVadAttempted) {
                otherWakeVadAttempted = true
                otherWakeVad = runCatching { HandsFreeSpeechActivityDetector(appContext) }.getOrNull()
            }
            val second = other?.let { pcm -> otherWakeVad?.let { otherSpeech.classify(it, pcm, count) } }
            enhancementWindow?.accept(samples, other, count, lag, activity, now, second,
                earlyChecks = wakeOptions.highSensitivity && hasWakeEnrollment, enrolledHit = enrolledGroup,
                speakerPlaying = microphone.selectedSpeakerPlaying && !speakerRejected,
                foregroundOnset = foregroundOnset)
        } else null
        val state = if (hasWakeEnrollment) personalWakeSpeech.detail else
            "Phone wake · exact phrases only for text recovery · save Hey Notes to check your voice"
        wakeSpeechStatus = "Stage 1B · $state · ${detector.diagnostic}"
        return if (candidate == null && enhanced == null) null
            else SpeechBatch(candidate, personalWakeSpeech.endpointWakeGroup, enhanced)
    }

    private fun tryEnhancedWake(clip: WakeEnhancementWindow.Clip, capturedAt: Long) {
        val worker = checkNotNull(enhancement)
        // Freeze before queuing. Later audio can already belong to another
        // person or another part of the audiobook when this result returns.
        val preWakeFloor = wakeHistory?.floorDbfs()
        val source = sourceMonitor?.anchor(sourceStream)
        val epoch = microphoneRouteRevision
        val generation = synchronized(windowLock) { windowGeneration }
        worker.submit(clip, capturedAt, eligible = {
            !resetRequested.get() && idleCandidateCurrent(epoch, generation)
        }) { status, address, timing, level, sample ->
            // Worker results are drained on the next verified phone PCM frame.
            if (microphone.signatureRoute == VoiceSignatureRoute.PHONE) {
                enhancementStatus = status
                if (address != null) {
                    personalVoiceStatus = "Enhanced wake matched · ${address.displayName}"
                    wake(address.displayName, level, generation, epoch, engine = "wake_enhanced",
                        words = sample?.words, check = sample?.check, audio = sample?.audio, capturedAt = capturedAt,
                        preWakeFloor = preWakeFloor)
                }
                if (timing != null) source?.compare(timing, keyword = true)
            }
        }
    }

    /** Stage 2 on a bounded speech endpoint when the primary grammar missed.
     * Decode first; no speaker embedding or spectrum FFT for ordinary talk.
     * The novel path is deliberately restricted to plausible full wake words. */
    private fun checkSecondaryPersonalWake(audio: FloatArray, decoded: String? = null,
                                           startedAt: Long = SystemClock.elapsedRealtime(),
                                           decodedTiming: TimedWakeWords? = null,
                                           preWakeFloor: Double? = wakeHistory?.floorDbfs()) {
        val verifier = personalVoice ?: return
        val route = microphone.signatureRoute
        val epoch = microphoneRouteRevision
        val generation = synchronized(windowLock) { windowGeneration }
        val profile = verifier.profile(route) ?: return
        if (!idleCandidateCurrent(epoch, generation)) return
        fun current() = idleCandidateCurrent(epoch, generation) &&
            SystemClock.elapsedRealtime() - startedAt < 15_000L
        if (decoded == null && enhancement != null && route == VoiceSignatureRoute.PHONE) {
            val source = sourceMonitor?.anchor(sourceStream)
            enhancement.decodeOriginal(audio, startedAt, eligible = {
                !resetRequested.get() && current()
            }) { original, words, timing ->
                if (microphone.signatureRoute == route) {
                    checkSecondaryPersonalWake(original, words, startedAt, timing, preWakeFloor)
                    source?.compare(timing, keyword = false)
                }
            }
            return
        }
        var timing = decodedTiming
        val text = decoded ?: commandRecognizer?.let { recognizer ->
            runCatching {
                recognizer.reset()
                val pcm = ShortArray(audio.size) { (audio[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort() }
                try {
                    recognizer.accept(pcm, pcm.size)
                    recognizer.finish().trim().also {
                        if (sourceMonitor != null || endpointMeter != null) timing = recognizer.finalWords(pcm.size)
                        sourceMonitor?.anchor(sourceStream)?.compare(timing, keyword = false)
                    }
                } finally { pcm.fill(0) }
            }.getOrElse { error ->
                disableLocalRecognizer(error)
                ""
            }
        }.orEmpty()
        wakeCandidateWords = "Secondary candidate: ${text.ifBlank { "(no words decoded)" }}"
        val candidate = VoiceSignatureLearnedCommands.fallbackWake(profile, VoiceSignatureTextEngine.LOCAL, text)
        if (candidate == null || !current()) {
            // Only a previously confirmed Scrib-specific alias is sufficient
            // to justify another decoder here. Its local text is a hint, not
            // authority; the actual Scrib result must independently resolve.
            val hint = VoiceSignatureLearnedCommands.resolveWake(profile, VoiceSignatureTextEngine.SCRIB, text)
            val group = hint.group
            if (current() && group != null && !hint.conflict && hint.phraseIds.isNotEmpty()) {
                val evidence = verifier.evidence(route, audio)
                personalVoiceStatus = verifier.verifyWake(evidence, group, text, hint.phraseIds, audio,
                    requireSpectrum = true)
                if (evidence.decisionAccepted) {
                    checkSecondaryScrib(audio, profile, group, epoch, generation, startedAt, timing, text, preWakeFloor)
                    return
                }
            } else {
                personalVoiceStatus = "Stage 2 · words did not match a single saved wake"
            }
            postIfOpen { onDiagnostics(commandDiagnostics()) }
            return
        }
        val evidence = verifier.evidence(route, audio)
        personalVoiceStatus = verifier.verifyWake(evidence, candidate.group, text, candidate.phraseIds, audio,
            requireSpectrum = candidate.novel)
        postIfOpen { onDiagnostics(commandDiagnostics()) }
        val address = VoiceWakeAddress.entries.firstOrNull { it.wakeKeyword == candidate.group }
        if (evidence.decisionAccepted && address != null && current())
            wake(address.displayName, endpointMeter?.measureOriginal(audio, timing), generation, epoch,
                engine = "wake_local", words = text, check = personalVoiceStatus, audio = audio, capturedAt = startedAt,
                preWakeFloor = preWakeFloor)
    }

    /** Candidate already passed neural + spectral checks on the reader.
     * A real, bounded Scrib result must independently confirm the same group. */
    private fun checkSecondaryScrib(audio: FloatArray, profile: com.praveen.ridernotes.voice.VoiceSignatureProfile,
                                    group: String, epoch: Long, generation: Long, startedAt: Long,
                                    timing: TimedWakeWords?, localHint: String, preWakeFloor: Double?) {
        fun current() = idleCandidateCurrent(epoch, generation) &&
            SystemClock.elapsedRealtime() - startedAt < 15_000L
        if (!current() || !wakeProbePending.compareAndSet(false, true)) return
        val copy = audio.copyOf()
        val reviewAudio = if (wakeLog.enabled) audio.copyOf() else null
        val speakerFloor = measuredSpeakerFloor()
        val level = endpointMeter?.measureOriginal(audio, timing)
        val wakeInput = microphone.signatureRoute
        val voiceCheck = personalVoiceStatus
        main.post {
            if (!current()) {
                copy.fill(0f)
                reviewAudio?.fill(0f)
                wakeProbePending.set(false)
            } else {
                personalWakeLogAudio = reviewAudio
                lateinit var probe: ScribCommandProbe
                probe = ScribCommandProbe(appContext) { words ->
                    if (personalWakeProbe !== probe || words == "Scrib: decoding…") return@ScribCommandProbe
                    val captured = personalWakeLogAudio
                    personalWakeLogAudio = null
                    cancelPersonalWakeProbe()
                    try {
                        if (!current()) return@ScribCommandProbe
                        val candidate = if (isDecodedScribText(words))
                            VoiceSignatureLearnedCommands.fallbackWake(profile, VoiceSignatureTextEngine.SCRIB, words) else null
                        val matched = candidate?.group == group
                        if (!current()) return@ScribCommandProbe
                        wakeCandidateWords = "Secondary Scrib candidate: $words"
                        personalVoiceStatus = voiceCheck + if (matched) " · Scrib confirmed same wake" else " · Scrib rejected wake"
                        onDiagnostics(commandDiagnostics())
                        val address = VoiceWakeAddress.entries.firstOrNull { it.wakeKeyword == group }
                        if (matched && address != null && current()) wake(address.displayName, level, generation, epoch,
                            speakerFloor, wakeInput, engine = "wake_scrib", words = words, check = personalVoiceStatus,
                            audio = captured, localHint = localHint, capturedAt = startedAt, preWakeFloor = preWakeFloor)
                    } finally { captured?.fill(0f) }
                }
                personalWakeProbe = probe
                personalVoiceStatus = "$voiceCheck · verifying learned Scrib alias"
                onDiagnostics(commandDiagnostics())
                try { probe.submit(copy) } catch (_: Exception) {
                    if (personalWakeProbe === probe) {
                        cancelPersonalWakeProbe()
                        if (current()) {
                            personalVoiceStatus = "$voiceCheck · Scrib unavailable"
                            onDiagnostics(commandDiagnostics())
                        }
                    }
                } finally { copy.fill(0f) }
            }
        }
    }

    private fun cancelPersonalWakeProbe() {
        personalWakeLogAudio?.fill(0f)
        personalWakeLogAudio = null
        val probe = personalWakeProbe ?: return
        personalWakeProbe = null
        probe.close()
        wakeProbePending.set(false)
    }

    private fun playWakeCue(generation: Long) {
        if (!isCurrentWindow(generation)) return
        wakeAcknowledgement.play(
            isCurrent = { isCurrentWindow(generation) && commandAfter == Long.MAX_VALUE },
            routeEpoch = { microphoneRouteRevision },
            speakerPlayback = speakerWake,
            onStatus = { details ->
                if (isCurrentWindow(generation)) {
                    wakeCueStatus = details
                    onWakeStatus("Wake detected · playing acknowledgement; wait for the full beep.")
                    onDiagnostics(commandDiagnostics())
                }
            },
            onResult = { played, details ->
                if (speakerWake && isCurrentWindow(generation)) speakerPlayback?.restore()
                if (played && isCurrentWindow(generation)) openCommandWindow(generation, details, 0L)
                else failPendingWake(generation, details)
            }
        )
    }

    /** No beep, no command. Keep ownership for the existing suspension/rearm path. */
    private fun failPendingWake(generation: Long, details: String): Boolean {
        val lease = synchronized(windowLock) {
            val current = windowLease
            if (windowGeneration != generation || commandUntil == 0L || directBackWindow ||
                commandAfter != Long.MAX_VALUE || closed.get() || paused.get() ||
                current == null || !ControlOwnership.isCurrent(current)) return false
            paused.set(true)
            current
        }
        wakeCueStatus = "Wake acknowledgement unavailable · $details"
        scribText = "No command window opened"
        if (!endWindow(releaseLease = false, expectedGeneration = generation)) return false
        loggedTurn.event?.add("wakeCue" to wakeCueStatus, "audioFocus" to wakeFocusStatus)
        finishLog(lease, "cue_failed")
        onDiagnostics(commandDiagnostics())
        onCommandWindowExpired(lease)
        return true
    }

    private fun cancelWakeCueAudio() = wakeAcknowledgement.cancel()

    /** Called on the PCM thread: retain the spoken prefix before posting any UI work. */
    private fun beginInlineBack(phrase: String, level: Double?) {
        val now = SystemClock.elapsedRealtime()
        val hit = if (wakeLog.enabled) WakeHit(phrase, "inline_back", phrase, null,
            level, measuredSpeakerFloor(), null, null, wakeHistory?.floorDbfs(),
            input = microphone.signatureRoute, path = microphone.capturePath) else null
        val generation = beginWindow(true, now, now + 18000L, hit) ?: return
        loggedTurn.event?.add("wakeCue" to "Inline Back without a chime")
        postIfOpen {
            speakerPlayback?.restore()
            if (isCurrentWindow(generation)) cancelPersonalWakeProbe()
        }
        if (!inlineBackAudio.begin()) {
            postIfOpen { finishCommand(generation, null) }
            return
        }
        // No acknowledgement beep or reset here: Back 20 may still be being spoken.
        lastWakePhrase = phrase
        lastWakeAt = SystemClock.elapsedRealtime()
        wakeFocusStatus = ""
        wakeCueStatus = "Inline Back shortcut · retaining complete phrase"
        scribText = "Finishing Back phrase"
        postIfOpen {
            if (!isCurrentWindow(generation)) return@postIfOpen
            onWakeDetected(phrase)
            if (!isCurrentWindow(generation)) return@postIfOpen
            requestFocus(focus)
            onWakeStatus("$phrase detected · finishing the command.")
            scheduleWindowExpiry(generation)
        }
    }

    private fun clearCommandReadout() {
        lastCommandCapture = ""
        localWords = "Waiting for this command"
        localStatus = "Awaiting final audio"
        lastScribWords = "None this attempt"
        googleStatus = googleStandby
    }

    private fun openCommandWindow(generation: Long, cue: String, delayMs: Long) {
        if (!isCurrentWindow(generation)) return
        synchronized(windowLock) {
            if (!isCurrentWindow(generation) || commandAfter != Long.MAX_VALUE) return
            val lease = windowLease ?: return
            val after = SystemClock.elapsedRealtime() + delayMs
            val deadline = commandTurn.openAfterWake(lease, after)
            if (deadline <= after) return
            wakeCueStatus = cue
            // The full cue text can include a headset product name. Keep the
            // completion proof and timing without the user-defined device name.
            loggedTurn.event?.let { event ->
                microphone.capturePath?.let { event.add(*it.fields("command")) }
            }
            loggedTurn.event?.add("wakeCue" to wakeCueProof(cue),
                "audioFocus" to wakeFocusStatus,
                "commandInput" to microphone.signatureRoute?.name,
                "commandWindowMs" to (deadline - after),
                "cueAndSetupMs" to lastWakeAt?.let { after - it })
            lastCommandCapture = "${microphone.signatureRoute?.displayName ?: "Input pending"} · Waiting for speech"
            commandUntil = deadline
            resetRequested.set(true)
            // Publish the admission boundary last, after decoder reset was requested.
            commandAfter = after
        }
        // A player can restart when the cue ends. Check the original item
        // immediately, then continue the same rate-limited watch. No delay
        // is added to microphone admission or to the four-second deadline.
        speakerWatch?.let { watch ->
            main.removeCallbacks(watch)
            watch.run()
        }
        scribText = "Wake detected · say command"
        onWakeStatus("Wake detected · say “Record” or another command within 4 seconds.")
        onDiagnostics(commandDiagnostics())
        if (isCurrentWindow(generation)) scheduleWindowExpiry(generation)
    }

    private fun endWindow(releaseLease: Boolean = true, expectedGeneration: Long? = null): Boolean {
        val lease = synchronized(windowLock) {
            if (expectedGeneration != null && windowGeneration != expectedGeneration) return false
            val previous = windowLease
            windowGeneration++
            audioPreparationGeneration++
            windowLease = null
            commandUntil = 0L
            commandAfter = 0L
            submitted = false
            directBackWindow = false
            if (releaseLease) {
                awaitingRewindDuration = false
                speakerTurnLease = null
                commandPlaybackTarget = null
                commandVolumeTarget = null
                wakeSpeakerFloorDbfs = null
            }
            previous
        }
        speakerWatch?.let(main::removeCallbacks)
        speakerWatch = null
        speakerPlayback?.restore()
        cancelWakeCueAudio()
        cancelPersonalWakeProbe()
        scribProbe?.close()
        scribProbe = null
        if (googleProbe != null) googleStatus = "Google on-device · window closed"
        googleProbe?.close()
        googleProbe = null
        resetRequested.set(true)
        expiry?.let(main::removeCallbacks)
        expiry = null
        val releaseFocus = heldFocus
        heldFocus = null
        speakerWake = false
        microphone.releaseCommandInput(if (releaseFocus != null) ({
            main.post {
                // A new turn may own a different request by the time the microphone returns.
                if (heldFocus !== releaseFocus) runCatching { manager.abandonAudioFocusRequest(releaseFocus) }
            }
        }) else null)
        if (releaseLease) finishLog(lease, "cancelled")
        if (releaseLease && lease != null) {
            commandTurn.cancel(lease)
            cancelTurnExpiry()
            ControlOwnership.release(lease)
        }
        return true
    }

    private fun captureCommand(samples: ShortArray, count: Int) {
        if (submitted) return
        val afterCue = SystemClock.elapsedRealtime() >= commandAfter
        // Prepare the model while the cue is playing, without feeding any of
        // its samples. A shared reader resets it before each mode change.
        if (!personalWakeVadAttempted) {
            personalWakeVadAttempted = true
            personalWakeVad = runCatching { HandsFreeSpeechActivityDetector(appContext) }.getOrNull()
        }
        if (!afterCue || resetRequested.get() || paused.get() || closed.get()) return
        val answerLease = synchronized(windowLock) { windowLease }
        fun noteAnswer() {
            answerLease?.let { commandTurn.noteRewindAnswer(it, SystemClock.elapsedRealtime()) }
        }

        val wave = FloatArray(count) { samples[it] / 32768f }
        commandAudio.append(wave)
        val rms = sqrt(wave.sumOf { (it * it).toDouble() } / count)
        // Preserve the conservative Back-answer silence rule: audible but
        // rejected sound is not positive evidence of a silent response.
        if (rms >= 0.006) noteAnswer()

        val floor = wakeSpeakerFloorDbfs.takeIf { microphone.speakerPlaybackActive }
        val levels = commandSoundLevels(wakeOptions.minimumCommandDbfs.toDouble(), floor)
        val first = commandBoundary.observe(samples, count, levels) { frame ->
            personalWakeVad?.commandFrameProbability(frame)
        }
        if (awaitingRewindDuration && commandBoundary.answerEnergy) noteAnswer()
        if (speechStart < 0) {
            commandLevelStatus = "Waiting for qualified speech · configured ${wakeOptions.minimumCommandDbfs} dBFS · " +
                "effective ${levels.admissionDbfs.toInt()} dBFS" +
                (floor?.let { " · speaker residual floor ${it.toInt()} dBFS" } ?: "")
            if (first == null) {
                if (SystemClock.elapsedRealtime() - lastDiagnosticAt >= 500L)
                    describeCapture("Waiting for speech", levels.admissionDbfs)
                return
            }
            // The gate counts real sample duration, not callback count. Replay
            // the bounded pre-roll once so quiet initial syllables are retained.
            speechStart = (first - 3200L).coerceAtLeast(0L)
            admittedCommandDbfs = levels.admissionDbfs
            noteAnswer()
            commandLevelStatus = "Command admitted · ${if (commandBoundary.speechSupported) "Silero speech" else "level rise"} · threshold ${levels.admissionDbfs.toInt()} dBFS"
            commandRecognizer?.let { recognizer ->
                runCatching {
                    recognizer.reset()
                    val prefix = commandAudio.since(speechStart)
                    val pcm = ShortArray(prefix.size) { (prefix[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort() }
                    recognizer.accept(pcm, pcm.size)
                    localWords = provisionalCommandWords(recognizer.transcript)
                }.onFailure(::disableLocalRecognizer)
            }
        } else {
            // After admission, use the whole audio stream, not a per-frame
            // hard mute. Local and Scrib receive the same admitted utterance.
            commandRecognizer?.let { recognizer ->
                runCatching {
                    recognizer.accept(samples, count)
                    localWords = provisionalCommandWords(recognizer.transcript)
                    if (recognizer.transcript.isNotBlank()) noteAnswer()
                }.onFailure(::disableLocalRecognizer)
            }
        }
        val normal = commandUtteranceDecision(commandAudio.sampleCount - speechStart, commandBoundary.quietSamples)
        val stopReady = normal == CommandUtteranceDecision.KeepListening &&
            commandBoundary.stopReady(commandRecognizer?.transcript, awaitingRewindDuration)
        when (if (stopReady) CommandUtteranceDecision.Complete else normal) {
            CommandUtteranceDecision.Complete -> {
                val stage = when {
                    stopReady -> "Stop break · final check"
                    commandBoundary.endedOverBackground -> "Complete · foreground dropped for 700 ms"
                    else -> "Complete"
                }
                describeCapture(stage, admittedCommandDbfs ?: levels.admissionDbfs, complete = true)
                submitAudio(commandAudio.since(speechStart), directBack = false)
            }
            CommandUtteranceDecision.TooLong -> {
                localWords = "Discarded · no final text"
                localStatus = "No speech break · command not sent"
                commandLevelStatus = "Command rejected · no 500 ms speech break before the capture limit"
                describeCapture("No speech break", admittedCommandDbfs ?: levels.admissionDbfs)
                rejectIncompleteCommand(directBack = false)
            }
            CommandUtteranceDecision.KeepListening -> if (wakeLog.enabled &&
                SystemClock.elapsedRealtime() - lastDiagnosticAt >= 500L) {
                describeCapture("Listening", admittedCommandDbfs ?: levels.admissionDbfs)
            }
        }
    }

    // Keep the command mic and its own levels visible after routing returns
    // to the phone mic. The idle RMS describes a different point in time.
    private fun describeCapture(stage: String, threshold: Double, complete: Boolean = false) {
        val peak = commandBoundary.loudestDbfs ?: return
        val event = synchronized(windowLock) {
            if (loggedTurn.event != null) loggedTurn.captureReadout(complete) ?: return
            else null
        }
        val probability = commandBoundary.maxSpeech?.let {
            java.lang.String.format(java.util.Locale.ROOT, "%.2f", it)
        } ?: "unavailable"
        val state = when {
            peak <= -119.0 -> "No signal · check mic or mute"
            peak < threshold -> "Below minimum level"
            speechStart >= 0 -> "$stage · ${(commandAudio.sampleCount - speechStart) / 16} ms"
            else -> stage
        }
        val route = microphone.signatureRoute?.displayName ?: "Unknown microphone"
        lastCommandCapture = "$route · $state · loudest frame ${peak.toInt()} dBFS · " +
            "gate ${threshold.toInt()} dBFS · peak speech probability $probability"
        event?.add("commandPeakDbfs" to peak, "commandGateDbfs" to threshold,
            "commandCapture" to state, "commandInput" to microphone.signatureRoute?.name,
            "maxSpeechProbability" to commandBoundary.maxSpeech,
            "commandSpeechSupported" to commandBoundary.speechSupported)
    }

    private var detector: ChitChatWakePcm? = null
    private var commandRecognizer: CommandWindowPcm? = null

    /** Called only by the microphone reader, which also owns native initialization/release. */
    private fun disableLocalRecognizer(error: Throwable) {
        localStatus = "Local command recognizer unavailable: ${error.javaClass.simpleName} · Scrib fallback enabled"
        runCatching { commandRecognizer?.close() }
        commandRecognizer = null
    }

    private val microphone: HandsFreeMicrophone = HandsFreeMicrophone(
        context,
        onPcm = { pcm, size -> accept(pcm, size) },
        onStereoWake = if (enhancement == null || !wakeOptions.beamforming) null else { left, right, size, lag ->
            accept(left, size, right, lag)
        },
        echoCancelled = wakeOptions.echoCancelled,
        preferBluetoothWake = preferBluetoothWake,
        pocketBluetoothAddress = pocketBluetoothAddress,
        onRoute = { label ->
            microphoneRouteRevision++
            microphoneLabel = label
            resetRequested.set(true)
            val interrupted = synchronized(windowLock) {
                missed?.reset()
                // Acquiring the command mic is intentional and happens before
                // the cue. Do not spend or invalidate its answer window here.
                if (commandUntil != 0L && !directBackWindow && commandAfter == Long.MAX_VALUE) null
                else {
                    val generation = ++windowGeneration
                    val lease = windowLease
                    if (commandUntil != 0L && lease != null) {
                        // A second route update can supersede an interruption
                        // already queued on main; the newest one must finish it.
                        paused.set(true)
                        generation to lease
                    } else null
                }
            }
            postIfOpen {
                if (!speakerWake) speakerPlayback?.restore()
                cancelPersonalWakeProbe()
                // Audio from different routes must not be joined into one command.
                if (interrupted != null && endWindow(releaseLease = false, expectedGeneration = interrupted.first)) {
                    localWords = "Discarded · input changed"
                    lastCommandCapture = "Interrupted · microphone route changed before the decision"
                    loggedTurn.event?.add("commandDecision" to lastCommandCapture)
                    finishLog(interrupted.second, "interrupted")
                    if (ControlOwnership.isCurrent(interrupted.second)) onCommandWindowExpired(interrupted.second)
                }
                onDiagnostics(label + " · route changed")
            }
        },
        onReady = {
            detector = ChitChatWakePcm(context, wakeOptions.threshold, retainMatchAudio = personalVoice != null)
            commandRecognizer = runCatching { CommandWindowPcm(context) }
                .onFailure(::disableLocalRecognizer).getOrNull()
            if (commandRecognizer != null) localStatus = "Local command recognizer ready"
            postIfOpen(onReady)
        },
        onFailure = { message -> postIfOpen { onFailure(message) } },
        onClosed = {
            synchronized(windowLock) { missed?.reset() }
            wakeLog.resetAudio()
            wakeLog.comparison?.close()
            wakeHistory?.reset()
            main.post { endWindow() }
            sourceMonitor?.reset(sourceStream)
            inlineBackAudio.close()
            runCatching { personalWakeVad?.close() }
            runCatching { otherWakeVad?.close() }
            personalWakeSpeech.reset()
            enrolledWakeLevel = null
            enrolledWakeWords = null
            enhancementWindow?.reset()
            enhancement?.close()
            runCatching { personalVoice?.close() }
            runCatching { detector?.close() }
            runCatching { commandRecognizer?.close() }
            commandRecognizer = null
            main.post(onClosed)
        }
    )

    fun start() = microphone.start()

    fun pauseForAnnouncement(): Boolean {
        val changed = paused.compareAndSet(false, true)
        if (changed) {
            val generation = synchronized(windowLock) {
                missed?.reset()
                ++windowGeneration
            }
            // Service callers are already on main. For an off-main caller, bind
            // cleanup to this generation so it cannot erase a newly resumed wake.
            if (Looper.myLooper() == Looper.getMainLooper()) endWindow(expectedGeneration = generation)
            else main.post { endWindow(expectedGeneration = generation) }
        }
        return changed
    }

    /** Shares admission with inline Back, so an idle-only suspension cannot steal its lease. */
    fun pauseForEnvironmentIfIdle(): Boolean = synchronized(windowLock) {
        if (closed.get() || ControlOwnership.snapshot.lease != null || commandUntil != 0L || windowLease != null) {
            return@synchronized false
        }
        paused.set(true)
        missed?.reset()
        windowGeneration++
        audioPreparationGeneration++
        main.post {
            speakerPlayback?.restore()
            cancelPersonalWakeProbe()
        }
        true
    }

    fun continueListening() {
        val generation = synchronized(windowLock) {
            // The PCM thread can admit inline Back. Recheck ownership under the
            // same lock so a duplicate resume cannot erase its newly opened turn.
            if (closed.get() || ControlOwnership.snapshot.lease != null) return
            if (paused.get() && Looper.myLooper() == Looper.getMainLooper()) endWindow()
            cancelTurnExpiry()
            awaitingRewindDuration = false
            missed?.reset()
            resetRequested.set(true)
            paused.set(true)
            ++audioPreparationGeneration
        }
        microphone.releaseCommandInput {
            postIfOpen {
                synchronized(windowLock) {
                    if (audioPreparationGeneration != generation || commandUntil != 0L ||
                        ControlOwnership.snapshot.lease != null) return@postIfOpen
                    commandTurn.resumeWake(SystemClock.elapsedRealtime())
                    resetRequested.set(true)
                    paused.set(false)
                }
                if (commandTurn.cooldownRemaining(SystemClock.elapsedRealtime()) > 0L) {
                    onWakeStatus("Wake-up suspended · wake listening resumes in 5 seconds.")
                }
            }
        }
    }

    /** Wait for this capture's idle input. Pocket Bluetooth remains active until close(). */
    fun releaseCommandAudio(onReleased: () -> Unit) {
        synchronized(windowLock) { audioPreparationGeneration++ }
        microphone.releaseCommandInput { main.post(onReleased) }
    }

    /** The rewind question gets a fresh bounded route, without renewing the wake turn. */
    fun preparePromptAudio(prompt: HandsFreeCommandTurn.Prompt, onReady: () -> Unit): Boolean {
        val audioGeneration = synchronized(windowLock) {
            if (!commandTurn.isCurrentPrompt(prompt) || !canPreparePrompt(prompt.lease)) return false
            ++audioPreparationGeneration
        }
        fun current(): Boolean = synchronized(windowLock) {
            audioPreparationGeneration == audioGeneration && commandTurn.isCurrentPrompt(prompt) &&
                canPreparePrompt(prompt.lease) &&
                SystemClock.elapsedRealtime() < (commandTurn.current()?.deadlineMs ?: 0L)
        }
        // endWindow(false) requested the idle input. Observe that return before
        // acquiring again so an old callback cannot complete a newer prompt.
        microphone.releaseCommandInput {
            postIfOpen {
                if (!current()) return@postIfOpen
                microphone.requestCommandInput {
                    postIfOpen {
                        if (current()) onReady()
                    }
                }
            }
        }
        return true
    }

    private fun canPreparePrompt(lease: ControlLease): Boolean = canRetryHandsFreeCommand(
        ControlOwnership.snapshot, lease,
        capturePaused = paused.get(), captureClosed = closed.get(),
        windowActive = windowLease != null || commandUntil != 0L
    )

    fun prepareRewindDuration(lease: ControlLease): HandsFreeCommandTurn.Prompt? = synchronized(windowLock) {
        if (!canPreparePrompt(lease)) null else commandTurn.prepareRewindDuration(lease, SystemClock.elapsedRealtime())
    }

    fun isCurrentPrompt(prompt: HandsFreeCommandTurn.Prompt): Boolean =
        !closed.get() && commandTurn.isCurrentPrompt(prompt)

    fun playbackTargetFor(lease: ControlLease): MediaControlGateway.VoicePlaybackTarget? =
        synchronized(windowLock) {
            commandPlaybackTarget?.takeIf { it.first == lease && ControlOwnership.isCurrent(lease) }?.second
        }

    fun speakerTargetFor(lease: ControlLease): MediaControlGateway.VoicePlaybackTarget? =
        if (speakerTurnLease == lease && !preferBluetoothWake) playbackTargetFor(lease) else null

    fun volumeTargetFor(lease: ControlLease): MediaControlGateway.VoicePlaybackTarget? =
        synchronized(windowLock) {
            commandVolumeTarget?.takeIf { it.first == lease && ControlOwnership.isCurrent(lease) }?.second
        }

    /** Timeout callbacks retain the input lease; claim a silent default at most once. */
    fun takeSilentRewindOnTimeout(lease: ControlLease): VoiceCommand.Rewind? = synchronized(windowLock) {
        if (!canPreparePrompt(lease)) return@synchronized null
        commandTurn.takeSilentRewind(lease, SystemClock.elapsedRealtime())?.also {
            loggedTurn.event?.add("rewindDefaultSeconds" to it.seconds, "commandSource" to "Silent Back default")
            finishLog(lease, "command", it)
            cancelTurnExpiry()
        }
    }

    /** Claim once, before the service releases input and resumes wake listening. */
    fun suspendTurn(lease: ControlLease): Boolean {
        if (!commandTurn.suspend(lease)) return false
        finishLog(lease, "no_command")
        cancelTurnExpiry()
        return true
    }

    /** A one-use cue token keeps an old callback from reopening or releasing a newer step. */
    fun resumeAfterPrompt(prompt: HandsFreeCommandTurn.Prompt): HandsFreeCommandTurn.Resume {
        if (Looper.myLooper() != Looper.getMainLooper()) return HandsFreeCommandTurn.Resume.Stale
        val lease = prompt.lease
        var admission: HandsFreeCommandTurn.Resume = HandsFreeCommandTurn.Resume.Stale
        val generation = synchronized(windowLock) {
            if (!commandTurn.isCurrentPrompt(prompt) || !canPreparePrompt(lease)) return@synchronized null
            val after = SystemClock.elapsedRealtime() + 80L
            val result = commandTurn.resume(prompt, after)
            admission = result
            if (result !is HandsFreeCommandTurn.Resume.Ready) return@synchronized null
            windowGeneration++
            windowLease = lease
            directBackWindow = false
            awaitingRewindDuration = result.stage == HandsFreeCommandTurn.Stage.REWIND_DURATION
            loggedTurn.event?.add("rewindWindowMs" to (result.deadlineMs - after))
            clearCommandReadout()
            submitted = false
            commandAfter = after
            commandUntil = result.deadlineMs
            // Publish a fresh decoder/audio buffer before the reader is unpaused.
            resetRequested.set(true)
            paused.set(false)
            windowGeneration
        } ?: return admission
        // Back's amount window retains the original item and lease. The
        // previous watch ended before the prompt. Never pause a replacement.
        speakerWake = speakerTargetFor(lease) != null && wakeRoute.selectedSpeaker(requirePlayback = false)
        requestFocus(if (speakerWake) speakerFocus else focus)
        if (speakerWake) awaitSpeakerQuiet(generation, SpeakerMediaPause(SystemClock.elapsedRealtime()), afterPrompt = true)
        if (!isCurrentWindow(generation)) {
            val expired = synchronized(windowLock) {
                if (windowGeneration == generation && windowLease == lease &&
                    ControlOwnership.isCurrent(lease) && !closed.get() && !paused.get() &&
                    SystemClock.elapsedRealtime() >= commandUntil) {
                    // Audio focus can return after the remaining deadline. Keep
                    // the turn reserved for the same single suspension path.
                    paused.set(true)
                    endWindow(releaseLease = false, expectedGeneration = generation)
                    true
                } else false
            }
            if (expired) return HandsFreeCommandTurn.Resume.Expired
            endWindow(expectedGeneration = generation)
            return HandsFreeCommandTurn.Resume.Stale
        }
        scribText = "Back amount ready · say a number without another wake phrase"
        onWakeStatus("Say 10, 20, 30, 40, 50 or 60 · no wake phrase needed.")
        onDiagnostics(commandDiagnostics())
        if (isCurrentWindow(generation)) scheduleWindowExpiry(generation)
        return admission
    }

    fun ownsLease(lease: ControlLease): Boolean = synchronized(windowLock) {
        windowLease == lease && ControlOwnership.isCurrent(lease)
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            synchronized(windowLock) { missed?.reset() }
            finishLog(null, "cancelled")
            commandTurn.current()?.let { commandTurn.cancel(it.lease) }
            cancelTurnExpiry()
            if (Looper.myLooper() == Looper.getMainLooper()) {
                speakerPlayback?.restore()
                cancelWakeCueAudio()
                cancelPersonalWakeProbe()
            } else main.post {
                speakerPlayback?.restore()
                cancelWakeCueAudio()
                cancelPersonalWakeProbe()
            }
            microphone.close()
        }
    }

    private fun accept(samples: ShortArray, count: Int, other: ShortArray? = null, lag: Int = 0) {
        if (closed.get() || paused.get()) return
        val active = detector ?: return
        if (resetRequested.getAndSet(false)) {
            synchronized(windowLock) { missed?.reset() }
            sourceMonitor?.reset(sourceStream)
            sourceStream = Any()
            active.reset()
            liveMeter?.reset()
            wakeLog.resetAudio()
            wakeHistory?.reset()
            lastSpeakerDipAt = null
            commandRecognizer?.let { recognizer -> runCatching { recognizer.reset() }.onFailure(::disableLocalRecognizer) }
            commandAudio.clear()
            commandBoundary.reset()
            admittedCommandDbfs = null
            speakerNoiseFloor.reset()
            speakerGate?.reset()
            speakerSpeechHint = RecordingSpeechActivity.UNAVAILABLE
            commandLevelStatus = "Command level gate waiting · ${wakeOptions.minimumCommandDbfs} dBFS configured"
            inlineBackAudio.reset()
            enhancement?.discardQueued()
            enhancementWindow?.reset()
            personalWakeSpeech.reset()
            enrolledWakeLevel = null
            enrolledWakeWords = null
            primarySpeech.reset()
            otherSpeech.reset()
            personalWakeVad?.accept(samples, 0, eligible = false)
            otherWakeVad?.accept(samples, 0, eligible = false)
            speechStart = -1L
            energy = 0.0
            sampleCount = 0L
            peak = 0
            sessionPeak = 0
        }
        val beforeEnergy = energy
        for (i in 0 until count) {
            val value = samples[i].toInt()
            energy += value.toDouble() * value
            peak = maxOf(peak, kotlin.math.abs(value))
        }
        sampleCount += count
        sessionPeak = maxOf(sessionPeak, peak)
        // Report the scores after inference, not before the latest audio chunk.
        when {
            directBackWindow -> {
                if (!submitted) when (val result = inlineBackAudio.accept(samples, count)) {
                    is InlineBackCommandCapture.Result.Audio -> submitAudio(result.samples, directBack = true)
                    InlineBackCommandCapture.Result.TooLong -> rejectIncompleteCommand(directBack = true)
                    null -> Unit
                }
            }
            commandUntil != 0L -> captureCommand(samples, count)
            else -> {
                val now = SystemClock.elapsedRealtime()
                missed?.let { history ->
                    synchronized(windowLock) {
                        history.observe(missedScope(now), samples, count, now,
                            microphone.signatureRoute?.name ?: "OTHER", microphone.selectedSpeakerPlaying)
                    }
                }
                if (commandTurn.canWake(now) && !wakeQueued.get()) {
                    // Read the actual microphone before any keyword, enrollment or speech
                    // model work. The previous speech hint may speed up a dip but is optional.
                    val foregroundOnset = checkSpeakerWake(samples, count, now)
                    if (microphone.speakerPlaybackActive) speakerNoiseFloor.observe(samples, count)
                    else speakerNoiseFloor.reset()
                    if (cooldownObserved) {
                        cooldownObserved = false
                        postIfOpen { if (!paused.get() && commandUntil == 0L)
                            onWakeStatus("Waiting for Chit-Chat Notes, Tik-Tik Notes, Panda Notes, Hey Notes or Rider Notes.") }
                    }
                    inlineBackAudio.accept(samples, count)
                    if (microphone.signatureRoute == VoiceSignatureRoute.PHONE)
                        sourceMonitor?.append(sourceStream, samples, other, count, lag, personalVoice != null)
                    liveMeter?.observe(samples, count)
                    if (wakeHistory != null && count > 0) {
                        wakeHistory.observe(sqrt((energy - beforeEnergy) / count) / 32768.0, count)
                        wakeLog.observe(samples, count, microphone.signatureRoute)
                        wakeLog.comparison?.observe(samples, other, count, lag, microphone.signatureRoute)
                    }
                    val matched = active.accept(samples, count)
                    val keyword = active.lastMatchedKeyword
                    val nativeGroup = keyword?.takeIf { matched && VoiceWakeAddress.isWakeKeyword(it) }
                        ?.let { VoiceWakeAddress.fromKeyword(it)?.wakeKeyword }
                    var speakerRejected = false
                    val level = if (matched) liveMeter?.finish(active.lastTimedWords) else null
                    if (matched) {
                        val phrase = active.lastMatchedText?.takeIf { it.isNotBlank() }
                            ?: VoiceWakeAddress.displayForKeyword(keyword) ?: "Wake phrase"
                        if (VoiceWakeAddress.isBackKeyword(keyword)) {
                            if (!wakeOptions.requiresEnrolledWake) beginInlineBack(phrase, level)
                        }
                        else if (personalVoice == null) wake(phrase, level,
                            reference = VoiceWakeAddress.fromKeyword(keyword)?.displayName)
                        else speakerRejected = checkNativePersonalWake(keyword, phrase, active.lastMatchedAudio, level)
                        if (nativeGroup != null)
                            sourceMonitor?.anchor(sourceStream)?.compare(active.lastTimedWords, keyword = true)
                    }
                    // Stop on the first accepted wake, even if other speech
                    // continues. Do not start a new endpoint or consume further
                    // wake PCM while the cue is being admitted on main.
                    if (wakeQueued.get() || commandUntil != 0L || paused.get()) {
                        enhancement?.discardQueued()
                        return
                    }
                    val batch = observePersonalWakeSpeech(samples, count, now, other, lag, nativeGroup, level,
                        speakerRejected, foregroundOnset && !speakerRejected)
                    try {
                        // Honor a verified keyword before spending time on
                        // transcription of a possibly unrelated conversation.
                        enhancement?.drain()
                        val clip = batch?.enhanced
                        if (batch != null && clip != null && !wakeQueued.get() && commandUntil == 0L) {
                            tryEnhancedWake(clip, now)
                            batch.enhanced = null // Worker owns the audio now.
                        }
                        if (batch?.secondary != null && !wakeQueued.get() && commandUntil == 0L) {
                            // A native hit belongs only to its own VAD endpoint. Keep
                            // the known phrase even if token timestamps were unusable.
                            val group = batch.nativeGroup
                            if (group == null) checkSecondaryPersonalWake(batch.secondary)
                            else checkNativePersonalWake(group, VoiceWakeAddress.displayForKeyword(group) ?: group,
                                batch.secondary, enrolledWakeLevel, completeUtterance = true)
                        }
                    } finally {
                        batch?.secondary?.fill(0f)
                        batch?.enhanced?.clear()
                    }
                } else if (commandTurn.cooldownRemaining(now) > 0L) {
                    // Neither the normal wake nor inline Back receives cooldown
                    // audio. The first re-armed stream therefore starts fresh.
                    cooldownObserved = true
                }
            }
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastDiagnosticAt >= 500L && sampleCount > 0) {
            val rms = sqrt(energy / sampleCount.toDouble()) / 32768.0
            val db = (20 * log10(rms.coerceAtLeast(0.000001))).toInt()
            val info = "$microphoneLabel\nRMS $db dBFS · PCM peak $peak / 32768 · session peak $sessionPeak\n" +
                "Local keyword spotter · decoded frames: ${active.decodedFrames} · threshold: ${active.threshold}\n" +
                "Mode: ${when {
                    commandTurn.cooldownRemaining(now) > 0L -> "Wake cooldown · ${(commandTurn.cooldownRemaining(now) + 999L) / 1000L}s"
                    directBackWindow -> "Inline Back phrase"
                    commandUntil == 0L -> "Waiting for wake phrase / Back shortcut"
                    commandAfter == Long.MAX_VALUE -> "Wake acknowledgement pending · commands blocked"
                    else -> "Command window"
                }}\n" +
                commandDiagnostics()
            postIfOpen { if (!paused.get()) onDiagnostics(info) }
            lastDiagnosticAt = now
            energy = 0.0
            sampleCount = 0L
            peak = 0
        }
    }

    private fun postIfOpen(action: () -> Unit) {
        main.post { if (!closed.get()) action() }
    }

    private fun commandDiagnostics(): String {
        val age = lastWakeAt?.let { " · ${(SystemClock.elapsedRealtime() - it) / 1000}s ago" }.orEmpty()
        return "Last accepted wake · $lastWakePhrase$age\nLast wake cue · $wakeCueStatus\n" +
            (speakerWakeLevel?.let { "${it.detail}\n" } ?: "") +
            (if (wakeFocusStatus.isEmpty()) "" else "$wakeFocusStatus\n") +
            (if (lastCommandCapture.isEmpty()) "" else "Post-cue capture · $lastCommandCapture\n") +
            (wakeLog.comparison?.let { it.diagnostic + "\n" } ?: "") +
            (if (savedWakeStatus.isEmpty()) "" else "$savedWakeStatus\n") +
            (speakerPlayback?.let {
                val status = if (microphone.selectedSpeakerPlaying) "listening for a sound rise"
                    else "no confirmed phone-speaker playback"
                "Speaker dip · $status\n" + it.detail.takeIf { s -> s.isNotEmpty() }?.let { s -> "$s\n" }.orEmpty()
            } ?: "Speaker dip · off or headset wake\n") +
            (if (enhancementStatus.isEmpty()) "" else "$enhancementStatus\n") +
            "$commandLevelStatus\n$wakeSpeechStatus\n$wakeCandidateWords\n$personalVoiceStatus\nLocal words: $localWords\n$localStatus\n$googleStatus\nLast Scrib words: $lastScribWords\nScrib fallback: $scribText"
    }

}

/** One event for the whole turn. Mutations are serialized by the capture's
 * window lock. Readers see the same event across all Back/decoder attempts. */
internal class WakeLogTurn<T : Any> {
    private var owner: ControlLease? = null
    @Volatile var event: T? = null
        private set

    private var hasSubmission = false

    /** Once a clip reaches a decoder, subsequent waiting/silence belongs to
     * another attempt. Only a new completed clip may replace its readings. */
    fun captureReadout(complete: Boolean): T? {
        if (complete) hasSubmission = true
        else if (hasSubmission) return null
        return event
    }

    fun start(lease: ControlLease, next: T): T? {
        hasSubmission = false
        val orphan = event
        owner = lease
        event = next
        return orphan
    }

    fun take(lease: ControlLease?): T? {
        if (lease != null && lease != owner) return null
        owner = null
        return event.also { event = null }
    }
}

/** Approved wake cue fields precede the device's editable product name. */
internal fun wakeCueProof(details: String): String =
    details.split(" · ", limit = 3).take(2).joinToString(" · ")

/** A stale cue completion cannot release a newer internal-audio lease. Used only on main. */
internal class HandsFreeCueAudioActivity(private val onChanged: (Boolean) -> Unit) {
    private var latestGeneration = Long.MIN_VALUE
    private var activeGeneration: Long? = null

    fun begin(generation: Long): Boolean {
        if (generation <= latestGeneration) return false
        cancel()
        latestGeneration = generation
        activeGeneration = generation
        onChanged(true)
        return true
    }

    fun complete(generation: Long): Boolean {
        if (activeGeneration != generation) return false
        activeGeneration = null
        onChanged(false)
        return true
    }

    fun cancel() { activeGeneration?.let(::complete) }
}

/** Probe status/errors must not overwrite the last words the recognizer actually returned. */
internal fun isDecodedScribText(text: String): Boolean = text.isNotBlank() &&
    text !in setOf("(No speech decoded)", "Scrib disconnected", "Scrib binding ended", "Scrib service unavailable", "Scrib timed out") &&
    !text.startsWith("Scrib:") && !text.startsWith("Scrib error:") && !text.startsWith("Scrib busy with saved notes") &&
    !text.startsWith("Enable Scrib") && !text.startsWith("Cannot connect to Scrib")

internal enum class CommandUtteranceDecision { KeepListening, Complete, TooLong }

internal fun provisionalCommandWords(text: String): String =
    if (text.isBlank()) "Listening" else "Partial · $text · awaiting final check"

/** A time cap is a refusal, never an endpoint that can cut Back 20 into default Back. */
internal fun commandUtteranceDecision(utteranceSamples: Long, quietSamples: Int): CommandUtteranceDecision = when {
    quietSamples >= 8_000 -> CommandUtteranceDecision.Complete
    utteranceSamples >= 48_000 -> CommandUtteranceDecision.TooLong
    else -> CommandUtteranceDecision.KeepListening
}
