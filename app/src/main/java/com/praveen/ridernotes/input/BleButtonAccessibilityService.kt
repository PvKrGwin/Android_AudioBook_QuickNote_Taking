package com.praveen.ridernotes.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.GradientDrawable
import android.graphics.PixelFormat
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.praveen.ridernotes.call.CallControlGateway
import com.praveen.ridernotes.media.MediaControlGateway
import com.praveen.ridernotes.recording.ControlLease
import com.praveen.ridernotes.recording.ControlOperation
import com.praveen.ridernotes.recording.ControlOwner
import com.praveen.ridernotes.recording.ControlOwnership
import com.praveen.ridernotes.recording.ControlPhase
import com.praveen.ridernotes.recording.HandsFreeAudioActivityMonitor
import com.praveen.ridernotes.recording.RecordingController
import com.praveen.ridernotes.recording.RiderRecordTileService

/**
 * Observes hardware keys globally and classifies Beauty-R1's usable camera
 * button as a single, double, triple or four-press gesture.
 */
class BleButtonAccessibilityService : AccessibilityService() {
    private val detector = RemotePressPatternDetector()
    private val handler = Handler(Looper.getMainLooper())
    private val screenTransitionChimes = ScreenTransitionChimes()

    private var lastDeviceId = -1
    private var lastDeviceName = "Beauty-R1"
    private var screenReceiverRegistered = false
    private var lastScreenOffBeepAt = 0L
    private var screenOffObserved = false
    private var lastScreenWakeAt = 0L
    private var warningPressCount = 0
    private var indicatorReceiverRegistered = false
    private var recordingIndicator: View? = null
    private var indicatorVisible = true
    private var serviceLease: ControlLease? = null
    private var gestureLease: ControlLease? = null
    private var warningLease: ControlLease? = null
    private var callGesturePending = false
    private var pendingRecordingStart: Runnable? = null
    private var pendingReservationRelease: Runnable? = null
    private var removeOwnershipListener: (() -> Unit)? = null
    private var destroyed = false
    private val buttonCallbackToken = Any()
    private val screenCallbackToken = Any()
    private val buttonTones = mutableMapOf<ToneGenerator, ControlLease>()
    private val screenTones = mutableSetOf<ToneGenerator>()
    private val toneAudioLeases = mutableMapOf<ToneGenerator, HandsFreeAudioActivityMonitor.AppAudioLease>()

    private val recordingStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == RiderRecordTileService.ACTION_RECORDING_STATE_CHANGED) {
                refreshRecordingIndicator()
            }
        }
    }

    private val blinkRecordingIndicator = object : Runnable {
        override fun run() {
            val indicator = recordingIndicator ?: return
            indicatorVisible = !indicatorVisible
            indicator.alpha = if (indicatorVisible) 1f else 0.2f
            handler.postDelayed(this, RECORDING_INDICATOR_BLINK_MS)
        }
    }

    private val warningSinglePress = Runnable {
        val lease = warningLease
        val shouldStop = warningPressCount == 1 &&
            lease != null && isCurrentButtonLease(lease) &&
            RecordingController.hasAcceptedRecording(lease)
        warningPressCount = 0
        warningLease = null
        if (shouldStop && lease != null) {
            val message = RecordingController.stopFromBluetooth(this, lease)
            ButtonEventStore.record(ButtonEvent.recordingResult(message, true))
        }
    }

    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOffObserved = true
                    if (screenCuesAllowed() && isConfiguredRemoteConnected()) playScreenOffTone()
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenOffObserved = false
                    lastScreenWakeAt = SystemClock.elapsedRealtime()
                    if (screenCuesAllowed() && isConfiguredRemoteConnected()) playScreenReadyTone()
                }
            }
        }
    }

    private val resolvePendingGesture = Runnable {
        val lease = gestureLease
        val forCall = callGesturePending
        detector.resolve(SystemClock.uptimeMillis())?.let { gesture ->
            finishGestureClassification()
            recordGesture(gesture, lease, forCall)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        }
        screenOffObserved = !(getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        registerScreenOnReceiver()
        registerRecordingIndicatorReceiver()
        refreshRecordingIndicator()
        if (screenCuesAllowed()) screenTransitionChimes.preload(this)
        removeOwnershipListener?.invoke()
        removeOwnershipListener = ControlOwnership.addListener {
            // Admission may originate on the PCM thread. Re-read the current
            // identity on main rather than applying an old posted snapshot.
            handler.post { if (!destroyed) reconcileOwnership() }
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        ButtonEventStore.record(ButtonEvent.from(event, route = "Accessibility service"))
        if (RemoteButtonConfig.isTraining(this)) return false
        if (!RemoteButtonConfig.matches(this, event)) return false

        // Consume both halves of a configured click, including ignored input,
        // so a suspended button loop does not change the phone volume instead.
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return true
        if (destroyed) return true

        // Calls remain a priority route. A call-only gesture must never turn
        // into a recording or media action if the call ends while it resolves.
        if (CallControlGateway.hasOngoingCall(this)) {
            if (!callGesturePending) {
                cancelPendingButtonWork(releaseReservation = true)
                callGesturePending = true
            }
            rememberDevice(event)
            collectGesturePress()
            return true
        }
        if (callGesturePending) finishGestureClassification()

        val state = ControlOwnership.snapshot
        val acceptedRecording = RecordingController.currentRecordingLease
            ?.takeIf { RecordingController.hasAcceptedRecording(it) }
        when (bluetoothInputAdmission(state, gestureLease, acceptedRecording)) {
            BluetoothInputAdmission.IGNORE -> {
                // Do not cancel our own accepted start or playback because of
                // another click. It is discarded, never queued for later.
                if (state.lease?.owner != ControlOwner.BLUETOOTH ||
                    state.phase == ControlPhase.FINISHING) {
                    cancelPendingButtonWork(releaseReservation = true)
                }
                recordIgnoredInput()
                return true
            }
            BluetoothInputAdmission.CONTROL_RECORDING -> {
                val lease = acceptedRecording ?: return true
                handleRecordingPress(event, lease)
                return true
            }
            BluetoothInputAdmission.ACQUIRE_INPUT -> {
                cancelPendingButtonWork(releaseReservation = true)
                val lease = ControlOwnership.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.INPUT)
                if (lease == null) {
                    reconcileOwnership()
                    recordIgnoredInput()
                    return true
                }
                serviceLease = lease
                gestureLease = lease
            }
            BluetoothInputAdmission.CONTINUE_INPUT -> Unit
        }

        val lease = gestureLease ?: return true
        if (!isCurrentButtonLease(lease)) {
            cancelPendingButtonWork(releaseReservation = true)
            return true
        }
        // The first DOWN has reserved ownership before any sound or timer.
        acknowledgeScreenOffPress(lease)
        rememberDevice(event)
        collectGesturePress()
        return true
    }

    private fun handleRecordingPress(event: KeyEvent, lease: ControlLease) {
        if (!isCurrentButtonLease(lease) || !RecordingController.hasAcceptedRecording(lease)) return
        finishGestureClassification()
        acknowledgeScreenOffPress(lease)
        rememberDevice(event)
        if (!RecordingController.isExtensionWindowOpen) {
            clearWarningPress()
            val message = RecordingController.stopFromBluetooth(this, lease)
            ButtonEventStore.record(ButtonEvent.recordingResult(message, true))
            return
        }

        // The second warning-window tap extends immediately. Both taps must
        // belong to this exact recording, including the delayed single Stop.
        if (warningLease != lease) clearWarningPress()
        RecordingController.holdAutoStopFromBluetooth(this, lease)
        if (warningPressCount == 0) {
            warningLease = lease
            warningPressCount = 1
            handler.removeCallbacks(warningSinglePress)
            handler.postDelayed(warningSinglePress, WARNING_DOUBLE_PRESS_MS)
        } else {
            clearWarningPress()
            val message = RecordingController.extendFromBluetooth(this, lease)
            ButtonEventStore.record(
                ButtonEvent.recordingResult(message, message.startsWith("Recording extended"))
            )
        }
    }

    private fun rememberDevice(event: KeyEvent) {
        lastDeviceId = event.deviceId
        lastDeviceName = event.device?.name ?: "Beauty-R1"
    }

    private fun collectGesturePress() {
        val lease = gestureLease
        val forCall = callGesturePending
        val receivedAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(resolvePendingGesture)
        val resolved = detector.onPress(receivedAt)
        if (resolved != null) {
            // onPress may resolve an expired window and start another one.
            // Discard that trailing press: it cannot outlive this transaction.
            finishGestureClassification()
            recordGesture(resolved, lease, forCall)
        } else {
            detector.resolutionDeadlineMillis()?.let { deadline ->
                handler.postAtTime(resolvePendingGesture, deadline)
            }
        }
    }

    private fun finishGestureClassification() {
        handler.removeCallbacks(resolvePendingGesture)
        detector.cancel()
        gestureLease = null
        callGesturePending = false
    }

    private fun recordGesture(
        gesture: RemotePressPatternDetector.Gesture,
        lease: ControlLease?,
        forCall: Boolean
    ) {
        if (!forCall && (lease == null || serviceLease != lease || !isCurrentButtonLease(lease))) {
            cancelPendingButtonWork(releaseReservation = true)
            return
        }
        if (forCall || CallControlGateway.hasOngoingCall(this)) {
            cancelPendingButtonWork(releaseReservation = true)
            val callResult = CallControlGateway.handleGesture(this, gesture)
            ButtonEventStore.record(
                ButtonEvent.mediaResult(
                    message = callResult?.message ?: "Call gesture discarded because the call ended",
                    successful = callResult?.successful ?: false
                )
            )
            return
        }
        if (lease == null) return
        ButtonEventStore.record(
            ButtonEvent.gesture(gesture = gesture, deviceId = lastDeviceId, deviceName = lastDeviceName)
        )

        val action = GestureActionConfig.actionFor(this, gesture)
        when (action) {
            GestureActionConfig.Action.RECORD_NOTE -> {
                if (!ControlOwnership.promote(lease, ControlOperation.RECORDING)) {
                    finishReservation(lease)
                    return
                }
                acknowledgeGesture(gesture, lease)
                // Keep the reservation through the acknowledgement. This named
                // callback is cancelled on interruption or an owner transition.
                val start = Runnable {
                    pendingRecordingStart = null
                    if (serviceLease != lease || !isCurrentButtonLease(lease)) return@Runnable
                    if (CallControlGateway.hasOngoingCall(this)) {
                        finishReservation(lease)
                        return@Runnable
                    }
                    val message = runCatching { RecordingController.startBluetooth(this, lease) }
                        .getOrElse { "Bluetooth recording start failed: ${it.javaClass.simpleName}" }
                    ButtonEventStore.record(
                        ButtonEvent.recordingResult(
                            message = message,
                            successful = RecordingController.hasAcceptedRecording(lease)
                        )
                    )
                    if (RecordingController.hasAcceptedRecording(lease)) {
                        // The controller now owns cleanup, including cloud-review
                        // deferral. Accessibility shutdown must not release it.
                        serviceLease = null
                    } else {
                        finishReservation(lease)
                    }
                }
                pendingRecordingStart = start
                handler.postAtTime(
                    start, buttonCallbackToken,
                    SystemClock.uptimeMillis() + gesturePressCount(gesture) * ACK_BEEP_INTERVAL_MS
                )
            }
            GestureActionConfig.Action.NONE -> {
                val acknowledgementMs = acknowledgeGesture(gesture, lease)
                releaseReservationAfter(lease, acknowledgementMs)
            }
            else -> {
                if (!ControlOwnership.promote(lease, ControlOperation.PLAYBACK) ||
                    !ControlOwnership.markActive(lease)) {
                    finishReservation(lease)
                    return
                }
                val acknowledgementMs = acknowledgeGesture(gesture, lease)
                try {
                    val result = when (action) {
                        GestureActionConfig.Action.PLAY_PAUSE -> MediaControlGateway.togglePlayPause(this, lease)
                        GestureActionConfig.Action.REWIND -> MediaControlGateway.rewindTenSeconds(this, lease)
                        GestureActionConfig.Action.FORWARD -> MediaControlGateway.forwardTenSeconds(this, lease)
                        else -> null
                    }
                    result?.let {
                        ButtonEventStore.record(ButtonEvent.mediaResult(message = it.message, successful = it.successful))
                    }
                } catch (error: RuntimeException) {
                    ButtonEventStore.record(
                        ButtonEvent.mediaResult(
                            message = "Bluetooth playback failed: ${error.javaClass.simpleName}", successful = false
                        )
                    )
                } finally {
                    releaseReservationAfter(lease, acknowledgementMs)
                }
            }
        }
    }

    private fun acknowledgeGesture(gesture: RemotePressPatternDetector.Gesture, lease: ControlLease): Long {
        val count = gesturePressCount(gesture)
        val tone = newButtonTone(lease, 90) ?: return 0L
        repeat(count) { index ->
            postButtonCallback(lease, index * ACK_BEEP_INTERVAL_MS) {
                startOwnedTone(tone, ToneGenerator.TONE_PROP_BEEP, 90, buttonCallbackToken) {
                    buttonTones[tone] == lease && isCurrentButtonLease(lease)
                }
            }
        }
        val duration = (count - 1) * ACK_BEEP_INTERVAL_MS + 180L
        handler.postAtTime({ releaseButtonTone(tone) }, buttonCallbackToken, SystemClock.uptimeMillis() + duration)
        return duration
    }

    private fun newButtonTone(lease: ControlLease, volume: Int): ToneGenerator? {
        if (!isCurrentButtonLease(lease)) return null
        return runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, volume) }.getOrNull()?.also {
            buttonTones[it] = lease
        }
    }

    private fun releaseButtonTone(tone: ToneGenerator) {
        if (buttonTones.remove(tone) != null) runCatching { tone.release() }
        toneAudioLeases.remove(tone)?.close()
    }

    private fun startOwnedTone(
        tone: ToneGenerator,
        toneType: Int,
        durationMs: Int,
        callbackToken: Any,
        canPlay: () -> Boolean
    ): Result<Boolean> {
        if (destroyed || !canPlay()) return Result.success(false)
        val windowMs = durationMs.toLong() + TONE_AUDIO_MARGIN_MS
        val activity = HandsFreeAudioActivityMonitor.beginAppMusicTone(windowMs)
        toneAudioLeases.remove(tone)?.close()
        // Monitor callbacks can terminate hands-free or change input ownership.
        // Recheck the originating reservation and this exact generator afterward.
        if (destroyed || !activity.isCurrent() || !canPlay()) {
            activity.close()
            return Result.success(false)
        }
        toneAudioLeases[tone] = activity
        val result = runCatching { tone.startTone(toneType, durationMs) }
        if (result.getOrDefault(false)) {
            handler.postAtTime({ finishToneAudio(tone, activity) }, callbackToken,
                SystemClock.uptimeMillis() + windowMs)
        } else finishToneAudio(tone, activity)
        return result
    }

    private fun finishToneAudio(tone: ToneGenerator, activity: HandsFreeAudioActivityMonitor.AppAudioLease) {
        if (toneAudioLeases[tone] !== activity) return
        toneAudioLeases.remove(tone)
        activity.close()
    }

    private fun postButtonCallback(lease: ControlLease, delayMs: Long, action: () -> Unit) {
        handler.postAtTime({
            if (!destroyed && isCurrentButtonLease(lease)) action()
        }, buttonCallbackToken, SystemClock.uptimeMillis() + delayMs)
    }

    private fun isCurrentButtonLease(lease: ControlLease): Boolean {
        val state = ControlOwnership.snapshot
        return lease.owner == ControlOwner.BLUETOOTH && state.lease == lease &&
            state.phase != ControlPhase.FINISHING
    }

    private fun releaseReservationAfter(lease: ControlLease, delayMs: Long) {
        val release = Runnable {
            if (serviceLease != lease) return@Runnable
            pendingReservationRelease = null
            finishReservation(lease)
        }
        pendingReservationRelease = release
        handler.postAtTime(release, buttonCallbackToken, SystemClock.uptimeMillis() + delayMs)
    }

    private fun finishReservation(lease: ControlLease) {
        if (serviceLease != lease) return
        serviceLease = null
        cancelPendingButtonWork(releaseReservation = false)
        if (!RecordingController.hasAcceptedRecording(lease)) ControlOwnership.release(lease)
    }

    private fun clearWarningPress() {
        handler.removeCallbacks(warningSinglePress)
        warningPressCount = 0
        warningLease = null
    }

    private fun cancelPendingButtonWork(releaseReservation: Boolean, preserveCallGesture: Boolean = false) {
        val lease = serviceLease
        serviceLease = null
        if (!preserveCallGesture || !callGesturePending) finishGestureClassification()
        clearWarningPress()
        pendingRecordingStart?.let(handler::removeCallbacks)
        pendingRecordingStart = null
        pendingReservationRelease?.let(handler::removeCallbacks)
        pendingReservationRelease = null
        handler.removeCallbacksAndMessages(buttonCallbackToken)
        buttonTones.keys.toList().forEach(::releaseButtonTone)
        if (releaseReservation && lease != null && !RecordingController.hasAcceptedRecording(lease)) {
            ControlOwnership.release(lease)
        }
    }

    private fun reconcileOwnership() {
        val state = ControlOwnership.snapshot
        val reservationInvalid = serviceLease?.let { !isCurrentButtonLease(it) } == true
        val foreignOrFinishing = state.lease?.owner?.let { it != ControlOwner.BLUETOOTH } == true ||
            state.phase == ControlPhase.FINISHING
        if (reservationInvalid || foreignOrFinishing) {
            cancelPendingButtonWork(releaseReservation = true, preserveCallGesture = true)
        }
        warningLease?.let { lease ->
            if (!isCurrentButtonLease(lease) || !RecordingController.hasAcceptedRecording(lease)) clearWarningPress()
        }
        // A recording may finish without a service-held reservation. Invalidate
        // its remaining button acknowledgements as well as classifier work.
        if (buttonTones.values.any { !isCurrentButtonLease(it) }) {
            handler.removeCallbacksAndMessages(buttonCallbackToken)
            buttonTones.keys.toList().forEach(::releaseButtonTone)
        }
        if (!screenCuesAllowed()) {
            cancelScreenCues()
        } else {
            screenTransitionChimes.preload(this)
        }
    }

    private fun recordIgnoredInput() {
        val state = ControlOwnership.snapshot
        ButtonEventStore.record(
            ButtonEvent.recordingResult(
                "Bluetooth input discarded: owner=${state.lease?.owner ?: "IDLE"}, phase=${state.phase}",
                false
            )
        )
    }

    private fun gesturePressCount(gesture: RemotePressPatternDetector.Gesture): Int =
        when (gesture) {
            RemotePressPatternDetector.Gesture.SINGLE -> 1
            RemotePressPatternDetector.Gesture.DOUBLE -> 2
            RemotePressPatternDetector.Gesture.TRIPLE -> 3
            RemotePressPatternDetector.Gesture.QUADRUPLE -> 4
        }

    private fun registerScreenOnReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenOnReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenOnReceiver, filter)
        }
        screenReceiverRegistered = true
    }

    private fun acknowledgeScreenOffPress(lease: ControlLease) {
        if (!isCurrentButtonLease(lease)) return
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        val now = SystemClock.elapsedRealtime()
        // Remote keys can wake the phone slightly before the accessibility callback.
        val screenWasOff = !power.isInteractive || screenOffObserved ||
            (lastScreenWakeAt > 0L && now - lastScreenWakeAt in 0L..350L)
        if (!screenWasOff || now - lastScreenOffBeepAt < 1200L) return

        lastScreenOffBeepAt = now
        val tone = newButtonTone(lease, 100) ?: return
        var firstStarted = false
        postButtonCallback(lease, 0L) {
            firstStarted = startOwnedTone(tone, ToneGenerator.TONE_PROP_BEEP, 160, buttonCallbackToken) {
                buttonTones[tone] == lease && isCurrentButtonLease(lease)
            }.getOrDefault(false)
        }
        postButtonCallback(lease, 320L) {
            val secondStarted = startOwnedTone(tone, ToneGenerator.TONE_PROP_BEEP, 160, buttonCallbackToken) {
                buttonTones[tone] == lease && isCurrentButtonLease(lease)
            }.getOrDefault(false)
            ButtonEventStore.record(
                ButtonEvent.recordingResult(
                    "SCREEN_OFF_BUTTON_BEEP: two short beeps requested (first=$firstStarted, second=$secondStarted)",
                    firstStarted && secondStarted
                )
            )
        }
        handler.postAtTime({ releaseButtonTone(tone) }, buttonCallbackToken, SystemClock.uptimeMillis() + 540L)
    }

    private fun screenCuesAllowed(): Boolean {
        val state = ControlOwnership.snapshot
        return !destroyed && state.phase != ControlPhase.FINISHING &&
            (state.lease == null || state.lease.owner == ControlOwner.BLUETOOTH)
    }

    private fun cancelScreenCues() {
        handler.removeCallbacksAndMessages(screenCallbackToken)
        screenTones.toList().forEach { tone ->
            screenTones.remove(tone)
            runCatching { tone.release() }
            toneAudioLeases.remove(tone)?.close()
        }
        // Releasing SoundPool stops any loaded cue already playing. It is
        // preloaded again when the button loop becomes available.
        screenTransitionChimes.release()
    }

    private fun isConfiguredRemoteConnected(): Boolean {
        val configuredName = RemoteButtonConfig.load(this).deviceName
        return InputDevice.getDeviceIds().any { id ->
            InputDevice.getDevice(id)?.let { device ->
                device.isEnabled &&
                    device.name.equals(configuredName, ignoreCase = true)
            } == true
        }
    }

    private fun registerRecordingIndicatorReceiver() {
        if (!indicatorReceiverRegistered) {
            val filter = IntentFilter(RiderRecordTileService.ACTION_RECORDING_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(recordingStateReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(recordingStateReceiver, filter)
            }
            indicatorReceiverRegistered = true
        }
    }

    private fun refreshRecordingIndicator() {
        if (RecordingController.isRecordingOrStarting) {
            showRecordingIndicator()
        } else {
            removeRecordingIndicator()
        }
    }

    private fun showRecordingIndicator() {
        if (recordingIndicator != null) return
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val indicator = View(this).apply {
            contentDescription = "Rider Notes recording"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFFF2020.toInt())
                setStroke(dp(2), 0xFFFFFFFF.toInt())
            }
        }
        val params = WindowManager.LayoutParams(
            dp(18), dp(18),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(14)
            y = dp(62)
        }
        runCatching { windowManager.addView(indicator, params) }.onSuccess {
            recordingIndicator = indicator
            indicatorVisible = true
            handler.removeCallbacks(blinkRecordingIndicator)
            handler.postDelayed(blinkRecordingIndicator, RECORDING_INDICATOR_BLINK_MS)
        }.onFailure { error ->
            ButtonEventStore.record(
                ButtonEvent.recordingResult(
                    "Recording indicator failed: ${error.javaClass.simpleName}: ${error.message}",
                    false
                )
            )
        }
    }

    private fun removeRecordingIndicator() {
        handler.removeCallbacks(blinkRecordingIndicator)
        val view = recordingIndicator ?: return
        recordingIndicator = null
        runCatching { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun playScreenReadyTone() {
        val admittedRevision = ControlOwnership.snapshot.revision
        if (screenTransitionChimes.play(screenOn = true) {
                screenCuesAllowed() && ControlOwnership.snapshot.revision == admittedRevision
            }) return
        if (!screenCuesAllowed() || ControlOwnership.snapshot.revision != admittedRevision) return
        playScreenTransitionTone(
            tones = intArrayOf(
                ToneGenerator.TONE_DTMF_1,
                ToneGenerator.TONE_DTMF_1,
                ToneGenerator.TONE_DTMF_5,
                ToneGenerator.TONE_DTMF_5,
                ToneGenerator.TONE_DTMF_9,
                ToneGenerator.TONE_DTMF_9
            ),
            volume = SCREEN_READY_VOLUME,
            failureLabel = "SCREEN_ON_ASCENDING_TONE"
        )
    }

    private fun playScreenOffTone() {
        val admittedRevision = ControlOwnership.snapshot.revision
        if (screenTransitionChimes.play(screenOn = false) {
                screenCuesAllowed() && ControlOwnership.snapshot.revision == admittedRevision
            }) return
        if (!screenCuesAllowed() || ControlOwnership.snapshot.revision != admittedRevision) return
        playScreenTransitionTone(
            tones = intArrayOf(
                ToneGenerator.TONE_DTMF_9,
                ToneGenerator.TONE_DTMF_9,
                ToneGenerator.TONE_DTMF_5,
                ToneGenerator.TONE_DTMF_5,
                ToneGenerator.TONE_DTMF_1,
                ToneGenerator.TONE_DTMF_1
            ),
            volume = SCREEN_OFF_VOLUME,
            failureLabel = "SCREEN_OFF_DESCENDING_TONE"
        )
    }

    private fun playScreenTransitionTone(
        tones: IntArray,
        volume: Int,
        failureLabel: String
    ) {
        if (!screenCuesAllowed()) return
        val admittedRevision = ControlOwnership.snapshot.revision
        val generator = runCatching {
            ToneGenerator(AudioManager.STREAM_MUSIC, volume)
        }.getOrElse { error ->
            ButtonEventStore.record(
                ButtonEvent.recordingResult(
                    "$failureLabel failed: ${error.javaClass.simpleName}", false
                )
            )
            return
        }
        screenTones.add(generator)
        tones.forEachIndexed { index, tone ->
            handler.postAtTime({
                // A cue that preceded an owner transition cannot restart after
                // that operation finishes; each note retains its admission.
                if (screenCuesAllowed() && ControlOwnership.snapshot.revision == admittedRevision) {
                    startOwnedTone(generator, tone, SCREEN_FALLBACK_NOTE_MS, screenCallbackToken) {
                        generator in screenTones && screenCuesAllowed() &&
                            ControlOwnership.snapshot.revision == admittedRevision
                    }
                        .onFailure { error ->
                            ButtonEventStore.record(
                                ButtonEvent.recordingResult(
                                    "$failureLabel failed: ${error.javaClass.simpleName}", false
                                )
                            )
                        }
                }
            }, screenCallbackToken, SystemClock.uptimeMillis() + index * SCREEN_FALLBACK_STEP_MS)
        }
        handler.postAtTime({
            if (screenTones.remove(generator)) runCatching { generator.release() }
            toneAudioLeases.remove(generator)?.close()
        }, screenCallbackToken, SystemClock.uptimeMillis() +
            tones.size * SCREEN_FALLBACK_STEP_MS + SCREEN_FALLBACK_RELEASE_MARGIN_MS)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        cancelPendingButtonWork(releaseReservation = true)
        cancelScreenCues()
        handler.removeCallbacks(blinkRecordingIndicator)
    }

    override fun onDestroy() {
        destroyed = true
        removeOwnershipListener?.invoke()
        removeOwnershipListener = null
        cancelPendingButtonWork(releaseReservation = true)
        cancelScreenCues()
        if (screenReceiverRegistered) {
            unregisterReceiver(screenOnReceiver)
            screenReceiverRegistered = false
        }
        screenTransitionChimes.release()
        removeRecordingIndicator()
        if (indicatorReceiverRegistered) {
            unregisterReceiver(recordingStateReceiver)
            indicatorReceiverRegistered = false
        }
        super.onDestroy()
    }

    companion object {
        private const val ACK_BEEP_INTERVAL_MS = 150L
        private const val TONE_AUDIO_MARGIN_MS = 75L
        private const val WARNING_DOUBLE_PRESS_MS = 800L
        private const val SCREEN_READY_VOLUME = 85
        private const val SCREEN_OFF_VOLUME = 90
        private const val SCREEN_FALLBACK_NOTE_MS = 125
        private const val SCREEN_FALLBACK_STEP_MS = 175L
        private const val SCREEN_FALLBACK_RELEASE_MARGIN_MS = 180L
        private const val RECORDING_INDICATOR_BLINK_MS = 500L
    }
}
