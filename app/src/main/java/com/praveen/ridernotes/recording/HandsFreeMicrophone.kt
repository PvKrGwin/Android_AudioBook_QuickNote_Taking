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
    private val pocketBluetoothAddress: String? = null,
    private val onStereoWake: ((ShortArray, ShortArray, Int, Int) -> Unit)? = null
) : AutoCloseable {
    private val lock = Any()
    private class StereoUnavailable(message: String) : Exception(message)
    private var arrayRoutes: WakeArrayRoutes? = null // Reader-owned, once per capture.

    @SuppressLint("MissingPermission")
    private fun discoverArray(manager: AudioManager, inputs: List<AudioDeviceInfo>): WakeArrayRoutes {
        val microphones = runCatching {
            manager.microphones.filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        }.getOrNull()
        val positioned = runCatching {
            microphones?.count { mic ->
                val p = mic.position
                p != MicrophoneInfo.POSITION_UNKNOWN && p.x.isFinite() && p.y.isFinite() && p.z.isFinite()
            }
        }.getOrNull()
        val ports = inputs.map { device ->
            WakeArrayRoutes.Port(
                runCatching { device.channelCounts.toList() }.getOrDefault(emptyList()),
                runCatching { device.sampleRates.toList() }.getOrDefault(emptyList()),
                runCatching { device.channelIndexMasks.toList() }.getOrDefault(emptyList())
            )
        }
        val raw = runCatching {
            manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)
                .equals("true", ignoreCase = true)
        }.getOrDefault(false)
        return WakeArrayRoutes(ports, raw, microphones?.size, positioned)
    }

    private fun arrayAttempt(request: HandsFreeMicrophoneRoute.Request?, filters: Boolean,
                             manager: AudioManager): WakeArrayRoutes.Attempt? {
        val routes = arrayRoutes ?: return null
        if (request?.commandInput != false || preferBluetoothWake) return null
        val protectSpeaker = filters && runCatching { manager.isMusicActive }.getOrDefault(true)
        return routes.next(idlePhone = true, needsFilters = protectSpeaker)
    }

    private inline fun <T> hardwareRead(stereo: Boolean, block: () -> T): T = try {
        block()
    } catch (error: Exception) {
        if (!stereo) throw error
        if (error is StereoUnavailable) throw error
        throw StereoUnavailable("Audio input unavailable (${error.javaClass.simpleName})")
    }

    private fun verifyArray(audio: AudioRecord): WakeArrayInput.PairInfo = hardwareRead(true) {
        if (audio.sampleRate != SAMPLE_RATE || audio.channelCount != 2 ||
            audio.audioFormat != AudioFormat.ENCODING_PCM_16BIT)
            throw StereoUnavailable("Unexpected stereo format")
        val deviceFormat = deviceFormat(audio)
        if (deviceFormat?.channelCount == 1) throw StereoUnavailable("Device reports mono capture")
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
        try {
            WakeArrayInput.checkPair(audio.channelCount, mappings)
        } catch (error: IllegalArgumentException) {
            throw StereoUnavailable(error.message ?: "Direct microphone pair unavailable")
        }
    }

    private fun deviceFormat(audio: AudioRecord): AudioFormat? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            runCatching { audio.activeRecordingConfiguration?.format }.getOrNull() else null

    private fun sourceName(source: Int) = when (source) {
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
        MediaRecorder.AudioSource.MIC -> "MIC"
        else -> "OTHER"
    }

    /** Sample the active configuration at handoff, never per audio frame. The
     * reported effects do not include undocumented processing inside the HAL. */
    private fun captureDetails(audio: AudioRecord, effects: String): MicrophoneCapturePath? = runCatching {
        val config = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            runCatching { audio.activeRecordingConfiguration }.getOrNull() else null
        val active = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            runCatching { config?.audioSource?.let(::sourceName) }.getOrNull() else null
        val enabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) runCatching {
            config?.effects?.map { descriptor ->
                when (descriptor.type) {
                    AudioEffect.EFFECT_TYPE_AEC -> "AEC"
                    AudioEffect.EFFECT_TYPE_NS -> "NS"
                    AudioEffect.EFFECT_TYPE_AGC -> "AGC"
                    else -> "other"
                }
            }?.distinct()?.joinToString(", ")?.ifEmpty { "none reported" }
        }.getOrNull() else null
        val format = config?.format
        MicrophoneCapturePath(signatureRoute, sourceName(audio.audioSource), active, audio.channelCount,
            audio.sampleRate, format?.channelCount?.takeIf { it > 0 }, format?.sampleRate?.takeIf { it > 0 },
            enabled ?: "App settings only" + effects)
    }.getOrNull()

    private fun arrayDetails(audio: AudioRecord, attempt: WakeArrayRoutes.Attempt?): String {
        val routes = arrayRoutes ?: return ""
        val device = deviceFormat(audio)?.let {
            if (it.channelCount > 0 && it.sampleRate > 0)
                " · device ${it.channelCount} ch @ ${it.sampleRate} Hz" else ""
        }.orEmpty()
        val trial = attempt?.description ?: "mono fallback (${routes.reason ?: "no direct pair"})"
        return "\n${routes.summary}\nArray · $trial · ${routes.failureCount} failed attempts" +
            " · app ${audio.channelCount} ch @ ${audio.sampleRate} Hz$device"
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
    // Independent of the echo filter setting. Only positive selected-route
    // evidence can schedule a temporary speaker volume change.
    @Volatile var selectedSpeakerPlaying: Boolean = false
        private set
    // Set only after this capture observes matching routed PCM.
    @Volatile var signatureRoute: VoiceSignatureRoute? = null
        private set

    // Keep the last confirmed path across empty nonblocking reads. The
    // transient signatureRoute remains strict for actual recognition.
    @Volatile var capturePath: MicrophoneCapturePath? = null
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
            val phones = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .filter { it.isSource && it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            check(preferBluetoothWake || phones.isNotEmpty()) { "No built-in phone microphone is available." }
            if (onStereoWake != null && !preferBluetoothWake) arrayRoutes = discoverArray(manager, phones)
            val minimumBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            check(minimumBuffer > 0) { "The microphone does not support hands-free audio." }
            while (!closing) {
                // A headset connection can change while the six-hour session is
                // active. Rebuild only the native input when filter eligibility changes.
                val speakerFilters = useSpeakerFilters(manager)
                val attempt = arrayAttempt(routing.current(), speakerFilters, manager)
                val stereo = attempt != null
                val phoneMic = phones.getOrNull(attempt?.port ?: 0)
                var settingUp = true
                var recorder: AudioRecord? = null
                var echoCanceler: AcousticEchoCanceler? = null
                var noiseSuppressor: NoiseSuppressor? = null
                try {
                    val mask = if (stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
                    val indexMask = attempt?.indexMask
                    val buffer = when {
                        // getMinBufferSize takes positional masks only.
                        indexMask != null -> minimumBuffer * 2
                        stereo -> AudioRecord.getMinBufferSize(SAMPLE_RATE, mask, AudioFormat.ENCODING_PCM_16BIT)
                        else -> minimumBuffer
                    }
                    check(buffer > 0) { "16 kHz stereo unsupported" }
                    val channels = if (stereo) 2 else 1
                    val source = if (attempt?.raw == true) MediaRecorder.AudioSource.UNPROCESSED
                        else MediaRecorder.AudioSource.VOICE_RECOGNITION
                    val format = AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .apply {
                            if (indexMask != null) setChannelIndexMask(indexMask) else setChannelMask(mask)
                        }.build()
                    val audio = AudioRecord.Builder()
                        .setAudioSource(source)
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(maxOf(buffer, CHUNK_SAMPLES * channels * Short.SIZE_BYTES * 4))
                        .build()
                    recorder = audio
                    check(audio.state == AudioRecord.STATE_INITIALIZED) { "The microphone could not initialize." }
                    if (indexMask != null && audio.format.channelIndexMask != indexMask)
                        throw StereoUnavailable("Channel index request not honored")
                    val initialInput = when {
                        preferBluetoothWake && pocketBluetoothAddress != null ->
                            openPocketMicrophone(manager, audio, pocketBluetoothAddress)
                        preferBluetoothWake -> preferBluetooth(manager, audio) ?: error(BLUETOOTH_WAKE_UNAVAILABLE)
                        else -> preferPhone(manager, audio, phoneMic)
                    }
                    if (speakerFilters && attempt?.raw != true) {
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
                        attempt?.raw == true -> "unprocessed source · no added filters"
                        speakerFilters -> inputFilterStatus("AEC", echoCanceler) + " · " +
                            inputFilterStatus("NS", noiseSuppressor)
                        speakerFilterFallback.disabled -> "speaker filters disabled after start failure"
                        !echoCancelled -> "speaker filters off"
                        else -> "speaker filters bypassed for external audio"
                    }
                    val effects = if (attempt?.raw == true) " · $filterStatus"
                        else " · recognition source · $filterStatus"
                    settingUp = false
                    readMicrophone(manager, audio, phoneMic, initialInput, effects, speakerFilters, attempt)
                } catch (error: Exception) {
                    // Only recorder setup or explicitly marked hardware failures
                    // may switch modes. Reader callbacks follow normal failure handling.
                    if (!stereo || (!settingUp && error !is StereoUnavailable)) throw error
                    if (closing) return
                    val detail = (error as? StereoUnavailable)?.message ?: error.javaClass.simpleName
                    arrayRoutes?.reject(checkNotNull(attempt), detail)
                    android.util.Log.w("RiderHandsFree", "Array attempt ${attempt?.description} failed: $detail")
                } finally {
                    speakerPlaybackActive = false
                    selectedSpeakerPlaying = false
                    signatureRoute = null
                    capturePath = null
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

    private fun bluetoothInputs(manager: AudioManager): List<AudioDeviceInfo> = try {
        manager.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.isSource && isBluetooth(it) }
    } catch (_: RuntimeException) {
        emptyList()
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

    /**
     * Reader startup only, outside lock. The selected headset was identified
     * before closing the phone recorder. During SCO setup Android can temporarily
     * report the phone for media, or expose the microphone only after the request.
     */
    private fun openPocketMicrophone(manager: AudioManager, audio: AudioRecord, address: String): AudioDeviceInfo {
        if (closing) error("Pocket listening cancelled.")
        val headset = PocketBluetoothInput.request(manager, address)
        communicationRouteRequested = true
        // Opening a sleeping headset can take longer than an audio-gap timeout.
        // Reserve time within the handoff for routed PCM confirmation as well.
        val deadline = SystemClock.elapsedRealtime() + POCKET_INPUT_WAIT_MS
        while (!closing) {
            val mic = headset.input()
            if (mic != null && runCatching { audio.setPreferredDevice(mic) }.getOrDefault(false)) {
                // readMicrophone still has to verify the routed ID on both sides of a nonempty read.
                return mic
            }
            if (SystemClock.elapsedRealtime() >= deadline) break
            SystemClock.sleep(50L)
        }
        error("No matching Bluetooth microphone became available within 8 seconds.")
    }

    private fun preferBluetooth(manager: AudioManager, audio: AudioRecord): AudioDeviceInfo? {
        releaseRoute(manager)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val inputs = bluetoothInputs(manager)
        if (inputs.isEmpty()) return null
        val outputs = try {
            manager.availableCommunicationDevices.filter { isBluetooth(it) }
        } catch (_: RuntimeException) {
            return null
        }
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
        val selected = selectedMediaOutputs(manager)
        val outputs = selected ?: try {
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        } catch (_: RuntimeException) {
            return false
        }
        val externalOutput = outputs.any { device ->
            isBluetoothMedia(device) ||
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET || device.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                device.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }
        // Keep a pending Bluetooth turn free of speaker filters while its temporary
        // output is connecting or clearing; otherwise rebuilding could oscillate.
        val allowed = routing.current()?.bluetoothAllowed == true
        val bluetoothCommand = protectBluetoothCommand(
            allowed, communicationRouteRequested,
            speakerSelected = selected?.all { it.isSink && PhoneSpeakerRoute.speaker(it.type) } == true,
            bluetoothInput = allowed && bluetoothInputs(manager).isNotEmpty()
        )
        return useHandsFreeSpeakerFilters(echoCancelled, externalOutput, bluetoothCommand)
    }

    private fun readMicrophone(manager: AudioManager, audio: AudioRecord, phoneMic: AudioDeviceInfo?,
                               initialInput: AudioDeviceInfo, effects: String, speakerFilters: Boolean,
                               attempt: WakeArrayRoutes.Attempt?) {
        val stereo = attempt != null
        val probeUntil = if (attempt != null && !attempt.legacy)
            SystemClock.elapsedRealtime() + ALTERNATE_PROBE_MS else Long.MAX_VALUE
        val samples = ShortArray(CHUNK_SAMPLES)
        val right = if (stereo) ShortArray(CHUNK_SAMPLES) else null
        val raw = if (stereo) ShortArray(CHUNK_SAMPLES * 2) else samples
        val health = if (stereo) WakeArrayInput.SignalCheck() else null
        var pair: WakeArrayInput.PairInfo? = null
        var verifyAt = 0L
        var applied: HandsFreeMicrophoneRoute.Request? = null
        var measured: HandsFreeMicrophoneRoute.Request? = null
        var preferred = initialInput
        var recheckAt = 0L
        var speakerMediaActive = false
        var verifiedSpeakerMedia = false
        var lastRouteId: Int? = null
        val recovery = HandsFreeMicrophoneRecovery(ROUTE_TIMEOUT_MS, allowPhoneFallback = !preferBluetoothWake)
        while (!closing) {
            val request = routing.current() ?: return
            // Reopen with the appropriate channel mask on every wake/command
            // transition. Never send the Bluetooth route through the array.
            if (stereo && request.commandInput) return
            if (applied !== request) {
                signatureRoute = null
                capturePath = null
                if (useSpeakerFilters(manager) != speakerFilters ||
                    arrayAttempt(request, speakerFilters, manager) != attempt) return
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
                // Switch to the filtered recognition path for loudspeaker
                // playback. An idle unprocessed trial never overrides AEC.
                if (useSpeakerFilters(manager) != speakerFilters ||
                    arrayAttempt(request, speakerFilters, manager) != attempt) return
                // Use confirmed selected output on Android 13+. The legacy path
                // conservatively uses the existing speaker-filter eligibility.
                val outputs = selectedMediaOutputs(manager)
                val playing = !preferBluetoothWake && runCatching { manager.isMusicActive }.getOrDefault(false)
                verifiedSpeakerMedia = playing && PhoneSpeakerRoute.selectedIds(context, manager, outputs) != null
                speakerMediaActive = echoCancelled && (verifiedSpeakerMedia || (outputs == null && speakerFilters && playing))
                recheckAt = now + ROUTE_RECHECK_MS
            }
            val route = hardwareRead(stereo) { audio.routedDevice }
            val matchesInput = routeBeforeRead == preferred.id && route?.id == preferred.id
            if (pair == null && now >= probeUntil && (!matchesInput || count <= 0))
                throw StereoUnavailable("No PCM on requested array input")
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
                    error(if (preferBluetoothWake) "Bluetooth mic selected but no routed audio arrived within 3 seconds."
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
                if (!matchesInput || !verifiedSpeakerMedia) selectedSpeakerPlaying = false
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
            selectedSpeakerPlaying = verifiedSpeakerMedia && route.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
            if (measured !== request || route.id != lastRouteId) {
                capturePath = captureDetails(audio, effects)
                measured = request
            }
            if (route.id != lastRouteId) {
                lastRouteId = route.id
                onRoute((if (isBluetooth(route)) "Bluetooth mic: " + route.productName
                    else if (route.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) "Phone mic"
                    else "Microphone: " + route.productName) + effects +
                    (if (!request.commandInput) arrayDetails(audio, attempt) else "") + pair?.let {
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
        const val POCKET_INPUT_WAIT_MS = 8_000L
        const val ALTERNATE_PROBE_MS = 400L
        const val ROUTE_RECHECK_MS = 500L
        const val BLUETOOTH_WAKE_UNAVAILABLE = "Bluetooth microphone unavailable for pocket listening. Start hands-free listening again."
    }
}

/** An accepted communication request only authorizes discovery on the same headset.
 * The owning recorder clears its request during normal cleanup, cancellation or failure. */
internal class PocketBluetoothInput private constructor(
    private val manager: AudioManager,
    private val address: String,
    private val type: Int
) {
    fun input(): AudioDeviceInfo? = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
        it.isSource && it.type == type && HandsFreeBluetoothRoutePolicy.normalizeAddress(it.address) == address
    }

    companion object {
        fun request(manager: AudioManager, address: String): PocketBluetoothInput {
            check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) { "Bluetooth pocket listening requires Android 12 or later." }
            val outputs = manager.availableCommunicationDevices.filter {
                (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) &&
                    HandsFreeBluetoothRoutePolicy.normalizeAddress(it.address) == address
            }
            val inputs = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).filter {
                it.isSource && HandsFreeBluetoothRoutePolicy.normalizeAddress(it.address) == address
            }
            val output = outputs.firstOrNull { port -> inputs.any { it.type == port.type } }
                ?: outputs.firstOrNull() ?: error("The selected Bluetooth communication output disappeared.")
            check(manager.setCommunicationDevice(output)) { "Android declined the Bluetooth microphone route." }
            return PocketBluetoothInput(manager, address, output.type)
        }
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
