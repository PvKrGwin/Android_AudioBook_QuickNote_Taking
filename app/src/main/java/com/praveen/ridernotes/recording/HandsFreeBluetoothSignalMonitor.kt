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

/**
 * Optional, bounded BLE RSSI observation for the selected media/communication route.
 * This measures a compatible headset's LE link, not A2DP/SCO quality or distance.
 * It never scans, pairs, selects audio routes, or changes connection parameters.
 * Start, stop and callbacks run on the main thread; retain it during temporary suspension.
 */
internal class HandsFreeBluetoothSignalMonitor(
    context: Context,
    private val onChanged: (Sample) -> Unit
) {
    data class Sample(
        val connected: Boolean,
        val rssiDbm: Int?,
        val status: String,
        val measuredAt: Long?,
        val routeKnown: Boolean = false
    )

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val bluetoothManager = appContext.getSystemService(BluetoothManager::class.java)
    private val mediaAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val budget = HandsFreeBluetoothProbeBudget()
    private var running = false
    private var deviceCallbackRegistered = false
    private var lastSample: Sample? = null
    private var trackedAddress: String? = null
    private var samplingAddress: String? = null
    private var gattAddress: String? = null
    private var gatt: BluetoothGatt? = null
    private var gattConnected = false
    private var generation = 0L
    private var readPending = false
    private var lastReadRequestedAt: Long? = null
    private var connectionTimeout: Runnable? = null
    private var readTimeout: Runnable? = null
    private var unavailableStatus = "Bluetooth audio device detected; signal strength unavailable."

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            refresh()
            if (running) handler.postDelayed(this, SAMPLE_INTERVAL_MS)
        }
    }

    fun start() {
        checkMainThread()
        if (running) return
        running = true
        budget.clear()
        lastSample = null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            publish(Sample(false, null, "Bluetooth signal monitoring is unavailable on this Android version.", null))
            return
        }
        deviceCallbackRegistered = runCatching {
            audioManager?.registerAudioDeviceCallback(deviceCallback, handler)
            audioManager != null
        }.getOrDefault(false)
        poll.run()
    }

    fun stop() {
        checkMainThread()
        if (!running) return
        running = false
        handler.removeCallbacks(poll)
        if (deviceCallbackRegistered) runCatching { audioManager?.unregisterAudioDeviceCallback(deviceCallback) }
        deviceCallbackRegistered = false
        closeGatt()
        trackedAddress = null
        samplingAddress = null
        budget.clear()
        publish(Sample(false, null, "Bluetooth signal monitoring is off.", null))
    }

    private fun refresh() {
        if (!running) return
        // Available outputs track physical attachment only. They never nominate the active route.
        val present = HandsFreeBluetoothRoutePolicy.inspectPresence(runCatching {
            audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.map(::output)
        }.getOrNull())
        present?.let(budget::observePresent)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            closeGatt()
            samplingAddress = null
            publish(Sample(false, null, "Bluetooth signal monitoring is unavailable on this Android version.", null))
            return
        }
        // This is the anticipated system media route, not a claim about another app's override.
        val outputs = runCatching {
            audioManager?.getAudioDevicesForAttributes(mediaAttributes)?.map(::output)
        }.getOrNull()
        val communication = runCatching {
            val manager = audioManager ?: return@runCatching HandsFreeBluetoothRoutePolicy.select(null)
            val device = manager.communicationDevice
            if (device == null) HandsFreeBluetoothRoutePolicy.select(
                listOf(HandsFreeBluetoothRoutePolicy.Output(bluetooth = false, address = ""))
            ) else HandsFreeBluetoothRoutePolicy.select(listOf(output(device)))
        }.getOrElse { HandsFreeBluetoothRoutePolicy.select(null) }
        val selected = HandsFreeBluetoothRoutePolicy.resolve(
            media = HandsFreeBluetoothRoutePolicy.select(outputs),
            communication = communication,
            present = present,
            trackedAddress = trackedAddress
        )
        val connected = selected.route == HandsFreeBluetoothRoutePolicy.Route.BLUETOOTH
        val routeKnown = selected.route != HandsFreeBluetoothRoutePolicy.Route.UNKNOWN
        val address = selected.address
        samplingAddress = address
        if (gattAddress?.let { !HandsFreeBluetoothRoutePolicy.retainProbe(it, address, present) } == true) {
            closeGatt()
        }
        if (!hasBluetoothPermission()) {
            closeGatt()
            samplingAddress = null
            publish(Sample(false, null, "Nearby devices permission is needed to read the Bluetooth signal.", null))
            return
        }
        if (address == null) {
            // Hold the existing client through phone/unknown routing. No RSSI is
            // requested or published until its exact route is confirmed again.
            publish(Sample(connected, null, selected.status, null, routeKnown))
            return
        }
        if (trackedAddress != address) {
            trackedAddress = address
            unavailableStatus = "Bluetooth audio device detected; signal strength unavailable."
        }
        if (gattConnected) requestRssi()
        else if (gatt == null) connect(address)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION") // Public API available across supported Android versions.
    private fun connect(address: String) {
        val device = runCatching {
            bluetoothManager?.adapter?.takeIf { it.isEnabled }?.getRemoteDevice(address)
        }.getOrNull()
        if (device == null) {
            publishUnknown("Bluetooth signal is unavailable; Bluetooth is off or access is unavailable.")
            return
        }
        val type = runCatching { device.type }.getOrNull()
        if (type != BluetoothDevice.DEVICE_TYPE_LE && type != BluetoothDevice.DEVICE_TYPE_DUAL) {
            publishUnknown("Bluetooth audio device detected; signal strength is not available through this connection.")
            return
        }
        if (!budget.take(address)) {
            publishUnknown(if (budget.exhausted(address)) EXHAUSTED_STATUS else unavailableStatus)
            return
        }
        val token = ++generation
        publishUnknown("Bluetooth audio device detected; checking signal strength.")
        // A callback may end the owning session before native resources are opened.
        if (!running || generation != token || samplingAddress != address) return
        gattAddress = address
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(client: BluetoothGatt, status: Int, newState: Int) {
                handler.post {
                    if (!isCurrent(client, token)) return@post
                    if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                        fail("Bluetooth audio device detected; signal reader connection unavailable.")
                    } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                        connectionTimeout?.let(handler::removeCallbacks)
                        connectionTimeout = null
                        gattConnected = true
                        requestRssi()
                    }
                }
            }

            override fun onReadRemoteRssi(client: BluetoothGatt, rssi: Int, status: Int) {
                handler.post {
                    if (!isCurrent(client, token) || !readPending) return@post
                    readTimeout?.let(handler::removeCallbacks)
                    readTimeout = null
                    readPending = false
                    if (status != BluetoothGatt.GATT_SUCCESS || !HandsFreeBluetoothRoutePolicy.validLeRssi(rssi)) {
                        fail("Bluetooth audio device detected; signal-strength measurement unavailable.")
                    } else {
                        budget.markSuccessful(address)
                        if (samplingAddress == address) {
                            publish(Sample(true, rssi, "Bluetooth LE signal: $rssi dBm (selected audio route).",
                                SystemClock.elapsedRealtime(), routeKnown = true))
                        }
                    }
                }
            }
        }
        gatt = runCatching {
            device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull()
        if (gatt == null) {
            fail("Bluetooth audio device detected; signal reader could not start.")
            return
        }
        connectionTimeout = Runnable {
            if (running && generation == token && !gattConnected) {
                fail("Bluetooth audio device detected; signal strength unavailable (check timed out).")
            }
        }.also { handler.postDelayed(it, CONNECTION_TIMEOUT_MS) }
    }

    @SuppressLint("MissingPermission")
    private fun requestRssi() {
        val client = gatt ?: return
        if (!running || !gattConnected || readPending || samplingAddress == null || samplingAddress != gattAddress) return
        val now = SystemClock.elapsedRealtime()
        if (lastReadRequestedAt?.let { now - it < SAMPLE_INTERVAL_MS } == true) return
        lastReadRequestedAt = now
        readPending = true
        val token = generation
        if (!runCatching { client.readRemoteRssi() }.getOrDefault(false)) {
            fail("Bluetooth audio device detected; signal-strength reading unavailable.")
            return
        }
        readTimeout = Runnable {
            if (isCurrent(client, token) && readPending) {
                fail("Bluetooth audio device detected; signal strength unavailable (reading timed out).")
            }
        }.also { handler.postDelayed(it, READ_TIMEOUT_MS) }
    }

    private fun fail(status: String) {
        val failedAddress = gattAddress
        closeGatt()
        unavailableStatus = if (failedAddress?.let(budget::exhausted) == true) EXHAUSTED_STATUS else status
        // A retained client can fail while phone audio is selected. Re-read the
        // route instead of publishing a Bluetooth sample for that phone route.
        refresh()
    }

    @SuppressLint("MissingPermission")
    private fun closeGatt() {
        generation += 1L
        connectionTimeout?.let(handler::removeCallbacks)
        readTimeout?.let(handler::removeCallbacks)
        connectionTimeout = null
        readTimeout = null
        readPending = false
        lastReadRequestedAt = null
        gattConnected = false
        val old = gatt
        gatt = null
        gattAddress = null
        runCatching { old?.disconnect() }
        runCatching { old?.close() }
    }

    private fun hasBluetoothPermission(): Boolean = runCatching {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_CONNECT
            else Manifest.permission.BLUETOOTH
        appContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun isCurrent(client: BluetoothGatt, token: Long): Boolean =
        running && generation == token && gatt === client

    private fun publishUnknown(status: String) = publish(Sample(true, null, status, null, routeKnown = true))

    private fun publish(sample: Sample) {
        if (sample == lastSample) return
        lastSample = sample
        onChanged(sample)
    }

    private fun checkMainThread() = check(Looper.myLooper() == handler.looper) {
        "Bluetooth signal monitoring must run on the main thread."
    }

    private fun output(device: AudioDeviceInfo) = HandsFreeBluetoothRoutePolicy.Output(
        bluetooth = isBluetooth(device),
        address = device.address,
        known = device.type != AudioDeviceInfo.TYPE_UNKNOWN
    )

    private fun isBluetooth(device: AudioDeviceInfo): Boolean = when (device.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_HEARING_AID -> true
        else -> (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET || device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && device.type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
    }

    private companion object {
        const val SAMPLE_INTERVAL_MS = 5_000L
        const val CONNECTION_TIMEOUT_MS = 10_000L
        const val READ_TIMEOUT_MS = 3_000L
        const val EXHAUSTED_STATUS = "Bluetooth audio device detected; signal strength unavailable. Restart hands-free to retry."
    }
}
