package com.praveen.ridernotes.recording

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import android.os.Build

/** Provides idle command audio without storing it. Callbacks run on the reader thread. */
internal class HandsFreeMicrophone(
    private val context: Context,
    private val onPcm: (ShortArray, Int) -> Unit,
    private val onReady: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onClosed: () -> Unit,
    private val onRoute: (String) -> Unit = {},
    private val echoCancelled: Boolean = true
) : AutoCloseable {
    private val lock = Any()

    @Volatile
    private var closing = false
    private var started = false
    private var input: AudioRecord? = null
    private var communicationRouteRequested = false
    private var requestedCommunicationDeviceId: Int? = null
    private var selectedBluetoothId: Int? = null

    fun start() {
        synchronized(lock) {
            check(!started && !closing) { "Hands-free microphone has already been used." }
            Thread(::capture, "RiderHandsFreeMicrophone").start()
            started = true
        }
    }

    /** Stops native capture without waiting on the service's main thread. */
    override fun close() {
        val active = synchronized(lock) {
            if (closing) return
            closing = true
            input
        } ?: return
        Thread({
            synchronized(active) { stopInput(active) }
        }, "RiderHandsFreeMicrophoneStop").start()
    }

    @SuppressLint("MissingPermission")
    private fun capture() {
        var recorder: AudioRecord? = null
        var echoCanceler: AcousticEchoCanceler? = null
        var noiseSuppressor: NoiseSuppressor? = null
        var failure: String? = null
        try {
            if (closing) return
            val manager = context.getSystemService(AudioManager::class.java)
            val phoneMic = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.isSource && it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                ?: error("No built-in phone microphone is available.")
            val minimumBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            check(minimumBuffer > 0) { "The phone microphone does not support hands-free audio." }
            val audio = AudioRecord.Builder()
                .setAudioSource(if (echoCancelled) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minimumBuffer, CHUNK_SAMPLES * Short.SIZE_BYTES * 4))
                .build()
            recorder = audio
            check(audio.state == AudioRecord.STATE_INITIALIZED) { "The phone microphone could not initialize." }
            selectInput(manager, audio, phoneMic)
            // Some devices provide speaker echo cancellation for this capture session.
            if (echoCancelled) {
                echoCanceler = runCatching {
                    if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(audio.audioSessionId) else null
                }.getOrNull()
                runCatching { echoCanceler?.setEnabled(true) }
                noiseSuppressor = runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(audio.audioSessionId) else null }.getOrNull()
                runCatching { noiseSuppressor?.setEnabled(true) }
            }
            val source = if (echoCancelled) "communication" else "recognition"
            val effects = " · $source source · AEC " + (runCatching { echoCanceler?.enabled == true }.getOrDefault(false)) + " · NS " + (runCatching { noiseSuppressor?.enabled == true }.getOrDefault(false))
            synchronized(lock) {
                if (closing) return
                input = audio
            }
            audio.startRecording()
            check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "The phone microphone could not start."
            }
            readMicrophone(manager, audio, phoneMic, effects)
        } catch (error: LinkageError) {
            android.util.Log.e("RiderHandsFree", "Native recognition initialization failed", error)
            failure = "Recognition native library error: ${error.javaClass.simpleName}: ${error.message}"
        } catch (error: Exception) {
            android.util.Log.e("RiderHandsFree", "Hands-free capture failed", error)
            failure = "Hands-free error: ${error.javaClass.simpleName}: ${error.message ?: "Unknown error"}"
        } finally {
            synchronized(lock) { input = null }
            recorder?.let { audio ->
                synchronized(audio) {
                    stopInput(audio)
                    runCatching { echoCanceler?.release() }
                    runCatching { noiseSuppressor?.release() }
                    runCatching { audio.release() }
                }
            }
            releaseRoute(context.getSystemService(AudioManager::class.java))
            try {
                if (!closing) failure?.let(onFailure)
            } finally {
                onClosed()
            }
        }
    }

    private fun bluetoothInput(manager: AudioManager): AudioDeviceInfo? =
        manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
            it.isSource && isBluetooth(it)
        }

    private fun isBluetooth(device: AudioDeviceInfo): Boolean =
        device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    private fun releaseRoute(manager: AudioManager) {
        if (communicationRouteRequested && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // A later route selection can supersede this capture's request.
            runCatching {
                if (manager.communicationDevice?.id == requestedCommunicationDeviceId) {
                    manager.clearCommunicationDevice()
                }
            }
        }
        communicationRouteRequested = false
        requestedCommunicationDeviceId = null
    }

    private fun selectInput(manager: AudioManager, audio: AudioRecord, phoneMic: AudioDeviceInfo) {
        val bluetooth = bluetoothInput(manager)
        selectedBluetoothId = bluetooth?.id
        releaseRoute(manager)
        if (bluetooth != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val output = manager.availableCommunicationDevices.firstOrNull { isBluetooth(it) }
            if (output != null) {
                communicationRouteRequested = runCatching { manager.setCommunicationDevice(output) }.getOrDefault(false)
                requestedCommunicationDeviceId = output.id.takeIf { communicationRouteRequested }
                if (communicationRouteRequested &&
                    runCatching { audio.setPreferredDevice(bluetooth) }.getOrDefault(false)) return
                releaseRoute(manager)
            }
        }
        audio.setPreferredDevice(phoneMic)
    }

    private fun readMicrophone(manager: AudioManager, audio: AudioRecord, phoneMic: AudioDeviceInfo, effects: String) {
        val samples = ShortArray(CHUNK_SAMPLES)
        var routeDeadline = SystemClock.elapsedRealtime() + ROUTE_TIMEOUT_MS
        var ready = false
        var recheckAt = 0L
        var lastRouteId: Int? = null
        val recovery = HandsFreeMicrophoneRecovery(ROUTE_TIMEOUT_MS)
        while (!closing) {
            // A disconnected device must not trap this reader inside a native
            // blocking read, preventing the route/audio deadline from advancing.
            val count = audio.read(samples, 0, samples.size, AudioRecord.READ_NON_BLOCKING)
            if (closing) return
            check(count >= 0) { "The microphone stopped supplying audio ($count)." }
            // Yield for every empty read, including the missing-route branches.
            if (count == 0) SystemClock.sleep(10L)
            if (closing) return
            val now = SystemClock.elapsedRealtime()
            if (now >= recheckAt) {
                if (bluetoothInput(manager)?.id != selectedBluetoothId) {
                    selectInput(manager, audio, phoneMic)
                    routeDeadline = now + ROUTE_TIMEOUT_MS
                }
                if (communicationRouteRequested && now >= routeDeadline &&
                    audio.routedDevice?.let { isBluetooth(it) } != true) {
                    releaseRoute(manager)
                    audio.setPreferredDevice(phoneMic)
                }
                recheckAt = now + ROUTE_RECHECK_MS
            }
            val route = audio.routedDevice
            // Startup keeps its existing bound. Once ready, a disappearing route
            // or repeated zero reads must also recover or close, rather than leave
            // an apparently active session with no audio reaching the detector.
            if (ready) {
                when (recovery.observe(now, route != null, count)) {
                    HandsFreeMicrophoneRecovery.Action.CONTINUE -> Unit
                    HandsFreeMicrophoneRecovery.Action.RETRY_PHONE -> {
                        if (closing) return
                        releaseRoute(manager)
                        audio.setPreferredDevice(phoneMic)
                        routeDeadline = now + ROUTE_TIMEOUT_MS
                        lastRouteId = null
                        onRoute("Microphone audio interrupted · trying phone mic$effects")
                        continue
                    }
                    HandsFreeMicrophoneRecovery.Action.FAIL ->
                        error("Hands-free microphone audio did not recover. Start hands-free listening again.")
                }
            }
            if (route == null) {
                check(now < routeDeadline || ready) { "Hands-free microphone route unavailable." }
                continue
            }
            if (route.id != lastRouteId) {
                lastRouteId = route.id
                onRoute((if (isBluetooth(route)) "Bluetooth mic: " + route.productName
                    else if (route.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) "Phone mic"
                    else "Microphone: " + route.productName) + effects)
            }
            if (!ready) {
                ready = true
                onReady()
            }
            if (count > 0) {
                if (!closing) onPcm(samples, count)
            }
        }
    }

    private fun stopInput(audio: AudioRecord) {
        runCatching {
            if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop()
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val CHUNK_SAMPLES = 640
        const val ROUTE_TIMEOUT_MS = 3_000L
        const val ROUTE_RECHECK_MS = 500L
    }
}

/** One phone-mic retry per audio gap; only usable routed PCM restores the budget. */
internal class HandsFreeMicrophoneRecovery(private val timeoutMs: Long) {
    enum class Action { CONTINUE, RETRY_PHONE, FAIL }

    private var gapStartedAt: Long? = null
    private var phoneRetried = false

    init {
        require(timeoutMs > 0L)
    }

    fun observe(nowMs: Long, hasRoute: Boolean, sampleCount: Int): Action {
        if (hasRoute && sampleCount > 0) {
            gapStartedAt = null
            phoneRetried = false
            return Action.CONTINUE
        }
        val since = gapStartedAt ?: run {
            gapStartedAt = nowMs
            return Action.CONTINUE
        }
        if (nowMs - since < timeoutMs) return Action.CONTINUE
        if (phoneRetried) return Action.FAIL
        phoneRetried = true
        gapStartedAt = nowMs
        return Action.RETRY_PHONE
    }
}

