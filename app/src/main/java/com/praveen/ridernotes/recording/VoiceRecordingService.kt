package com.praveen.ridernotes.recording

import com.praveen.ridernotes.common.DeviceStorage

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.media.ToneGenerator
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
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class VoiceRecordingService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val stopHandler = Handler(Looper.getMainLooper())
    private var recorder: MediaRecorder? = null
    private var voiceRecorder: VoicePcmRecorder? = null
    private var voiceStopDetector: VoiceStopDetector? = null
    private var outputFile: File? = null
    private var recordingStarted = false
    private var pauseRetryDeadlineElapsedMs = 0L
    private var recordingInputLabel = "Phone microphone"
    private var recordingWakeLock: PowerManager.WakeLock? = null
    private var communicationRouteRequested = false
    private var recorderStage = "not started"
    private var stopping = false
    private lateinit var announcement: RecordingAnnouncement
    private var startTone: ToneGenerator? = null
    private var stopTone: ToneGenerator? = null
    private var voiceWarningTone: ToneGenerator? = null
    private var warningBeepCount = 0
    private var autoStopAtElapsedMs = 0L
    private var deferResumeUntilCallEnds = false
    private var stopCompletionStarted = false
    private var topicOnly = false
    private var voiceControlled = false
    private var assistantVoiceSessionId: String? = null
    private var completedAssistantVoiceSessionId: String? = null
    private var recordingFlowRequestedAtElapsedMs = 0L

    private val beginAfterBeep = Runnable {
        releaseStartTone()
        beginRecording()
    }
    private val warningBeep = Runnable { playNextWarningBeep() }
    private val voiceWarning = Runnable { playVoiceRecordingWarning() }
    private val releaseVoiceWarning = Runnable { releaseVoiceWarningTone() }
    private val deadlineWatchdog = object : Runnable {
        override fun run() {
            if (!recordingStarted || stopping || autoStopAtElapsedMs <= 0L) return
            val remaining = autoStopAtElapsedMs - SystemClock.elapsedRealtime()
            when {
                remaining <= 0L -> stopAndSave("40-second auto-stop")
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
    private val callSafetyCheck = object : Runnable {
        override fun run() {
            if (!recordingStarted || stopping) return
            if (DeviceStorage.recordingMustStop(filesDir)) {
                stopAndSave("low device storage")
                return
            }
            val audio = getSystemService(AudioManager::class.java)
            if (audio.mode == AudioManager.MODE_IN_CALL ||
                audio.mode == AudioManager.MODE_RINGTONE
            ) {
                stopAndSave("incoming cellular call", deferMediaResume = true)
            } else {
                handler.postDelayed(this, CALL_SAFETY_CHECK_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        announcement = RecordingAnnouncement(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                val sinceStart = SystemClock.elapsedRealtime() -
                    recordingFlowRequestedAtElapsedMs
                if (RecordingController.shouldIgnoreStartupStop(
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
                    stopAndSave("remote press")
                }
            }
            ACTION_STOP_FOR_CALL ->
                stopAndSave("incoming app call", deferMediaResume = true)
            ACTION_START -> startRecordingFlow(
                topic = intent.getBooleanExtra(EXTRA_TOPIC_ONLY, false),
                useVoiceControl = intent.getBooleanExtra(EXTRA_VOICE_CONTROLLED, false),
                assistantSessionId = intent.getStringExtra(EXTRA_ASSISTANT_VOICE_SESSION_ID)
            )
            ACTION_EXTEND -> extendRecording()
            ACTION_HOLD_AUTO_STOP -> holdAutoStopForGesture()
        }
        return START_NOT_STICKY
    }

    private fun startRecordingFlow(topic: Boolean, useVoiceControl: Boolean, assistantSessionId: String?) {
        if (recordingFlowRequestedAtElapsedMs != 0L || stopping) return
        topicOnly = topic
        voiceControlled = useVoiceControl && !topic
        assistantVoiceSessionId = assistantSessionId?.takeIf { voiceControlled && it.isNotBlank() }
        recordingFlowRequestedAtElapsedMs = SystemClock.elapsedRealtime()
        acquireRecordingWakeLock()
        try {
            startForeground(NOTIFICATION_ID, buildNotification("Preparing microphone…"))
        } catch (error: RuntimeException) {
            failRecordingStart("Recording could not start: ${error.javaClass.simpleName}")
            return
        }
        if (voiceControlled) {
            voiceStopDetector = runCatching { VoiceStopDetector(this) }.getOrElse { error ->
                val message = "Offline voice stop could not start. Use Rider Record for a standard note."
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                failRecordingStart("$message ${error.javaClass.simpleName}")
                return
            }
        }
        val cue = when {
            topicOnly -> RecordingAnnouncement.Cue.TOPIC
            MediaControlGateway.currentVoiceNoteContext()?.isStandalone == false ->
                RecordingAnnouncement.Cue.MEDIA
            else -> RecordingAnnouncement.Cue.INDIVIDUAL
        }
        if (cue == RecordingAnnouncement.Cue.INDIVIDUAL) {
            announcement.play(cue, ::playStartBeepAndSchedule, ::failIndividualAnnouncement)
        } else {
            announcement.play(cue, ::playStartBeepAndSchedule)
        }
    }

    private fun failIndividualAnnouncement() {
        val message = "Start announcement couldn't play. Tap Record again."
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        failRecordingStart(message)
    }

    private fun beginRecording() {
        if (PhoneBattery.rejectRecording(this) || PhoneStorageFeedback.rejectRecording(this)) {
            failRecordingStart()
            return
        }
        if (!topicOnly && !MediaControlGateway.ensureVoiceNoteMediaPaused(this)) {
            val now = SystemClock.elapsedRealtime()
            if (pauseRetryDeadlineElapsedMs == 0L) {
                pauseRetryDeadlineElapsedMs = now + MEDIA_PAUSE_WAIT_MS
            }
            val remaining = pauseRetryDeadlineElapsedMs - now
            if (remaining > 0) {
                updateNotification("Waiting for media to pause…")
                handler.postDelayed(beginAfterBeep, minOf(PAUSE_RETRY_MS, remaining))
                return
            }

            failRecordingStart("Recording cancelled because the media app did not pause")
            return
        }

        try {
            recorderStage = "create output file"
            val folder = File(filesDir, "voice_notes").apply { mkdirs() }
            val timestampPattern = if (voiceControlled) "yyyy-MM-dd_HH-mm-ss-SSS" else "yyyy-MM-dd_HH-mm-ss"
            val timestamp = SimpleDateFormat(timestampPattern, Locale.US).format(Date())
            val mediaContext = if (topicOnly) null else MediaControlGateway.currentVoiceNoteContext()
            val sourceName = if (mediaContext?.isStandalone == false) {
                safeFilePart(mediaContext.appName ?: "Media")
            } else {
                "Standalone"
            }
            val extension = if (voiceControlled) "wav" else "m4a"
            val file = File(folder, "RiderNote_${sourceName}_${timestamp}.$extension")
            outputFile = file

            if (voiceControlled) startVoiceRecorder(file) else startMediaRecorder(file)
            recordingStarted = true
            RecordingController.markMicrophoneStarted()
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
                if (voiceControlled) "Recording voice note · say “Stop recording notes” to save"
                else "Recording voice note…"
            )
            ButtonEventStore.record(
                ButtonEvent.recordingResult(
                    "Recording started using $recordingInputLabel " +
                        "(${SystemClock.elapsedRealtime() - recordingFlowRequestedAtElapsedMs} ms from service start)",
                    true
                )
            )
            when {
                voiceControlled -> handler.postDelayed(voiceWarning, MAX_RECORDING_MS - WARNING_WINDOW_MS)
                !topicOnly -> scheduleRecordingDeadline()
            }
            handler.post(callSafetyCheck)
        } catch (error: Exception) {
            if (DeviceStorage.isFull(error) || DeviceStorage.recordingMustStop(filesDir)) {
                PhoneStorageFeedback.show(this, recording = true)
            }
            failRecordingStart(
                "Recording failed at $recorderStage: ${error.javaClass.simpleName}: ${error.message?.take(160)}",
                mediaResumeDelayMs = RESUME_DELAY_MS
            )
        }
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

    private fun startVoiceRecorder(file: File) {
        val bluetoothInput = prepareBluetoothInput()
        val detector = checkNotNull(voiceStopDetector)
        val detectorFinished = AtomicBoolean(false)
        val pcmRecorder = VoicePcmRecorder(
            file = file,
            preferredDevice = bluetoothInput,
            onPcm = { samples, count ->
                if (!detectorFinished.get()) {
                    runCatching { detector.accept(samples, count) }
                        .onSuccess { matched ->
                            if (matched && detectorFinished.compareAndSet(false, true)) {
                                handler.post {
                                    if (recordingStarted && !stopping) stopAndSave("voice command")
                                }
                            }
                        }.onFailure {
                            if (detectorFinished.compareAndSet(false, true)) {
                                runCatching { detector.close() }
                                handler.post {
                                    if (recordingStarted && !stopping) {
                                        reportVoiceStopUnavailable()
                                        updateNotification("Recording voice note · tap Stop and save")
                                    }
                                }
                            }
                        }
                }
            },
            onFailure = { message ->
                handler.post {
                    if (recordingStarted && !stopping) {
                        ButtonEventStore.record(ButtonEvent.recordingResult(message, false))
                        stopAndSave(if (message == "low device storage") message else "voice capture error")
                    }
                }
            }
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
        runCatching { voiceRecorder?.release() }
        voiceRecorder = null
        runCatching { voiceStopDetector?.close() }
        voiceStopDetector = null
        recorder?.release()
        recorder = null
    }

    private fun failRecordingStart(message: String? = null, mediaResumeDelayMs: Long = 0L) {
        stopping = true
        RecordingController.markFinishing(this)
        releaseCapture()
        outputFile?.delete()
        outputFile = null
        recordingStarted = false
        if (topicOnly) {
            TopicLibraryRepository.clearPendingRecordingGroup(this)
            RecordingController.topicRecordingStartedAtElapsedMs = null
            sendBroadcast(Intent(ACTION_TOPIC_RECORDING_FINISHED).setPackage(packageName))
        } else {
            MediaControlGateway.finishVoiceNote(this, delayMs = mediaResumeDelayMs)
        }
        message?.let { ButtonEventStore.record(ButtonEvent.recordingResult(it, false)) }
        releaseBluetoothRoute()
        completeStop()
    }

    private fun stopAndSave(reason: String, deferMediaResume: Boolean = false) {
        if (stopping) return
        stopping = true
        RecordingController.markFinishing(this)
        handler.removeCallbacks(beginAfterBeep)
        releaseStartTone()
        handler.removeCallbacks(callSafetyCheck)
        cancelRecordingDeadline()
        announcement.cancel()

        val file = outputFile
        var saved = false
        var size = 0L

        if (recordingStarted) {
            try {
                if (voiceControlled) voiceRecorder?.stop() else recorder?.stop()
                saved = file?.exists() == true && file.length() > (if (voiceControlled) WAV_HEADER_BYTES else 0L)
                size = file?.length() ?: 0L
            } catch (_: Exception) {
                file?.delete()
            }
        }

        releaseCapture()
        if (voiceControlled && !saved) file?.delete()
        recordingStarted = false
        outputFile = null
        val storageStopped = reason == "low device storage" || DeviceStorage.recordingMustStop(filesDir)
        val mediaContext = if (topicOnly) null else MediaControlGateway.currentVoiceNoteContext()
        var metadataSaved = false
        if (saved && file != null) {
            try {
                metadataSaved = saveMetadata(file, mediaContext)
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
                if (!storageStopped && !DeviceStorage.isFull(error)) throw error
                metadataSaved = false
                TopicLibraryRepository.clearPendingRecordingGroup(this)
                PhoneStorageFeedback.show(this, DeviceStorage.retry, recording = true)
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
        // Release the microphone route first, but resume media only after the
        // spoken completion announcement.
        releaseBluetoothRoute()
        if (storageStopped) {
            PhoneStorageFeedback.show(this, if (saved) DeviceStorage.recordingStopped else DeviceStorage.retry, recording = true)
            finishStopAfterAnnouncement()
        } else {
            val assistantSessionToClose = assistantVoiceSessionId?.takeIf {
                metadataSaved && !deferMediaResume && (reason == "voice command" || reason == "remote press")
            }
            playStopConfirmation(
                autoStopped = reason == "40-second auto-stop",
                assistantSessionToClose = assistantSessionToClose
            )
        }
    }

    private fun playStartBeepAndSchedule() {
        if (stopping || recorder != null || voiceRecorder != null || recordingStarted) return
        val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 100) }.getOrNull()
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
        val tone = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 100) }.getOrNull()
        if (tone != null) {
            voiceWarningTone = tone
            runCatching { tone.startTone(ToneGenerator.TONE_PROP_BEEP, WARNING_BEEP_MS) }
            handler.postDelayed(releaseVoiceWarning, WARNING_BEEP_MS + 50L)
        }
        ButtonEventStore.record(ButtonEvent.recordingResult("Voice note continues until stopped", true))
    }

    private fun releaseVoiceWarningTone() {
        voiceWarningTone?.release()
        voiceWarningTone = null
    }

    private fun cancelRecordingDeadline() {
        handler.removeCallbacks(deadlineWatchdog)
        handler.removeCallbacks(warningBeep)
        handler.removeCallbacks(voiceWarning)
        handler.removeCallbacks(releaseVoiceWarning)
        releaseVoiceWarningTone()
        warningBeepCount = 0
        autoStopAtElapsedMs = 0L
        RecordingController.isExtensionWindowOpen = false
    }

    private fun playNextWarningBeep() {
        if (!RecordingController.isExtensionWindowOpen ||
            !recordingStarted ||
            stopping ||
            warningBeepCount >= WARNING_BEEP_COUNT
        ) return

        warningBeepCount += 1
        ToneGenerator(AudioManager.STREAM_ALARM, 100).apply {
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

    private fun playStopConfirmation(autoStopped: Boolean, assistantSessionToClose: String?) {
        val count = if (autoStopped) 6 else 1
        // Keep the foreground service and wake lock alive until every beep
        // finishes, including when the screen is off.
        stopHandler.postDelayed({
            val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 100) }
                .getOrNull()
            if (tone == null) {
                ButtonEventStore.record(ButtonEvent.recordingResult("RECORDING_END_BEEP: tone unavailable", false))
                announceRecordEndedAndComplete(assistantSessionToClose)
                return@postDelayed
            }
            stopTone = tone
            repeat(count) { index ->
                stopHandler.postDelayed({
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
            stopHandler.postDelayed({
                releaseStopTone()
                announceRecordEndedAndComplete(assistantSessionToClose)
            }, (count - 1) * END_BEEP_STEP_MS + END_BEEP_MS + 100L)
        }, ROUTE_SETTLE_MS)
    }

    private fun releaseStopTone() {
        stopTone?.release()
        stopTone = null
    }

    private fun announceRecordEndedAndComplete(assistantSessionToClose: String?) {
        if (stopCompletionStarted) return
        stopCompletionStarted = true
        announcement.play(RecordingAnnouncement.Cue.ENDED) {
            if (assistantSessionToClose == null) {
                finishStopAfterAnnouncement()
            } else {
                announcement.playResource(R.raw.cue_voice_session_close) {
                    completedAssistantVoiceSessionId = assistantSessionToClose
                    finishStopAfterAnnouncement()
                }
            }
        }
    }

    private fun finishStopAfterAnnouncement() {
        if (!topicOnly) {
            MediaControlGateway.finishVoiceNote(
                this,
                delayMs = RESUME_DELAY_MS,
                deferForCall = deferResumeUntilCallEnds
            )
        }
        completeStop()
    }

    private fun completeStop() {
        releaseRecordingWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun saveMetadata(
        audioFile: File,
        mediaContext: MediaControlGateway.VoiceNoteMediaContext?
    ): Boolean =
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
            true
        } catch (error: Exception) {
            if (DeviceStorage.isFull(error)) {
                PhoneStorageFeedback.show(this, RecordingFeedback.audioSavedStorageWarning, recording = true)
            }
            ButtonEventStore.record(
                ButtonEvent.recordingResult(
                    "Audio saved, but metadata failed: ${error.javaClass.simpleName}",
                    false
                )
            )
            false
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
        if (communicationRouteRequested && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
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
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(
                android.R.drawable.ic_media_pause,
                "Stop and save",
                PendingIntent.getService(
                    this,
                    2002,
                    Intent(this, VoiceRecordingService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .apply {
                if (RecordingController.isExtensionWindowOpen) {
                    addAction(
                        android.R.drawable.ic_input_add,
                        "Extend 40 seconds",
                        PendingIntent.getService(
                            this@VoiceRecordingService,
                            2003,
                            Intent(this@VoiceRecordingService, VoiceRecordingService::class.java)
                                .setAction(ACTION_EXTEND),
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
        recordingStarted = false
        handler.removeCallbacks(beginAfterBeep)
        releaseStartTone()
        handler.removeCallbacks(callSafetyCheck)
        cancelRecordingDeadline()
        stopHandler.removeCallbacksAndMessages(null)
        releaseStopTone()
        announcement.cancel()
        releaseCapture()
        releaseBluetoothRoute()
        releaseRecordingWakeLock()
        if (!stopping && recordingFlowRequestedAtElapsedMs != 0L) {
            if (topicOnly) {
                TopicLibraryRepository.clearPendingRecordingGroup(this)
                sendBroadcast(Intent(ACTION_TOPIC_RECORDING_FINISHED).setPackage(packageName))
            } else {
                MediaControlGateway.finishVoiceNote(this)
            }
        }
        RecordingController.markStopped(this)
        completedAssistantVoiceSessionId?.let { sessionId ->
            sendBroadcast(
                Intent(ACTION_ASSISTANT_VOICE_SESSION_COMPLETED)
                    .setPackage(packageName)
                    .putExtra(EXTRA_ASSISTANT_VOICE_SESSION_ID, sessionId)
            )
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.praveen.ridernotes.action.START_RECORDING"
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
        private const val WAV_HEADER_BYTES = 44L
        private const val MAX_RECORDING_MS = 40_000L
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
    }
}
