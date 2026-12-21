package com.praveen.ridernotes.recording

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock

/** Pocket detection remains registered until the listening session ends. */
internal class HandsFreePocketMonitor(
    context: Context,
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
                apply(policy.screenChanged(powerManager.isInteractive, SystemClock.elapsedRealtime()))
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
                        policy.proximity(value, proximity.maximumRange, measuredAt, now, powerManager.isInteractive)
                    }
                    Sensor.TYPE_LIGHT -> {
                        if (event.timestamp <= lastLightNanos) return
                        lastLightNanos = event.timestamp
                        policy.light(value, measuredAt, now, powerManager.isInteractive)
                    }
                    else -> return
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
        apply(policy.start(
            enabled = true,
            sensorsAvailable = true,
            screenInteractive = powerManager.isInteractive,
            nowElapsedMs = registeredAtNanos / NANOS_PER_MS
        ))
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

    private fun apply(update: HandsFreePocketPolicy.Update) {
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
                acquireWakeLock((remaining + WAKE_LOCK_MARGIN_MS).coerceAtMost(MAX_WAKE_LOCK_MS))
                handler.postDelayed(callback, remaining)
            }
        }
        // A scheduled debounce already owns the lock. Before the debounce,
        // allow a short acquisition window for delayed non-wakeup readings.
        if (running && hasNonWakeSensor && deadline == null) {
            when (update.sensorWindow) {
                HandsFreePocketPolicy.SensorWindow.START -> {
                    releaseWakeLock()
                    acquireWakeLock(MAX_WAKE_LOCK_MS)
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

    private fun acquireWakeLock(timeoutMs: Long) {
        debounceWakeLock = runCatching {
            power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "${context.packageName}:pocket-check")?.apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
        }.getOrNull()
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
        private const val WAKE_LOCK_MARGIN_MS = 1_000L
        private const val MAX_WAKE_LOCK_MS = 5_000L
    }
}
