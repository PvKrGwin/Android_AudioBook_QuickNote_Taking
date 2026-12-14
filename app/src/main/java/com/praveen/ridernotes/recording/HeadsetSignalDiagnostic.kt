package com.praveen.ridernotes.recording

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Foreground, explicitly requested experiment. Never supplies production availability samples.
 *
 * Android 13 AOSP registers a GATT client before rejecting a background BR/EDR open.
 * Its RSSI request can then address an existing ACL without a connected GATT service.
 * This is an implementation-dependent use of public APIs, not a registration-only SDK contract.
 * The native RSSI lookup may choose an existing LE ACL even when BR/EDR was requested:
 * returned values deliberately have NO asserted transport, units, range or warning threshold.
 *
 * No scans, pairing, service discovery, audio routing, microphone, media or preference writes.
 * Radio calls and policy state use one process-lifetime serial worker. Main-thread cancellation
 * invalidates the session immediately and publishes the last immutable snapshot. A Binder call
 * already in flight cannot be interrupted; cleanup resumes when it returns. Late callbacks close
 * their own client again, including registration that completed after an earlier close().
 */
@SuppressLint("MissingPermission") // Checked before starting and before every request.
internal class HeadsetSignalDiagnostic(
    context: Context,
    private val onChanged: (State) -> Unit
) {
    data class Device(val name: String, val address: String, val profiles: List<String>)

    data class State(
        val running: Boolean = false,
        val message: String = "Ready to test connected headphones.",
        val candidates: List<Device> = emptyList(),
        val report: String = "",
        val sampleCount: Int = 0
    )

    private enum class Phase { IDLE, FINDING, TESTING }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val generation = AtomicLong()
    @Volatile private var disposed = false

    // Main-thread state. Never reads the worker's mutable collections or policy.
    private var lastState = State()
    private var mainStartedAt = 0L
    private var watchdog: Runnable? = null

    // Everything below is owned by workerHandler; system services are first read there too.
    private val adapter by lazy { appContext.getSystemService(BluetoothManager::class.java)?.adapter }
    private val audioManager by lazy { appContext.getSystemService(AudioManager::class.java) }
    private val profiles = linkedMapOf<Int, BluetoothProfile>()
    private val answeredProfiles = mutableSetOf<Int>()
    private val events = mutableListOf<String>()
    private var workerToken = 0L
    private var phase = Phase.IDLE
    private var requestedAddress: String? = null
    private var target: BluetoothDevice? = null
    private var targetInfo: Device? = null
    private var gatt: BluetoothGatt? = null
    private var policy: HeadsetSignalProbePolicy? = null
    private var startedAt = 0L
    private var message = "Ready to test connected headphones."
    private var profileDeadline: Runnable? = null
    private var poll: Runnable? = null

    fun start(address: String? = null) {
        checkMainThread()
        if (disposed) return
        val token = generation.incrementAndGet()
        clearWatchdog()
        mainStartedAt = SystemClock.elapsedRealtime()
        val requestedAt = mainStartedAt
        val initialMessage = "Checking connected audio headphones…"
        deliver(State(
            running = true,
            message = initialMessage,
            report = "HEADPHONE SIGNAL DIAGNOSTIC v1\nResult: $initialMessage\n"
        ))
        // The visible session includes preparation and stays bounded even if Android's
        // Bluetooth service blocks the worker. Its policy may finish sooner.
        watchdog = Runnable {
            stopOnMain(token, "15-second headphone signal test finished. Copy the report.")
        }.also { mainHandler.postDelayed(it, HeadsetSignalProbePolicy.TEST_DURATION_MS) }
        workerHandler.post { startOnWorker(token, address, requestedAt) }
    }

    /** Idempotent; completed reports and an idle candidate list remain available to copy. */
    fun stop() {
        checkMainThread()
        if (disposed || !lastState.running) return
        stopOnMain(generation.get(), "Headphone signal test stopped.")
    }

    fun dispose() {
        checkMainThread()
        if (disposed) return
        disposed = true
        generation.incrementAndGet()
        clearWatchdog()
        // No subsequent start is allowed on this instance. The shared worker remains alive
        // so a callback from delayed client registration can still release that client.
        workerHandler.post { releaseResources() }
    }

    private fun stopOnMain(token: Long, reason: String) {
        if (!isTokenCurrent(token) || !lastState.running) return
        generation.incrementAndGet()
        clearWatchdog()
        val elapsed = SystemClock.elapsedRealtime() - mainStartedAt
        val report = buildString {
            if (lastState.report.isBlank()) {
                appendLine("HEADPHONE SIGNAL DIAGNOSTIC v1")
                appendLine("Result: $reason")
            } else {
                appendLine(lastState.report.lineSequence().joinToString("\n") {
                    if (it.startsWith("Result: ")) "Result: $reason" else it
                }.trimEnd())
            }
            appendLine("+$elapsed ms | $reason")
            appendLine("Later responses are ignored. Any Android call already in flight must return before cleanup can finish.")
        }
        deliver(lastState.copy(running = false, message = reason, candidates = emptyList(), report = report))
        workerHandler.post {
            // A newer start may already own the worker state; never close its resources.
            if (!isTokenCurrent(workerToken)) releaseResources()
        }
    }

    private fun startOnWorker(token: Long, address: String?, requestedAt: Long) {
        if (!isTokenCurrent(token)) {
            if (!isTokenCurrent(workerToken)) releaseResources()
            return
        }
        releaseResources()
        if (!isTokenCurrent(token)) return
        workerToken = token
        phase = Phase.FINDING
        events.clear()
        requestedAddress = address?.uppercase(Locale.US)
        startedAt = requestedAt
        message = "Checking connected audio headphones…"
        event("Rider Notes headset signal diagnostic v1")
        event("Phone: ${Build.MANUFACTURER} ${Build.MODEL}; Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT}")
        event("Experimental existing-link query. Raw values only; units and measurement transport unverified.")
        event("These readings do not control hands-free or its weak-signal setting.")
        if (recordingOrListeningActive()) {
            finish(token, "Stop recording or hands-free listening before running the headphone test.")
            return
        }
        if (!HeadsetBluetoothWorker.claim(this, production = false) {
                if (isCurrent(token)) finish(token, "Headphone test stopped because hands-free monitoring started.")
                else releaseResources()
            }) {
            finish(token, "End hands-free listening before running the headphone test.")
            return
        }
        if (!stillCurrent(token)) return
        if (!hasPermission()) {
            finish(token, "Allow Nearby devices permission to run this test.")
            return
        }
        val bluetooth = adapter
        if (!stillCurrent(token)) return
        val enabled = bluetooth != null && runCatching { bluetooth.isEnabled }.getOrDefault(false)
        if (!stillCurrent(token)) return
        if (bluetooth == null || !enabled) {
            finish(token, "Turn Bluetooth on and connect your headphones first.")
            return
        }
        val inCall = callModeActive()
        if (!stillCurrent(token)) return
        if (inCall) {
            finish(token, "Run the headphone test after the call finishes.")
            return
        }
        publish(token)
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                workerHandler.post {
                    if (!isCurrent(token) || phase != Phase.FINDING) {
                        closeProfile(profile, proxy)
                        return@post
                    }
                    profiles[profile] = proxy
                    answeredProfiles += profile
                    if (answeredProfiles.containsAll(AUDIO_PROFILES)) chooseHeadset(token)
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                workerHandler.post {
                    if (!stillCurrent(token)) return@post
                    profiles.remove(profile)?.let { closeProfile(profile, it) }
                    if (!stillCurrent(token)) return@post
                    answeredProfiles += profile
                    if (phase == Phase.FINDING && answeredProfiles.containsAll(AUDIO_PROFILES)) {
                        chooseHeadset(token)
                    } else if (phase == Phase.TESTING) {
                        val connected = targetStillConnected(token)
                        if (!stillCurrent(token)) return@post
                        if (!connected) finish(token, "The selected headphone connection is no longer confirmed; test stopped.")
                    }
                }
            }
        }
        for (profile in AUDIO_PROFILES) {
            if (!stillCurrent(token)) return
            val requested = runCatching { bluetooth.getProfileProxy(appContext, listener, profile) }
                .getOrDefault(false)
            if (!stillCurrent(token)) return
            if (!requested) {
                answeredProfiles += profile
                event("${profileName(profile)} profile query could not start.")
            }
        }
        profileDeadline = Runnable {
            if (isCurrent(token) && phase == Phase.FINDING) chooseHeadset(token)
        }.also { workerHandler.postDelayed(it, PROFILE_TIMEOUT_MS) }
        if (answeredProfiles.containsAll(AUDIO_PROFILES)) chooseHeadset(token)
    }

    private fun chooseHeadset(token: Long) {
        if (!isCurrent(token) || phase != Phase.FINDING) return
        profileDeadline?.let(workerHandler::removeCallbacks)
        profileDeadline = null
        if (!hasPermission()) {
            finish(token, "Nearby devices permission is no longer available.")
            return
        }
        val found = linkedMapOf<String, BluetoothDevice>()
        val memberships = linkedMapOf<String, MutableList<String>>()
        for ((profile, proxy) in profiles) {
            val connected = runCatching { proxy.connectedDevices }.getOrElse {
                event("${profileName(profile)} profile query failed: ${it.javaClass.simpleName}")
                emptyList()
            }
            if (!stillCurrent(token)) return
            for (device in connected) {
                val address = runCatching { device.address.uppercase(Locale.US) }.getOrNull() ?: continue
                if (!BluetoothAdapter.checkBluetoothAddress(address) || address in REDACTED_ADDRESSES) continue
                found[address] = device
                memberships.getOrPut(address) { mutableListOf() } += profileName(profile)
            }
        }
        val candidates = mutableListOf<Device>()
        for ((address, device) in found) {
            val name = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Headphones"
            if (!stillCurrent(token)) return
            candidates += Device(name, address, memberships.getValue(address).distinct())
        }
        candidates.sortWith(compareBy<Device> { it.name }.thenBy { it.address })
        val selected = if (requestedAddress != null) candidates.find { it.address == requestedAddress }
            else candidates.singleOrNull()
        if (selected == null) {
            if (candidates.isEmpty() || requestedAddress != null) {
                finish(token, if (requestedAddress != null) "The selected headphones are no longer connected."
                    else "No connected Classic audio headphones were found. Connect them in Android Bluetooth settings, then retry.")
            } else {
                event("Multiple audio headphones are connected; explicit selection is required.")
                finish(token, "Choose the headphones to test.", candidates)
            }
            return
        }
        targetInfo = selected
        target = found.getValue(selected.address)
        val connected = targetStillConnected(token)
        if (!stillCurrent(token)) return
        if (!connected) {
            finish(token, "The selected headphone connection could not be confirmed.")
            return
        }
        event("Headphones: ${selected.name}; address=${selected.address}; profiles=${selected.profiles.joinToString()}")
        val deviceType = runCatching { target?.type }.getOrNull()
        if (!stillCurrent(token)) return
        event("Android device type=${deviceType ?: "unavailable"}")
        beginProbe(token)
    }

    private fun beginProbe(token: Long) {
        if (!stillCurrent(token)) return
        val device = target ?: return
        if (recordingOrListeningActive()) {
            finish(token, "Recording or hands-free listening started; headphone test stopped.")
            return
        }
        phase = Phase.TESTING
        policy = HeadsetSignalProbePolicy(SystemClock.elapsedRealtime())
        message = "Testing for up to 15 seconds. Keep the phone still and move away wearing these headphones, then return."
        event("Requested GATT transport=BR/EDR; autoConnect=true; no GATT connection prerequisite for RSSI requests.")
        publish(token)
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(client: BluetoothGatt, status: Int, newState: Int) {
                workerHandler.post {
                    if (!isCurrentClient(client, token)) {
                        closeClient(client)
                        return@post
                    }
                    // AOSP rejects background BR/EDR GATT opens after registration. This is
                    // expected here: the actual A2DP/HFP connection is checked independently.
                    event("GATT callback: status=$status, state=$newState (not the audio connection state).")
                    publish(token)
                }
            }

            override fun onReadRemoteRssi(client: BluetoothGatt, rssi: Int, status: Int) {
                workerHandler.post {
                    if (!isCurrentClient(client, token)) {
                        closeClient(client)
                        return@post
                    }
                    val connected = targetStillConnected(token)
                    if (!stillCurrent(token)) return@post
                    if (!connected) {
                        finish(token, "The selected headphone connection is no longer confirmed; test stopped.")
                        return@post
                    }
                    val accepted = policy?.onResult(SystemClock.elapsedRealtime(), rssi, status) == true
                    if (accepted) {
                        event("RSSI response: raw=$rssi; status=$status${if (status == BluetoothGatt.GATT_SUCCESS) " (API success)" else " (error; not a measurement)"}")
                        publish(token)
                    }
                }
            }
        }
        // Explicit BR/EDR avoids AUTO choosing an LE connection. This is deliberately a
        // diagnostic experiment and must not be enabled as an automatic fallback.
        @Suppress("DEPRECATION")
        val client = runCatching {
            device.connectGatt(appContext, true, callback, BluetoothDevice.TRANSPORT_BREDR)
        }.getOrElse {
            if (isCurrent(token)) event("Client request failed: ${it.javaClass.simpleName}")
            null
        }
        gatt = client
        if (!stillCurrent(token)) return
        if (client == null) {
            finish(token, "This phone could not start the experimental signal query.")
            return
        }
        poll = object : Runnable {
            override fun run() {
                if (!isCurrent(token) || phase != Phase.TESTING) return
                pump(token)
                if (isCurrent(token) && phase == Phase.TESTING) workerHandler.postDelayed(this, POLL_MS)
            }
        }.also { workerHandler.post(it) }
    }

    private fun pump(token: Long) {
        if (!isCurrent(token)) return
        val current = policy ?: return
        when (current.next(SystemClock.elapsedRealtime())) {
            // Waiting is purely local: no repeated profile/Binder queries every 250 ms.
            HeadsetSignalProbePolicy.Action.WAIT -> return
            HeadsetSignalProbePolicy.Action.FINISHED -> {
                finishOutcome(token, current.outcome)
                return
            }
            HeadsetSignalProbePolicy.Action.REQUEST -> Unit
        }
        if (recordingOrListeningActive()) {
            finish(token, "Recording or hands-free listening started; headphone test stopped.")
            return
        }
        val connected = hasPermission() && targetStillConnected(token)
        if (!stillCurrent(token)) return
        if (!connected) {
            finish(token, "The selected headphone connection or permission is no longer confirmed; test stopped.")
            return
        }
        val inCall = callModeActive()
        if (!stillCurrent(token)) return
        if (inCall) {
            finish(token, "A call started; headphone signal test stopped.")
            return
        }
        // External recording controls may have changed while a profile query was blocked.
        if (recordingOrListeningActive()) {
            finish(token, "Recording or hands-free listening started; headphone test stopped.")
            return
        }
        val requestAt = SystemClock.elapsedRealtime()
        when (current.next(requestAt)) {
            HeadsetSignalProbePolicy.Action.FINISHED -> {
                finishOutcome(token, current.outcome)
                return
            }
            HeadsetSignalProbePolicy.Action.WAIT -> return
            HeadsetSignalProbePolicy.Action.REQUEST -> Unit
        }
        if (!stillCurrent(token)) return
        val client = gatt ?: return finish(token, "Signal-query client is unavailable.")
        val result = runCatching { client.readRemoteRssi() }
        if (!stillCurrent(token)) return
        val accepted = result.getOrElse {
            event("RSSI request failed: ${it.javaClass.simpleName}")
            finish(token, "The phone rejected the signal query.")
            return
        }
        // Callback bodies are queued on this same worker, so none can overtake requested().
        current.requested(requestAt, accepted)
        event(if (accepted) "RSSI request accepted; waiting for callback."
            else "RSSI request not accepted yet (client registration may be pending).")
        publish(token)
    }

    private fun finishOutcome(token: Long, outcome: HeadsetSignalProbePolicy.Outcome?) {
        val success = policy?.samples?.count { it.status == BluetoothGatt.GATT_SUCCESS } ?: 0
        finish(token, when (outcome) {
            HeadsetSignalProbePolicy.Outcome.DEADLINE -> if (success == 0)
                "Test finished without a successful signal response. Copy the report."
                else "Test finished: $success successful raw responses. Copy the report so their meaning can be checked."
            HeadsetSignalProbePolicy.Outcome.REGISTRATION_UNAVAILABLE -> "The phone did not accept a signal request. Copy the report."
            HeadsetSignalProbePolicy.Outcome.RESPONSE_TIMEOUT -> "The phone accepted a request but did not return a response. Copy the report."
            HeadsetSignalProbePolicy.Outcome.CLOCK_INVALID -> "The test clock changed; test stopped."
            else -> "Headphone signal test stopped."
        })
    }

    private fun targetStillConnected(token: Long): Boolean {
        val device = target ?: return false
        if (!hasPermission()) return false
        for (proxy in profiles.values) {
            if (!isCurrent(token)) return false
            val connected = runCatching {
                proxy.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
            }.getOrDefault(false)
            if (!isCurrent(token)) return false
            if (connected) return true
        }
        return false
    }

    private fun recordingOrListeningActive(): Boolean =
        RecordingController.isRecordingOrStarting || RecordingController.isFinishingRecording ||
            HandsFreeSession.state.value.isActive

    private fun callModeActive(): Boolean = runCatching {
        audioManager?.mode in setOf(AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)
    }.getOrDefault(false)

    private fun hasPermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun finish(token: Long, reason: String, candidates: List<Device> = emptyList()) {
        if (!isCurrent(token)) return
        message = reason
        event(reason)
        phase = Phase.IDLE
        publish(token, candidates)
        // Publish the completed immutable snapshot before cleanup that might block.
        releaseResources()
    }

    private fun releaseResources() {
        HeadsetBluetoothWorker.release(this)
        phase = Phase.IDLE
        workerToken = 0L
        profileDeadline?.let(workerHandler::removeCallbacks)
        profileDeadline = null
        poll?.let(workerHandler::removeCallbacks)
        poll = null
        policy?.stop()
        policy = null
        target = null
        targetInfo = null
        val old = gatt
        gatt = null
        val oldProfiles = profiles.toMap()
        profiles.clear()
        answeredProfiles.clear()
        old?.let(::closeClient)
        oldProfiles.forEach { (profile, proxy) -> closeProfile(profile, proxy) }
    }

    private fun closeClient(client: BluetoothGatt) = runCatching { client.close() }.let { Unit }
    private fun closeProfile(profile: Int, proxy: BluetoothProfile) =
        runCatching { adapter?.closeProfileProxy(profile, proxy) }.let { Unit }

    private fun isTokenCurrent(token: Long) = !disposed && generation.get() == token
    private fun isCurrent(token: Long) = isTokenCurrent(token) && workerToken == token && phase != Phase.IDLE
    private fun isCurrentClient(client: BluetoothGatt, token: Long) = isCurrent(token) && gatt === client

    /** Called only by the worker after a possibly blocking operation. */
    private fun stillCurrent(token: Long): Boolean {
        if (isCurrent(token)) return true
        if (!isTokenCurrent(workerToken)) releaseResources()
        return false
    }

    private fun event(text: String) {
        if (events.size < MAX_EVENTS) events += "+${SystemClock.elapsedRealtime() - startedAt} ms | $text"
    }

    private fun publish(token: Long, candidates: List<Device> = emptyList()) {
        if (!isTokenCurrent(token)) return
        val samples = policy?.samples.orEmpty()
        val raw = samples.filter { it.status == BluetoothGatt.GATT_SUCCESS }.map { it.rawRssi }
        val report = buildString {
            appendLine("HEADPHONE SIGNAL DIAGNOSTIC v1")
            appendLine("Result: $message")
            targetInfo?.let { appendLine("Selected: ${it.name} [${it.address}]") }
            appendLine("Responses: ${samples.size}; API success: ${raw.size}")
            if (raw.isNotEmpty()) appendLine("Raw successful values: ${raw.joinToString()}")
            appendLine("Measurement transport and units are unverified. Zero is not classified as strong, weak or missing.")
            appendLine("No distance estimate or automatic hands-free decision is made from this report.")
            appendLine()
            events.forEach { appendLine(it) }
        }
        val snapshot = State(phase != Phase.IDLE, message, candidates.toList(), report, samples.size)
        mainHandler.post {
            if (!isTokenCurrent(token)) return@post
            if (!snapshot.running) clearWatchdog()
            deliver(snapshot)
        }
    }

    private fun deliver(state: State) {
        checkMainThread()
        lastState = state
        onChanged(state)
    }

    private fun clearWatchdog() {
        watchdog?.let(mainHandler::removeCallbacks)
        watchdog = null
    }

    private fun checkMainThread() = check(Looper.myLooper() == Looper.getMainLooper())

    companion object {
        // One worker for the process, never one thread per screen or diagnostic run.
        // Keeping it alive also permits cleanup of late Bluetooth registration callbacks.
        private val workerHandler get() = HeadsetBluetoothWorker.handler
        private val AUDIO_PROFILES = listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)
        private val REDACTED_ADDRESSES = setOf("00:00:00:00:00:00", "02:00:00:00:00:00")
        private const val PROFILE_TIMEOUT_MS = 2_500L
        private const val POLL_MS = 250L
        private const val MAX_EVENTS = 96
        private fun profileName(profile: Int) = if (profile == BluetoothProfile.A2DP) "A2DP" else "HFP"
    }
}
