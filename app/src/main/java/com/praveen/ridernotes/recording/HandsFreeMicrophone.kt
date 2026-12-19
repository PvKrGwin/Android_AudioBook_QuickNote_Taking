package com.praveen.ridernotes.recording

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.MicrophoneInfo
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import android.os.Build
import com.praveen.ridernotes.voice.VoiceSignatureRoute

/** Provides idle command audio without storing it. Callbacks run on the reader thread. */
internal class HandsFreeMicrophone(
    private val context: Context,
    private val onPcm: (ShortArray, Int) -> Unit,
    private val onReady: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onClosed: () -> Unit,
    private val onRoute: (String) -> Unit = {},
    private val echoCancelled: Boolean = true,
    private val preferBluetoothWake: Boolean = false,
    private val onStereoWake: ((ShortArray, ShortArray, Int, Int) -> Unit)? = null
) : AutoCloseable {
    private val lock = Any()
    private class StereoUnavailable(message: String) : Exception(message)
    private var stereoFallback: String? = null // Reader-owned, once per capture.

    private fun wantsStereo(request: HandsFreeMicrophoneRoute.Request?) =
        onStereoWake != null && !preferBluetoothWake && stereoFallback == null && request?.commandInput == false

    private inline fun <T> hardwareRead(stereo: Boolean, block: () -> T): T = try {
        block()
    } catch (error: Exception) {
        if (!stereo) throw error
        throw StereoUnavailable(error.message ?: error.javaClass.simpleName)
    }

    private fun verifyArray(audio: AudioRecord): WakeArrayInput.PairInfo = hardwareRead(true) {
        check(audio.sampleRate == SAMPLE_RATE) { "Unexpected stereo sample rate" }
        val mappings = audio.activeMicrophones.flatMap { mic ->
            val position = mic.position.takeUnless { it == MicrophoneInfo.POSITION_UNKNOWN }?.let {
                WakeArrayInput.Position(it.x.toDouble(), it.y.toDouble(), it.z.toDouble())
            }
            mic.channelMapping.map { entry ->
                WakeArrayInput.Mapping(mic.description.orEmpty().trim(), entry.first,
                    entry.second == MicrophoneInfo.CHANNEL_MAPPING_DIRECT,
                    mic.type == AudioDeviceInfo.TYPE_BUILTIN_MIC, position,
                    mic.group.takeUnless { it == MicrophoneInfo.GROUP_UNKNOWN },
                    mic.indexInTheGroup.takeUnless { it == MicrophoneInfo.INDEX_IN_THE_GROUP_UNKNOWN },
                    mic.id.takeIf { it > 0 })
            }
        }
        WakeArrayInput.checkPair(audio.channelCount, mappings)
    }

    @Volatile
    private var closing = false
    private var started = false
    private var input: AudioRecord? = null
    private var communicationRouteRequested = false
    private val routing = HandsFreeMicrophoneRoute(ROUTE_TIMEOUT_MS, preferBluetoothWake)
    private val speakerFilterFallback = HandsFreeSpeakerFilterFallback()
    private var captureFinished = false
    private var readyAnnounced = false // Reader-thread-owned across native input changes.

    /** Verified phone input and phone-speaker media evidence, refreshed off main. */
    @Volatile var speakerPlaybackActive: Boolean = false
        private set
    // Set only after this capture observes matching routed PCM.
    @Volatile var signatureRoute: VoiceSignatureRoute? = null
        private set

    fun start() {
        synchronized(lock) {
            check(!started && !closing) { "Hands-free microphone has already been used." }
            Thread(::capture, "RiderHandsFreeMicrophone").start()
            started = true
        }
    }

    /** A command may use the headset; pocket listening also retains it between commands. */
    fun requestCommandInput(onReady: () -> Unit): Boolean = synchronized(lock) {
        if (closing || captureFinished) false
        else routing.request(commandInput = true, onReady = onReady) != null
    }

    /** Completion follows verified PCM on this capture's idle input, or full native cleanup. */
    fun releaseCommandInput(onReleased: (() -> Unit)? = null) {
        val finished = synchronized(lock) {
            if (captureFinished) true else {
                routing.request(commandInput = false, onReady = onReleased)
                false
            }
        }
        if (finished) onReleased?.invoke()
    }

    /** Stops native capture without waiting on the service's main thread. */
    override fun close() {
        val active = synchronized(lock) {
            if (closing) return
            closing = true
            routing.request(commandInput = false)
            input
        } ?: return
        Thread({
            synchronized(active) { stopInput(active) }
        }, "RiderHandsFreeMicrophoneStop").start()
    }

    @SuppressLint("MissingPermission")
    private fun capture() {
        var failure: String? = null
        val manager = context.getSystemService(AudioManager::class.java)
        try {
            if (closing) return
            val phoneMic = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.isSource && it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            check(preferBluetoothWake || phoneMic != null) { "No built-in phone microphone is available." }
            val minimumBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            check(minimumBuffer > 0) { "The microphone does not support hands-free audio." }
            while (!closing) {
                // A headset connection can change while the six-hour session is
                // active. Rebuild only the native input when filter eligibility changes.
                val speakerFilters = useSpeakerFilters(manager)
                val stereo = wantsStereo(routing.current())
                var settingUp = true
                var recorder: AudioRecord? = null
                var echoCanceler: AcousticEchoCanceler? = null
                var noiseSuppressor: NoiseSuppressor? = null
                try {
                    val mask = if (stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
                    val buffer = if (stereo) AudioRecord.getMinBufferSize(
                        SAMPLE_RATE, mask, AudioFormat.ENCODING_PCM_16BIT
                    ) else minimumBuffer
                    check(buffer > 0) { "16 kHz stereo unsupported" }
                    val channels = if (stereo) 2 else 1
                    val audio = AudioRecord.Builder()
                        // Keep the recognition preset even with speaker filters. The
                        // communication preset can select vendor VoIP audio processing.
                        .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setSampleRate(SAMPLE_RATE)
                                .setChannelMask(mask)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .build()
                        )
                        .setBufferSizeInBytes(maxOf(buffer, CHUNK_SAMPLES * channels * Short.SIZE_BYTES * 4))
                        .build()
                    recorder = audio
                    check(audio.state == AudioRecord.STATE_INITIALIZED) { "The microphone could not initialize." }
                    val initialInput = if (preferBluetoothWake) {
                        preferBluetooth(manager, audio) ?: error(BLUETOOTH_WAKE_UNAVAILABLE)
                    } else preferPhone(manager, audio, phoneMic)
                    if (speakerFilters) {
                        echoCanceler = enableInputFilter(AcousticEchoCanceler::isAvailable) {
                            AcousticEchoCanceler.create(audio.audioSessionId)
                        }
                        noiseSuppressor = enableInputFilter(NoiseSuppressor::isAvailable) {
                            NoiseSuppressor.create(audio.audioSessionId)
                        }
                    }
                    synchronized(lock) {
                        if (closing) return
                        input = audio
                    }
                    try {
                        audio.startRecording()
                        check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            "The microphone could not start."
                        }
                    } catch (error: IllegalStateException) {
                        // Only a filter-associated start failure receives this retry.
                        // The finally block releases this recorder and both effects
                        // before retrying once on the same recognition preset.
                        if (!closing && !stereo && speakerFilterFallback.onStartFailure(
                                filtersAttached = echoCanceler != null || noiseSuppressor != null
                            )) {
                            android.util.Log.w("RiderHandsFree", "Retrying microphone without speaker filters", error)
                            continue
                        }
                        throw error
                    }
                    // Report what the platform accepts after capture starts, not just
                    // whether an effect class is advertised. This is not an acoustic test.
                    val filterStatus = when {
                        speakerFilters -> inputFilterStatus("AEC", echoCanceler) + " · " +
                            inputFilterStatus("NS", noiseSuppressor)
                        speakerFilterFallback.disabled -> "speaker filters disabled after start failure"
                        !echoCancelled -> "speaker filters off"
                        else -> "speaker filters bypassed for external audio"
                    }
                    val fallback = stereoFallback?.let { " · Array unavailable ($it) · mono fallback" }.orEmpty()
                    val effects = " · recognition source · $filterStatus$fallback"
                    settingUp = false
                    readMicrophone(manager, audio, phoneMic, initialInput, effects, speakerFilters, stereo)
                } catch (error: Exception) {
                    // Only recorder setup or explicitly marked hardware failures
                    // may switch modes. Reader callbacks follow normal failure handling.
                    if (!stereo || (!settingUp && error !is StereoUnavailable)) throw error
                    if (closing) return
                    stereoFallback = error.message ?: error.javaClass.simpleName
                    android.util.Log.w("RiderHandsFree", "Stereo wake failed, using mono", error)
                } finally {
                    speakerPlaybackActive = false
                    signatureRoute = null
                    synchronized(lock) { input = null }
                    recorder?.let { audio ->
                        synchronized(audio) {
                            stopInput(audio)
                            runCatching { echoCanceler?.release() }
                            runCatching { noiseSuppressor?.release() }
                            runCatching { audio.release() }
                        }
                    }
                    releaseRoute(manager)
                }
            }
        } catch (error: LinkageError) {
            android.util.Log.e("RiderHandsFree", "Native recognition initialization failed", error)
            failure = "Recognition native library error: ${error.javaClass.simpleName}: ${error.message}"
        } catch (error: Exception) {
            android.util.Log.e("RiderHandsFree", "Hands-free capture failed", error)
            failure = "Hands-free error: ${error.javaClass.simpleName}: ${error.message ?: "Unknown error"}"
        } finally {
            releaseRoute(manager)
            val released = synchronized(lock) {
                input = null
                captureFinished = true
                routing.finish()
            }
            released.forEach { runCatching { it() } }
            try {
                if (!closing) failure?.let(onFailure)
            } finally {
                onClosed()
            }
        }
    }

    private fun <T : AudioEffect> enableInputFilter(available: () -> Boolean, create: () -> T?): T? {
        if (!runCatching(available).getOrDefault(false)) return null
        val effect = runCatching(create).getOrNull() ?: return null
        val enabled = runCatching {
            effect.hasControl() && effect.setEnabled(true) == AudioEffect.SUCCESS && effect.enabled
        }.getOrDefault(false)
        if (enabled) return effect
        runCatching { effect.release() }
        return null
    }

    private fun inputFilterStatus(label: String, effect: AudioEffect?): String = when {
        effect == null -> "$label unavailable on this input"
        runCatching { effect.hasControl() && effect.enabled }.getOrDefault(false) -> "$label enabled (reported)"
        else -> "$label not enabled"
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
            // Cancel our accepted request even before Android finishes connecting.
            // Actual note recording starts only after this capture's onClosed.
            runCatching { manager.clearCommunicationDevice() }
        }
        communicationRouteRequested = false
    }

    private fun preferPhone(manager: AudioManager, audio: AudioRecord, phoneMic: AudioDeviceInfo?): AudioDeviceInfo {
        releaseRoute(manager)
        val device = checkNotNull(phoneMic) { "No built-in phone microphone is available." }
        check(audio.setPreferredDevice(device)) { "The phone microphone could not be selected." }
        return device
    }

    private fun preferBluetooth(manager: AudioManager, audio: AudioRecord): AudioDeviceInfo? {
        releaseRoute(manager)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val inputs = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.isSource && isBluetooth(it) }
        val outputs = manager.availableCommunicationDevices.filter { isBluetooth(it) }
        fun device(info: AudioDeviceInfo) = HandsFreeBluetoothCommandRoute.Device(
            info.id, info.type, runCatching { info.address }.getOrDefault("")
        )
        val selection = HandsFreeBluetoothCommandRoute.select(
            inputs.map(::device), outputs.map(::device),
            selectedMediaOutputs(manager)?.filter(::isBluetoothMedia)?.map(::device)
        ) ?: return null
        val bluetooth = inputs.first { it.id == selection.inputId }
        val output = outputs.first { it.id == selection.outputId }
        communicationRouteRequested = runCatching { manager.setCommunicationDevice(output) }.getOrDefault(false)
        if (communicationRouteRequested &&
            runCatching { audio.setPreferredDevice(bluetooth) }.getOrDefault(false)) return bluetooth
        releaseRoute(manager)
        return null
    }

    private fun selectedMediaOutputs(manager: AudioManager): List<AudioDeviceInfo>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) runCatching {
            manager.getAudioDevicesForAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
            ).takeIf { it.isNotEmpty() }
        }.getOrNull() else null

    private fun isBluetoothMedia(device: AudioDeviceInfo): Boolean =
        device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || isBluetooth(device) ||
            device.type == AudioDeviceInfo.TYPE_HEARING_AID ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && device.type == AudioDeviceInfo.TYPE_BLE_BROADCAST)

    private fun useSpeakerFilters(manager: AudioManager): Boolean {
        if (preferBluetoothWake || speakerFilterFallback.disabled) return false
        val outputs = selectedMediaOutputs(manager) ?: manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val externalOutput = outputs.any { device ->
            isBluetoothMedia(device) ||
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET || device.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                device.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }
        // Keep a pending Bluetooth turn free of speaker filters while its temporary
        // output is connecting or clearing; otherwise rebuilding could oscillate.
        val bluetoothCommand = routing.current()?.bluetoothAllowed == true && bluetoothInput(manager) != null
        return useHandsFreeSpeakerFilters(echoCancelled, externalOutput, bluetoothCommand)
    }

    private fun readMicrophone(manager: AudioManager, audio: AudioRecord, phoneMic: AudioDeviceInfo?,
                               initialInput: AudioDeviceInfo, effects: String, speakerFilters: Boolean,
                               stereo: Boolean) {
        val samples = ShortArray(CHUNK_SAMPLES)
        val right = if (stereo) ShortArray(CHUNK_SAMPLES) else null
        val raw = if (stereo) ShortArray(CHUNK_SAMPLES * 2) else samples
        val health = if (stereo) WakeArrayInput.SignalCheck() else null
        var pair: WakeArrayInput.PairInfo? = null
        var verifyAt = 0L
        var applied: HandsFreeMicrophoneRoute.Request? = null
        var preferred = initialInput
        var recheckAt = 0L
        var speakerMediaActive = false
        var lastRouteId: Int? = null
        val recovery = HandsFreeMicrophoneRecovery(ROUTE_TIMEOUT_MS, allowPhoneFallback = !preferBluetoothWake)
        while (!closing) {
            val request = routing.current() ?: return
            // Reopen with the appropriate channel mask on every wake/command
            // transition. Never send the Bluetooth route through the array.
            if (stereo != wantsStereo(request)) return
            if (applied !== request) {
                signatureRoute = null
                if (useSpeakerFilters(manager) != speakerFilters) return
                val selected = synchronized(lock) {
                    if (closing || !routing.isCurrent(request)) return@synchronized null
                    if (preferBluetoothWake && communicationRouteRequested && isBluetooth(preferred)) {
                        // Idle and command stages share this strict headset input.
                        // Renew their callback token without tearing down SCO.
                        preferred
                    } else {
                        (if (request.bluetoothAllowed) preferBluetooth(manager, audio) else null)
                            ?: run {
                                check(request.allowPhoneFallback) { BLUETOOTH_WAKE_UNAVAILABLE }
                                hardwareRead(stereo) { preferPhone(manager, audio, phoneMic) }
                            }
                    }
                } ?: continue
                preferred = selected
                applied = request
                routing.selected(request, if (isBluetooth(selected)) HandsFreeMicrophoneRoute.Input.BLUETOOTH
                    else HandsFreeMicrophoneRoute.Input.PHONE, SystemClock.elapsedRealtime())
            }
            // A disconnected device must not trap this reader inside a native
            // blocking read, preventing the route/audio deadline from advancing.
            val routeBeforeRead = hardwareRead(stereo) { audio.routedDevice?.id }
            val shorts = hardwareRead(stereo) { audio.read(raw, 0, raw.size, AudioRecord.READ_NON_BLOCKING) }
            if (stereo && (shorts < 0 || shorts % 2 != 0))
                throw StereoUnavailable("Invalid stereo read ($shorts)")
            val count = if (stereo) shorts / 2 else shorts
            if (closing) return
            check(count >= 0) { "The microphone stopped supplying audio ($count)." }
            // Yield for every empty read, including the missing-route branches.
            if (count == 0) SystemClock.sleep(10L)
            if (closing) return
            val now = SystemClock.elapsedRealtime()
            if (now >= recheckAt) {
                if (useSpeakerFilters(manager) != speakerFilters) return
                // Use confirmed selected output on Android 13+. The legacy path
                // conservatively uses the existing speaker-filter eligibility.
                val outputs = selectedMediaOutputs(manager)
                val phoneSpeaker = outputs?.let { it.isNotEmpty() && it.all { device ->
                    device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } } ?: speakerFilters
                speakerMediaActive = echoCancelled && phoneSpeaker &&
                    runCatching { manager.isMusicActive }.getOrDefault(false)
                recheckAt = now + ROUTE_RECHECK_MS
            }
            val route = hardwareRead(stereo) { audio.routedDevice }
            val matchesInput = routeBeforeRead == preferred.id && route?.id == preferred.id
            when (routing.observe(request, now, matchesInput, count)) {
                HandsFreeMicrophoneRoute.Action.STALE -> continue
                HandsFreeMicrophoneRoute.Action.FALLBACK_PHONE -> {
                    check(request.allowPhoneFallback) { BLUETOOTH_WAKE_UNAVAILABLE }
                    preferred = preferPhone(manager, audio, phoneMic)
                    lastRouteId = null
                    onRoute("Bluetooth command mic unavailable · trying phone mic$effects")
                    continue
                }
                HandsFreeMicrophoneRoute.Action.FAIL -> {
                    if (stereo) throw StereoUnavailable("Stereo phone route unavailable")
                    error(if (preferBluetoothWake) BLUETOOTH_WAKE_UNAVAILABLE
                        else "Hands-free phone microphone route unavailable.")
                }
                HandsFreeMicrophoneRoute.Action.WAIT -> Unit
                HandsFreeMicrophoneRoute.Action.READY -> Unit
            }
            // Startup keeps its existing bound. Once ready, a disappearing route
            // or repeated zero reads must also recover or close, rather than leave
            // an apparently active session with no audio reaching the detector.
            if (readyAnnounced) {
                when (recovery.observe(now, matchesInput, count)) {
                    HandsFreeMicrophoneRecovery.Action.CONTINUE -> Unit
                    HandsFreeMicrophoneRecovery.Action.RETRY_PHONE -> {
                        if (closing) return
                        if (stereo) throw StereoUnavailable("Stereo microphone audio interrupted")
                        preferred = preferPhone(manager, audio, phoneMic)
                        routing.selected(request, HandsFreeMicrophoneRoute.Input.PHONE, now)
                        lastRouteId = null
                        onRoute("Microphone audio interrupted · trying phone mic$effects")
                        continue
                    }
                    HandsFreeMicrophoneRecovery.Action.FAIL ->
                        error(if (preferBluetoothWake) BLUETOOTH_WAKE_UNAVAILABLE
                            else "Hands-free microphone audio did not recover. Start hands-free listening again.")
                }
            }
            if (!matchesInput || route == null || count <= 0 || !routing.isCurrent(request)) {
                if (!matchesInput) verifyAt = 0L
                speakerPlaybackActive = false
                signatureRoute = null
                continue
            }
            if (stereo) {
                if (route.type != AudioDeviceInfo.TYPE_BUILTIN_MIC)
                    throw StereoUnavailable("Unexpected stereo input")
                if (pair == null || now >= verifyAt) {
                    val mapped = verifyArray(audio)
                    if (pair != null && pair != mapped)
                        throw StereoUnavailable("Active microphone mapping changed")
                    pair = mapped
                    verifyAt = now + ROUTE_RECHECK_MS
                }
                val secondary = checkNotNull(right)
                for (i in 0 until count) {
                    samples[i] = raw[2 * i]
                    secondary[i] = raw[2 * i + 1]
                }
                health?.observe(samples, secondary, count)?.let { throw StereoUnavailable(it) }
            }
            signatureRoute = when {
                isBluetooth(route) -> VoiceSignatureRoute.HEADSET
                route.type == AudioDeviceInfo.TYPE_BUILTIN_MIC -> VoiceSignatureRoute.PHONE
                else -> null
            }
            speakerPlaybackActive = speakerMediaActive && route.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
            if (route.id != lastRouteId) {
                lastRouteId = route.id
                onRoute((if (isBluetooth(route)) "Bluetooth mic: " + route.productName
                    else if (route.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) "Phone mic"
                    else "Microphone: " + route.productName) + effects + pair?.let {
                    " · Array active · 2 direct channels · ±${it.maxLagSamples} samples" +
                        if (it.knownSpacing) "" else " (spacing unavailable)"
                }.orEmpty())
            }
            if (!readyAnnounced) {
                readyAnnounced = true
                onReady()
            }
            routing.takeReadyCallbacks(request).forEach { it() }
            if (!closing && routing.isCurrent(request)) {
                if (stereo) checkNotNull(onStereoWake)(samples, checkNotNull(right), count, checkNotNull(pair).maxLagSamples)
                else onPcm(samples, count)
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
        const val BLUETOOTH_WAKE_UNAVAILABLE = "Bluetooth microphone unavailable for pocket listening. Start hands-free listening again."
    }
}

/** One phone retry when allowed; strict Bluetooth capture fails at the first audio-gap bound. */
internal class HandsFreeMicrophoneRecovery(
    private val timeoutMs: Long,
    private val allowPhoneFallback: Boolean = true
) {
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
        if (!allowPhoneFallback || phoneRetried) return Action.FAIL
        phoneRetried = true
        gapStartedAt = nowMs
        return Action.RETRY_PHONE
    }
}
