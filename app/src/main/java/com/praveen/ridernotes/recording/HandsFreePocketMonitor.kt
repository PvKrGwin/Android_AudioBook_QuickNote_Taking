package com.praveen.ridernotes.recording

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock

/** Pocket detection remains registered until the listening session ends. */
internal class HandsFreePocketMonitor(
    context: Context,
    private val pocketHeadset: HandsFreePocketHeadsetSelection,
    private val onChanged: (HandsFreePocketState) -> Unit
) {
    private val context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val policy = HandsFreePocketPolicy()
    private var running = false
    private var generation = 0L
    private var listener: SensorEventListener? = null
    private var recheck: SensorRecheck? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var scheduledCheck: Runnable? = null
    private var scheduledAt: Long? = null
    private var debounceWakeLock: PowerManager.WakeLock? = null
    private var hasNonWakeSensor = false

    var state = HandsFreePocketState(HandsFreePocketStatus.DISABLED)
        private set

    fun start(enabled: Boolean, screenOffOnly: Boolean = false) = onMain {
        if (!enabled) {
            stopOnMain()
            return@onMain
        }
        if (running) return@onMain
        releaseResources()
        val powerManager = power
        if (powerManager == null) {
            unavailable("Pocket detection is unavailable on this device.")
            return@onMain
        }
        val owner = ++generation
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (!running || owner != generation) return
                // Read the current display state rather than a delayed intent.
                // Publishing a pocket transition can synchronously start the first
                // audio scan and stop the optional signal reader. Save the route first.
                val selected = if (!powerManager.isInteractive && intent?.action == Intent.ACTION_SCREEN_OFF)
                    checkScreenOffRoute(owner) else null
                if (selected != null) bluetoothSelected(selected)
                else apply(policy.screenChanged(powerManager.isInteractive, SystemClock.elapsedRealtime()))
            }
        }
        screenReceiver = receiver
        val screenRegistered = runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                this.context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                this.context.registerReceiver(receiver, filter)
            }
            true
        }.getOrDefault(false)
        if (!screenRegistered) {
            unavailable("Screen monitoring could not be started. Listening continues.")
            return@onMain
        }
        if (screenOffOnly) {
            running = true
            if (!powerManager.isInteractive) checkScreenOffRoute(owner)
            apply(policy.start(
                enabled = true,
                sensorsAvailable = false,
                screenInteractive = powerManager.isInteractive,
                nowElapsedMs = SystemClock.elapsedRealtime(),
                screenOffOnly = true
            ))
            return@onMain
        }
        val manager = sensors
        if (manager == null) {
            unavailable("Pocket sensors are unavailable on this device.")
            return@onMain
        }
        val proximity = preferredSensor(manager, Sensor.TYPE_PROXIMITY)
        val light = preferredSensor(manager, Sensor.TYPE_LIGHT)
        if (proximity == null || light == null) {
            unavailable("Pocket detection needs both proximity and light sensors; one or both are unavailable.")
            return@onMain
        }
        if (!proximity.maximumRange.isFinite() || proximity.maximumRange <= 0f) {
            unavailable("The proximity sensor does not report a usable range.")
            return@onMain
        }

        val registeredAtNanos = SystemClock.elapsedRealtimeNanos()
        var lastProximityNanos = Long.MIN_VALUE
        var lastLightNanos = Long.MIN_VALUE
        val sensorListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (!running || owner != generation) return
                val nowNanos = SystemClock.elapsedRealtimeNanos()
                // Do not mistake cached samples from before this registration
                // or queued callbacks from a former session for fresh evidence.
                if (event.timestamp < registeredAtNanos || event.timestamp > nowNanos) return
                val now = nowNanos / NANOS_PER_MS
                val measuredAt = event.timestamp / NANOS_PER_MS
                val value = event.values.firstOrNull() ?: Float.NaN
                val update = when (event.sensor.type) {
                    Sensor.TYPE_PROXIMITY -> {
                        if (event.timestamp <= lastProximityNanos) return
                        lastProximityNanos = event.timestamp
                        policy.proximity(value, event.sensor.maximumRange, measuredAt, now, powerManager.isInteractive)
                    }
                    Sensor.TYPE_LIGHT -> {
                        if (event.timestamp <= lastLightNanos) return
                        lastLightNanos = event.timestamp
                        policy.light(value, measuredAt, now, powerManager.isInteractive)
                    }
                    else -> return
                }
                // Whichever listener supplies a fresh sample first wins.
                recheck?.let {
                    if (event.sensor.type == it.type && event.timestamp >= it.startedAtNanos &&
                        value.isFinite() && value >= 0f) stopRecheck()
                }
                apply(update)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        listener = sensorListener
        val registered = runCatching {
            manager.registerListener(sensorListener, proximity, SensorManager.SENSOR_DELAY_NORMAL, handler) &&
                manager.registerListener(sensorListener, light, SensorManager.SENSOR_DELAY_NORMAL, handler)
        }.getOrDefault(false)
        if (!registered) {
            unavailable("Pocket sensors could not be started; listening continues.")
            return@onMain
        }
        hasNonWakeSensor = !proximity.isWakeUpSensor || !light.isWakeUpSensor
        running = true
        val selected = if (!powerManager.isInteractive) checkScreenOffRoute(owner) else null
        apply(policy.start(
            enabled = true,
            sensorsAvailable = true,
            screenInteractive = powerManager.isInteractive,
            nowElapsedMs = registeredAtNanos / NANOS_PER_MS
        ))
        if (selected != null && running && generation == owner) bluetoothSelected(selected)
    }

    fun bluetoothSelected(selected: Boolean) = onMain {
        val powerManager = power ?: return@onMain
        if (!running) return@onMain
        if (!selected) stopRecheck()
        apply(policy.bluetoothSelected(selected, powerManager.isInteractive, SystemClock.elapsedRealtime()))
    }

    // Signal monitoring is optional. Check only the selected output once on
    // screen-off, without enumerating connected devices or requesting a route.
    private fun checkScreenOffRoute(owner: Long): Boolean? {
        if (!running || generation != owner) return null
        val audio = context.getSystemService(AudioManager::class.java) ?: return null
        val communication = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            runCatching { audio.communicationDevice }.getOrNull() else null
        val outputs = when {
            communication != null && (communication.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                communication.type == AudioDeviceInfo.TYPE_BLE_HEADSET) -> listOf(communication)
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> null
            else -> runCatching {
                val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
                audio.getAudioDevicesForAttributes(media)
            }.getOrNull()
        }
        val routes = outputs?.map { device ->
            val bluetooth = when (device.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_HEARING_AID -> true
                else -> false
            }
            HandsFreeBluetoothRoutePolicy.Output(
                bluetooth = bluetooth,
                address = if (bluetooth) runCatching { device.address }.getOrNull().orEmpty() else "",
                known = device.type != AudioDeviceInfo.TYPE_UNKNOWN
            )
        }
        if (!running || generation != owner || power?.isInteractive != false) return null
        return pocketHeadset.screenOff(routes, SystemClock.elapsedRealtime())
    }

    fun stop() = onMain { stopOnMain() }

    private fun stopOnMain() {
        releaseResources()
        publish(policy.stop().state)
    }

    private fun preferredSensor(manager: SensorManager, type: Int): Sensor? = runCatching {
        manager.getDefaultSensor(type, true) ?: manager.getDefaultSensor(type)
    }.getOrNull()

    private fun unavailable(message: String) {
        releaseResources()
        publish(policy.start(true, false, true, SystemClock.elapsedRealtime(), message).state)
    }

    /** A separate registration leaves both normal on-change listeners intact. */
    private inner class SensorRecheck(val type: Int) : SensorEventListener, Runnable {
        private val owner = generation
        val startedAtNanos = SystemClock.elapsedRealtimeNanos()
        val lock = timedLock("pocket-recheck", RECHECK_MS + WAKE_LOCK_MARGIN_MS)

        override fun onSensorChanged(event: SensorEvent) {
            if (!running || generation != owner || recheck !== this || event.sensor.type != type ||
                event.timestamp < startedAtNanos) return
            // Share the normal monotonic filters, including timestamps from the
            // original listener. An alternate proximity sensor has its own range.
            listener?.onSensorChanged(event)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

        override fun run() {
            if (generation == owner && recheck === this) stopRecheck()
        }
    }

    private fun startRecheck(request: HandsFreePocketPolicy.Recheck) {
        val type = when (request) {
            HandsFreePocketPolicy.Recheck.NONE -> return
            HandsFreePocketPolicy.Recheck.PROXIMITY -> Sensor.TYPE_PROXIMITY
            HandsFreePocketPolicy.Recheck.LIGHT -> Sensor.TYPE_LIGHT
        }
        val manager = sensors ?: return
        if (!running || listener == null || recheck?.type == type || power?.isInteractive != false) return
        stopRecheck()
        val primary = preferredSensor(manager, type) ?: return
        val alternate = runCatching { manager.getDefaultSensor(type, !primary.isWakeUpSensor) }.getOrNull()
        val probe = SensorRecheck(type)
        recheck = probe
        val registered = listOfNotNull(alternate, primary).distinct().any { sensor ->
            (type != Sensor.TYPE_PROXIMITY || (sensor.maximumRange.isFinite() && sensor.maximumRange > 0f)) &&
                runCatching {
                    manager.registerListener(probe, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler)
                }.getOrDefault(false)
        }
        if (!registered || !handler.postDelayed(probe, RECHECK_MS)) stopRecheck()
    }

    private fun stopRecheck() {
        val probe = recheck ?: return
        recheck = null
        handler.removeCallbacks(probe)
        runCatching { sensors?.unregisterListener(probe) }
        runCatching { if (probe.lock?.isHeld == true) probe.lock.release() }
    }

    private fun apply(update: HandsFreePocketPolicy.Update) {
        if (update.sensorWindow == HandsFreePocketPolicy.SensorWindow.END) stopRecheck()
        else startRecheck(update.recheckSensor)
        val deadline = update.nextCheckAtElapsedMs
        if (deadline != scheduledAt) {
            cancelCheck()
            if (deadline != null && running) {
                val owner = generation
                val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                val callback = Runnable {
                    if (!running || owner != generation) return@Runnable
                    scheduledCheck = null
                    scheduledAt = null
                    releaseWakeLock()
                    // A screen broadcast may still be queued when the timer fires.
                    apply(policy.screenChanged(power?.isInteractive ?: true, SystemClock.elapsedRealtime()))
                }
                scheduledCheck = callback
                scheduledAt = deadline
                // A wake-up sensor event only keeps the CPU awake for its
                // callback. Keep this one debounce alive without a session lock.
                acquireWakeLock((remaining + WAKE_LOCK_MARGIN_MS).coerceAtMost(MAX_DEBOUNCE_LOCK_MS))
                handler.postDelayed(callback, remaining)
            }
        }
        // A scheduled debounce already owns the lock. Before the debounce,
        // allow a short acquisition window for delayed non-wakeup readings.
        if (running && hasNonWakeSensor && deadline == null) {
            when (update.sensorWindow) {
                HandsFreePocketPolicy.SensorWindow.START -> {
                    releaseWakeLock()
                    acquireWakeLock(ACQUISITION_LOCK_MS)
                }
                HandsFreePocketPolicy.SensorWindow.END -> releaseWakeLock()
                HandsFreePocketPolicy.SensorWindow.KEEP -> Unit
            }
        }
        val diagnostic = if (hasNonWakeSensor) update.state.diagnostic +
            " This device may delay proximity or light updates while the screen is off." else update.state.diagnostic
        publish(update.state.copy(diagnostic = diagnostic))
    }

    private fun publish(next: HandsFreePocketState) {
        if (next == state) return
        state = next
        onChanged(next)
    }

    private fun timedLock(tag: String, timeoutMs: Long): PowerManager.WakeLock? = runCatching {
        power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "${context.packageName}:$tag")?.apply {
            setReferenceCounted(false)
            acquire(timeoutMs)
        }
    }.getOrNull()

    private fun acquireWakeLock(timeoutMs: Long) {
        debounceWakeLock = timedLock("pocket-check", timeoutMs)
    }

    private fun releaseWakeLock() {
        val wakeLock = debounceWakeLock
        debounceWakeLock = null
        runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
    }

    private fun cancelCheck() {
        scheduledCheck?.let(handler::removeCallbacks)
        scheduledCheck = null
        scheduledAt = null
        releaseWakeLock()
    }

    private fun releaseResources() {
        running = false
        generation++
        cancelCheck()
        stopRecheck()
        listener?.let { runCatching { sensors?.unregisterListener(it) } }
        listener = null
        screenReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        screenReceiver = null
        hasNonWakeSensor = false
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == handler.looper) action() else handler.post { action() }
    }

    companion object {
        private const val NANOS_PER_MS = 1_000_000L
        private const val RECHECK_MS = 2_000L
        private const val WAKE_LOCK_MARGIN_MS = 1_000L
        private const val ACQUISITION_LOCK_MS = 5_000L
        private const val MAX_DEBOUNCE_LOCK_MS = HandsFreePocketPolicy.HEADSET_COVER_DELAY_MS + WAKE_LOCK_MARGIN_MS
    }
}
