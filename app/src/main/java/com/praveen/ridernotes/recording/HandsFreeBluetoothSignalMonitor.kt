package com.praveen.ridernotes.recording

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

/**
 * Optional signal observation for the confirmed media/communication route.
 *
 * Every confirmed Classic A2DP/SCO route uses the controller-query path. Explicit LE
 * audio routes retain the LE reader. Raw values never enter rssiDbm or assert units.
 * One worker/owner and one GATT slot prevent a simultaneous LE probe from changing which
 * ACL the controller lookup sees. It never scans, pairs, selects routes or changes audio.
 *
 * Start/stop and publications run on main. Radio calls use the shared serial worker.
 * Cancellation fences results immediately; an in-flight Binder call must return before
 * cleanup can finish. Retain the monitor through temporary hands-free suspension.
 */
@SuppressLint("MissingPermission")
internal class HandsFreeBluetoothSignalMonitor(
    context: Context,
    private val onChanged: (Sample) -> Unit
) {
    enum class Source { LE_DBM, CONTROLLER_RAW }

    data class Sample(
        val connected: Boolean,
        val rssiDbm: Int?,
        val status: String,
        val measuredAt: Long?,
        val routeKnown: Boolean = false,
        val address: String? = null,
        val source: Source = Source.LE_DBM,
        val rawControllerRssi: Int? = null,
        val continuityEpoch: Long = 0L
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionGeneration = AtomicLong()
    private val publicationRevision = AtomicLong()
    private var mainRunning = false
    private var lastDelivered: Sample? = null

    // Worker-owned state, including all Bluetooth and AudioManager interactions.
    private val worker get() = HeadsetBluetoothWorker.handler
    private val audioManager by lazy { appContext.getSystemService(AudioManager::class.java) }
    private val bluetoothManager by lazy { appContext.getSystemService(BluetoothManager::class.java) }
    private val mediaAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val budget = HandsFreeBluetoothProbeBudget()
    private var workerSession = 0L
    private var running = false
    private var deviceCallback: AudioDeviceCallback? = null
    private var poll: Runnable? = null
    private var trackedAddress: String? = null
    private var trackedSource = Source.LE_DBM
    private var samplingAddress: String? = null
    private var samplingTransport = HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN
    private var selectedRoute: Triple<HandsFreeBluetoothRoutePolicy.Route, String?, HandsFreeBluetoothRoutePolicy.Transport>? = null
    private var routeEpoch = 0L
    private var requestRouteEpoch = 0L
    private var gattAddress: String? = null
    private var gattSource = Source.LE_DBM
    private var gatt: BluetoothGatt? = null
    private var gattConnected = false
    private var slotGeneration = 0L
    private var readPending = false
    private var clientOpenedAt = 0L
    private var hasAcceptedRead = false
    private var lastReadAttemptAt: Long? = null
    private var lastReadRequestedAt: Long? = null
    private var latestReading: Sample? = null
    private var connectionTimeout: Runnable? = null
    private var readTimeout: Runnable? = null
    private var unavailableStatus = DEFAULT_UNAVAILABLE

    fun start() {
        checkMainThread()
        if (mainRunning) return
        mainRunning = true
        lastDelivered = null
        val token = sessionGeneration.incrementAndGet()
        worker.post { startOnWorker(token) }
    }

    fun stop() {
        checkMainThread()
        if (!mainRunning) return
        mainRunning = false
        sessionGeneration.incrementAndGet()
        publicationRevision.incrementAndGet()
        val last = lastDelivered
        deliver(Sample(false, null, "Bluetooth signal monitoring is off.", null,
            address = last?.address, source = last?.source ?: Source.LE_DBM,
            continuityEpoch = last?.continuityEpoch ?: 0L))
        worker.post {
            if (workerSession != sessionGeneration.get()) releaseResources()
        }
    }

    private fun startOnWorker(token: Long) {
        if (sessionGeneration.get() != token) {
            if (workerSession != sessionGeneration.get()) releaseResources()
            return
        }
        releaseResources()
        if (sessionGeneration.get() != token) return
        workerSession = token
        running = true
        trackedAddress = null
        trackedSource = Source.LE_DBM
        samplingAddress = null
        samplingTransport = HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN
        selectedRoute = null
        routeEpoch = 0L
        unavailableStatus = DEFAULT_UNAVAILABLE
        budget.clear()
        val claimed = HeadsetBluetoothWorker.claim(this, production = true) {
            displaced(token)
        }
        if (!stillCurrent(token)) return
        if (!claimed) {
            publish(token, Sample(false, null, "Bluetooth signal reader is unavailable.", null))
            releaseResources()
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            publish(token, Sample(false, null, "Bluetooth signal monitoring is unavailable on this Android version.", null))
            return
        }
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (isSession(token)) refresh(token)
            }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (isSession(token)) refresh(token)
            }
        }
        val registered = runCatching {
            val manager = audioManager ?: return@runCatching false
            manager.registerAudioDeviceCallback(callback, worker)
            true
        }.getOrDefault(false)
        if (registered) deviceCallback = callback
        if (!stillCurrent(token)) return
        poll = object : Runnable {
            override fun run() {
                if (!isSession(token)) return
                refresh(token)
                if (isSession(token)) worker.postDelayed(this, pollInterval())
            }
        }.also { worker.post(it) }
    }

    private fun displaced(token: Long) {
        val cancelled = sessionGeneration.compareAndSet(token, token + 1L)
        val address = trackedAddress
        val source = trackedSource
        val epoch = routeEpoch
        releaseResources()
        if (cancelled) mainHandler.post {
            if (sessionGeneration.get() != token + 1L) return@post
            mainRunning = false
            deliver(Sample(false, null, "Bluetooth signal monitoring was replaced.", null,
                address = address, source = source, continuityEpoch = epoch))
        }
    }

    private fun refresh(token: Long, allowRequest: Boolean = true) {
        if (!isSession(token)) return
        // Physical outputs establish presence; they never nominate an active route.
        val present = HandsFreeBluetoothRoutePolicy.inspectPresence(runCatching {
            audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.map(::output)
        }.getOrNull())
        if (!stillCurrent(token)) return
        present?.let(budget::observePresent)
        val outputs = runCatching {
            audioManager?.getAudioDevicesForAttributes(mediaAttributes)?.map(::output)
        }.getOrNull()
        if (!stillCurrent(token)) return
        val communication = runCatching {
            val manager = audioManager ?: return@runCatching HandsFreeBluetoothRoutePolicy.select(null)
            val device = manager.communicationDevice
            if (device == null) HandsFreeBluetoothRoutePolicy.select(
                listOf(HandsFreeBluetoothRoutePolicy.Output(bluetooth = false, address = ""))
            ) else HandsFreeBluetoothRoutePolicy.select(listOf(output(device)))
        }.getOrElse { HandsFreeBluetoothRoutePolicy.select(null) }
        if (!stillCurrent(token)) return
        val selected = HandsFreeBluetoothRoutePolicy.resolve(
            media = HandsFreeBluetoothRoutePolicy.select(outputs),
            communication = communication,
            present = present,
            trackedAddress = trackedAddress
        )
        val connected = selected.route == HandsFreeBluetoothRoutePolicy.Route.BLUETOOTH
        val routeKnown = selected.route != HandsFreeBluetoothRoutePolicy.Route.UNKNOWN &&
            (selected.route != HandsFreeBluetoothRoutePolicy.Route.BLUETOOTH ||
                (selected.address != null && selected.transport != HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN))
        val address = selected.address
        val selectedSource = sourceFor(selected.transport)
        val routeIdentity = Triple(selected.route, address, selected.transport)
        if (selectedRoute != routeIdentity) {
            selectedRoute = routeIdentity
            routeEpoch++
            publicationRevision.incrementAndGet()
            latestReading = null
        }
        samplingAddress = address.takeIf { selectedSource != null }
        samplingTransport = if (samplingAddress == null) HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN
            else selected.transport
        val previousProbeAddress = gattAddress
        if (previousProbeAddress != null &&
            (!HandsFreeBluetoothRoutePolicy.retainProbe(previousProbeAddress, selected, present) ||
                (address != null && selectedSource != null && gattSource != selectedSource))) {
            // A confirmed route change deliberately stops probing even if the headset
            // remains paired/connected. A previously working reader may reopen once
            // when selected again; failures and unknown routing grant no extra attempts.
            if (gatt != null && present?.hasAddress(previousProbeAddress) == true &&
                (selected.route == HandsFreeBluetoothRoutePolicy.Route.NON_BLUETOOTH ||
                    (address != null && selectedSource != null))) {
                budget.releasedForRouteChange(previousProbeAddress)
            }
            closeGatt()
            if (!stillCurrent(token)) return
        }
        // Unknown/phone routing must not switch an existing raw source into a new LE probe.
        // Preserve the last confirmed address/source metadata until a new headset is known.
        if (address != null && selectedSource != null &&
            (trackedAddress != address || trackedSource != selectedSource)) {
            trackedAddress = address
            trackedSource = selectedSource
            latestReading = null
            unavailableStatus = DEFAULT_UNAVAILABLE
        }
        if (!hasBluetoothPermission()) {
            closeGatt()
            if (!stillCurrent(token)) return
            samplingAddress = null
            publish(token, Sample(false, null, "Nearby devices permission is needed to read the Bluetooth signal.", null,
                address = trackedAddress, source = trackedSource))
            return
        }
        if (address == null) {
            latestReading = null
            publish(token, Sample(connected, null, selected.status, null, routeKnown,
                address = trackedAddress, source = trackedSource))
            return
        }
        if (selectedSource == null) {
            latestReading = null
            publish(token, Sample(true, null, "Bluetooth audio route type is unconfirmed; signal is unknown.", null,
                routeKnown = false, address = trackedAddress, source = trackedSource))
            return
        }
        publishSelected(token, address)
        if (!allowRequest || !isSession(token)) return
        if (gatt == null) connect(token, address, selectedSource)
        else if (gattSource == Source.CONTROLLER_RAW || gattConnected) requestRssi(token, recheckRoute = false)
    }

    @Suppress("DEPRECATION")
    private fun connect(token: Long, address: String, source: Source) {
        if (!isSession(token) || samplingAddress != address || gatt != null) return
        // Choose by confirmed audio route type, never brand, address allowlist or RSSI value.
        if (source != sourceFor(samplingTransport)) return
        val device = runCatching {
            bluetoothManager?.adapter?.takeIf { it.isEnabled }?.getRemoteDevice(address)
        }.getOrNull()
        if (!stillCurrent(token)) return
        if (device == null) {
            unavailableStatus = "Bluetooth signal is unavailable; Bluetooth is off or access is unavailable."
            publishSelected(token, address)
            return
        }
        if (source == Source.LE_DBM) {
            val type = runCatching { device.type }.getOrNull()
            if (!stillCurrent(token)) return
            if (type != BluetoothDevice.DEVICE_TYPE_LE && type != BluetoothDevice.DEVICE_TYPE_DUAL) {
                unavailableStatus = "Bluetooth audio device detected; signal strength is not available through this connection."
                publishSelected(token, address)
                return
            }
        }
        if (!budget.take(address)) {
            if (budget.exhausted(address)) unavailableStatus = EXHAUSTED_STATUS
            publishSelected(token, address)
            return
        }
        val slot = ++slotGeneration
        gattAddress = address
        gattSource = source
        clientOpenedAt = SystemClock.elapsedRealtime()
        hasAcceptedRead = false
        unavailableStatus = if (source == Source.CONTROLLER_RAW)
            "Bluetooth audio device detected; checking the Classic controller signal."
        else "Bluetooth audio device detected; checking signal strength."
        publishSelected(token, address)
        if (!isSession(token) || samplingAddress != address) return
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(client: BluetoothGatt, status: Int, newState: Int) {
                worker.post {
                    if (!isCurrent(client, token, slot)) {
                        closeStaleClient(client)
                        return@post
                    }
                    // Background BR/EDR GATT opening normally fails after registration.
                    // Production raw reads address the existing ACL and do not require it.
                    if (source == Source.CONTROLLER_RAW) return@post
                    if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                        fail(token, "Bluetooth audio device detected; signal reader connection unavailable.")
                    } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                        connectionTimeout?.let(worker::removeCallbacks)
                        connectionTimeout = null
                        gattConnected = true
                        requestRssi(token)
                    }
                }
            }

            override fun onReadRemoteRssi(client: BluetoothGatt, rssi: Int, status: Int) {
                val receivedAt = SystemClock.elapsedRealtime()
                worker.post {
                    if (!isCurrent(client, token, slot)) {
                        closeStaleClient(client)
                        return@post
                    }
                    if (!readPending) return@post
                    readTimeout?.let(worker::removeCallbacks)
                    readTimeout = null
                    readPending = false
                    val requestedAt = lastReadRequestedAt
                    if (requestedAt == null || receivedAt < requestedAt ||
                        receivedAt - requestedAt >= READ_TIMEOUT_MS) {
                        fail(token, "Bluetooth audio device detected; signal strength unavailable (reading timed out).")
                        return@post
                    }
                    if (status != BluetoothGatt.GATT_SUCCESS ||
                        (source == Source.LE_DBM && !HandsFreeBluetoothRoutePolicy.validLeRssi(rssi)) ||
                        (source == Source.CONTROLLER_RAW && rssi !in -127..126)) {
                        fail(token, "Bluetooth audio device detected; signal-strength measurement unavailable.")
                        return@post
                    }
                    val requestedRoute = requestRouteEpoch
                    // Reconfirm the route before accepting the value. A callback from a
                    // request before an unknown/phone/device transition cannot start a
                    // new device's timer retrospectively, even if its address returns.
                    refresh(token, allowRequest = false)
                    if (!isCurrent(client, token, slot) || samplingAddress != address ||
                        routeEpoch != requestedRoute) return@post
                    budget.markSuccessful(address)
                    latestReading = if (source == Source.CONTROLLER_RAW)
                        Sample(true, null, "Headphone controller signal: raw $rssi (Classic audio route; units unverified).",
                            receivedAt, routeKnown = true, address = address, source = source, rawControllerRssi = rssi)
                    else Sample(true, rssi, "Bluetooth LE signal: $rssi dBm (selected audio route).",
                        receivedAt, routeKnown = true, address = address, source = source)
                    publishSelected(token, address)
                }
            }
        }
        val client = runCatching {
            if (source == Source.CONTROLLER_RAW)
                device.connectGatt(appContext, true, callback, BluetoothDevice.TRANSPORT_BREDR)
            else device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull()
        gatt = client
        if (!stillCurrent(token)) return
        if (client == null) {
            fail(token, "Bluetooth audio device detected; signal reader could not start.")
            return
        }
        if (source == Source.LE_DBM) {
            connectionTimeout = Runnable {
                if (isCurrent(client, token, slot) && !gattConnected) {
                    fail(token, "Bluetooth audio device detected; signal strength unavailable (check timed out).")
                }
            }.also { worker.postDelayed(it, CONNECTION_TIMEOUT_MS) }
        } else {
            // Client registration is asynchronous. A false result can be retried only
            // within the short registration window, never as an unbounded reconnect loop.
            requestRssi(token)
        }
    }

    private fun requestRssi(token: Long, recheckRoute: Boolean = true) {
        if (!isSession(token) || readPending) return
        // Opening/registration may have blocked since the last route check. Refresh
        // before its first read; ordinary polling already confirmed the route above.
        if (recheckRoute) refresh(token, allowRequest = false)
        val client = gatt ?: return
        val address = gattAddress ?: return
        val source = gattSource
        if (!isSession(token) || readPending || samplingAddress != address ||
            (source == Source.LE_DBM && !gattConnected)) return
        if (source != sourceFor(samplingTransport)) return
        val permitted = hasBluetoothPermission()
        if (!stillCurrent(token)) return
        if (!permitted) {
            fail(token, "Nearby devices permission is needed to read the Bluetooth signal.")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (source == Source.CONTROLLER_RAW && !hasAcceptedRead &&
            now - clientOpenedAt >= REGISTRATION_TIMEOUT_MS) {
            fail(token, "The headphone controller signal is unavailable (registration timed out).")
            return
        }
        val interval = if (source == Source.CONTROLLER_RAW && !hasAcceptedRead) REGISTRATION_RETRY_MS
            else if (source == Source.CONTROLLER_RAW) RAW_SAMPLE_INTERVAL_MS else LE_SAMPLE_INTERVAL_MS
        if (lastReadAttemptAt?.let { now - it < interval } == true) return
        lastReadAttemptAt = now
        lastReadRequestedAt = now
        requestRouteEpoch = routeEpoch
        readPending = true
        val slot = slotGeneration
        val result = runCatching { client.readRemoteRssi() }
        if (!stillCurrent(token)) return
        if (!isCurrent(client, token, slot)) return
        if (result.isFailure) {
            fail(token, "Bluetooth audio device detected; signal-strength reading unavailable.")
            return
        }
        if (!result.getOrDefault(false)) {
            readPending = false
            if (source == Source.CONTROLLER_RAW && !hasAcceptedRead &&
                SystemClock.elapsedRealtime() - clientOpenedAt < REGISTRATION_TIMEOUT_MS) return
            fail(token, "Bluetooth audio device detected; signal-strength reading unavailable.")
            return
        }
        hasAcceptedRead = true
        readTimeout = Runnable {
            if (isCurrent(client, token, slot) && readPending) {
                fail(token, "Bluetooth audio device detected; signal strength unavailable (reading timed out).")
            }
        }.also {
            val remaining = (READ_TIMEOUT_MS - (SystemClock.elapsedRealtime() - now)).coerceAtLeast(0L)
            worker.postDelayed(it, remaining)
        }
    }

    private fun fail(token: Long, status: String) {
        if (!isSession(token)) return
        val failedAddress = gattAddress
        closeGatt()
        if (!stillCurrent(token)) return
        unavailableStatus = if (failedAddress?.let(budget::exhausted) == true) EXHAUSTED_STATUS else status
        refresh(token, allowRequest = false)
    }

    private fun publishSelected(token: Long, address: String) {
        val latest = latestReading?.takeIf {
            it.address == address && it.source == trackedSource &&
                (it.source == Source.LE_DBM || it.measuredAt?.let { time ->
                    val age = SystemClock.elapsedRealtime() - time
                    age in 0..RAW_FRESHNESS_MS
                } == true)
        }
        if (latest != null) {
            publish(token, latest)
        } else {
            val status = if (latestReading != null && trackedSource == Source.CONTROLLER_RAW)
                "Headphone controller signal is awaiting a fresh reading."
            else unavailableStatus
            publish(token, Sample(true, null, status, null, routeKnown = true,
                address = address, source = trackedSource))
        }
    }

    private fun closeGatt() {
        slotGeneration += 1L
        connectionTimeout?.let(worker::removeCallbacks)
        readTimeout?.let(worker::removeCallbacks)
        connectionTimeout = null
        readTimeout = null
        readPending = false
        lastReadAttemptAt = null
        lastReadRequestedAt = null
        hasAcceptedRead = false
        gattConnected = false
        latestReading = null
        val old = gatt
        val source = gattSource
        gatt = null
        gattAddress = null
        if (source == Source.LE_DBM) runCatching { old?.disconnect() }
        // Raw background BR/EDR opens need only deregistration, not a disconnect call.
        runCatching { old?.close() }
    }

    private fun releaseResources() {
        running = false
        workerSession = 0L
        poll?.let(worker::removeCallbacks)
        poll = null
        closeGatt()
        val callback = deviceCallback
        deviceCallback = null
        if (callback != null) runCatching { audioManager?.unregisterAudioDeviceCallback(callback) }
        samplingAddress = null
        samplingTransport = HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN
        budget.clear()
        HeadsetBluetoothWorker.release(this)
    }

    private fun closeStaleClient(client: BluetoothGatt) {
        // Also covers registration that completes after an early close().
        runCatching { client.close() }
    }

    private fun hasBluetoothPermission(): Boolean = runCatching {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_CONNECT
            else Manifest.permission.BLUETOOTH
        appContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun isSession(token: Long): Boolean =
        running && workerSession == token && sessionGeneration.get() == token

    private fun stillCurrent(token: Long): Boolean {
        if (isSession(token)) return true
        if (workerSession != sessionGeneration.get()) releaseResources()
        return false
    }

    private fun isCurrent(client: BluetoothGatt, token: Long, slot: Long): Boolean =
        isSession(token) && slotGeneration == slot && gatt === client

    private fun publish(token: Long, sample: Sample) {
        if (!isSession(token)) return
        // Keep same-route observations in FIFO order: dropping a strong sample between
        // weak ones would incorrectly extend a continuous weak-signal interval.
        val revision = publicationRevision.get()
        // A brief unknown route may be superseded before main sees its snapshot. Carry
        // that continuity break forward even when the same headset is selected again.
        val snapshot = sample.copy(continuityEpoch = routeEpoch)
        mainHandler.post {
            if (!mainRunning || sessionGeneration.get() != token || publicationRevision.get() != revision) return@post
            deliver(snapshot)
        }
    }

    private fun deliver(sample: Sample) {
        checkMainThread()
        if (sample == lastDelivered) return
        lastDelivered = sample
        onChanged(sample)
    }

    private fun pollInterval(): Long = when {
        samplingAddress == null || gatt == null -> IDLE_ROUTE_REFRESH_MS
        gattSource == Source.CONTROLLER_RAW && gatt != null && !hasAcceptedRead -> REGISTRATION_RETRY_MS
        trackedSource == Source.CONTROLLER_RAW -> RAW_SAMPLE_INTERVAL_MS
        else -> LE_SAMPLE_INTERVAL_MS
    }

    private fun checkMainThread() = check(Looper.myLooper() == mainHandler.looper) {
        "Bluetooth signal monitoring must start/stop on the main thread."
    }

    private fun output(device: AudioDeviceInfo) = HandsFreeBluetoothRoutePolicy.Output(
        bluetooth = isBluetooth(device),
        address = device.address,
        known = device.type != AudioDeviceInfo.TYPE_UNKNOWN,
        transport = when (device.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> HandsFreeBluetoothRoutePolicy.Transport.CLASSIC
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST -> HandsFreeBluetoothRoutePolicy.Transport.LE
            else -> HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN
        }
    )

    private fun sourceFor(transport: HandsFreeBluetoothRoutePolicy.Transport): Source? = when (transport) {
        HandsFreeBluetoothRoutePolicy.Transport.CLASSIC -> Source.CONTROLLER_RAW
        HandsFreeBluetoothRoutePolicy.Transport.LE -> Source.LE_DBM
        HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN -> null
    }

    private fun isBluetooth(device: AudioDeviceInfo): Boolean = when (device.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_HEARING_AID -> true
        else -> (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET || device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && device.type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
    }

    private companion object {
        const val IDLE_ROUTE_REFRESH_MS = 5_000L
        const val LE_SAMPLE_INTERVAL_MS = 5_000L
        const val RAW_SAMPLE_INTERVAL_MS = 1_000L
        const val RAW_FRESHNESS_MS = 2_500L
        const val REGISTRATION_RETRY_MS = 500L
        const val REGISTRATION_TIMEOUT_MS = 3_000L
        const val CONNECTION_TIMEOUT_MS = 10_000L
        const val READ_TIMEOUT_MS = 3_000L
        const val DEFAULT_UNAVAILABLE = "Bluetooth audio device detected; signal strength unavailable."
        const val EXHAUSTED_STATUS = "Bluetooth audio device detected; signal strength unavailable. Restart hands-free to retry."
    }
}
