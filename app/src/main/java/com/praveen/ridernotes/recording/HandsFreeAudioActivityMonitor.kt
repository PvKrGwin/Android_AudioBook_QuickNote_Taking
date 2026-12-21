package com.praveen.ridernotes.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.praveen.ridernotes.call.CallControlGateway
import com.praveen.ridernotes.media.MediaControlGateway
import java.util.concurrent.Executor

/** Observes audio activity and headset availability without opening a microphone or radio link. */
internal class HandsFreeAudioActivityMonitor(
    context: Context,
    private val onChanged: (State) -> Unit
) {
    data class State(
        val selectedBluetoothAddress: String? = null,
        val bluetoothRouteKnown: Boolean = false,
        val mediaActive: Boolean? = null,
        val mediaQuietSinceMs: Long? = null,
        val quietForBluetooth: Boolean = false,
        val callActive: Boolean? = null,
        val availableBluetoothAddresses: Set<String> = emptySet(),
        val selectedBluetoothRouteAddress: String? = null,
        val mediaDetail: String = "Checking media",
        val headsetDetail: String = "Checking Bluetooth"
    )

    private val appContext = context.applicationContext
    private val audio = appContext.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executor { handler.post(it) }
    private val mediaAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val quiet = HandsFreeMediaQuietPeriod()
    private val internalAudio = HandsFreeInternalAudioWindows()
    private var running = false
    private var observePocketAudio = false
    private var playingPocketNotice = false
    private var generation = 0L
    private var revision = 0L
    private var deviceCallback: AudioDeviceCallback? = null
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private var modeListener: AudioManager.OnModeChangedListener? = null
    private var communicationListener: AudioManager.OnCommunicationDeviceChangedListener? = null
    private var deadline: Runnable? = null
    private var deadlineAtMs: Long? = null

    var state = State()
        private set

    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            refresh()
            schedulePoll()
        }
    }

    private fun schedulePoll() {
        handler.removeCallbacks(poll)
        if (!running) return
        val delay = HandsFreeAudioSchedule.pollDelayMs(observePocketAudio,
            callCallbacksAvailable = playbackCallback != null && modeListener != null)
        if (delay != null) handler.postDelayed(poll, delay)
    }

    fun start() {
        checkMainThread()
        if (running) return
        running = true
        quiet.clear()
        internalAudio.clear()
        state = State()
        val owner = ++generation
        liveMonitors.add(this)
        val playback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                if (!running || generation != owner) return
                // Consume each callback's active snapshot so even brief playback
                // between fallback polls interrupts the continuous quiet interval.
                update(playbackSnapshot = configs, usePlaybackSnapshot = true)
            }
        }
        if (runCatching { audio?.registerAudioPlaybackCallback(playback, handler); audio != null }.getOrDefault(false)) {
            playbackCallback = playback
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val mode = AudioManager.OnModeChangedListener { changedMode ->
                if (running && generation == owner) update(callEvent = callMode(changedMode))
            }
            if (runCatching { audio?.addOnModeChangedListener(executor, mode); audio != null }.getOrDefault(false)) {
                modeListener = mode
            }
        }
        poll.run()
    }

    /** Keep call callbacks and cue ownership alive. Only a confirmed pocket
     * admits media-session reads, headset scans, or a quiet-period timer. */
    fun pocketChanged(enabled: Boolean, pocket: Boolean?, selectedBeforeEntry: String? = null) {
        checkMainThread()
        if (!running) return
        val active = HandsFreeAudioSchedule.observePocket(enabled, pocket, observePocketAudio)
        if (active == observePocketAudio) return
        observePocketAudio = active
        playingPocketNotice = false
        quiet.clear()
        if (active) {
            // Carry selection, never strength or a previous playback timestamp.
            // The first scan still has to verify the matching communication port.
            state = state.copy(selectedBluetoothRouteAddress = selectedBeforeEntry)
            registerPocketRoutes()
        } else unregisterPocketRoutes()
        poll.run()
    }

    /** A player can pause for our focus. Count quiet only after we give it back. */
    fun pocketNoticeChanged(active: Boolean) {
        checkMainThread()
        if (!running || !observePocketAudio || playingPocketNotice == active) return
        playingPocketNotice = active
        quiet.clear()
        refresh()
    }

    private fun registerPocketRoutes() {
        val owner = generation
        val devices = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (running && generation == owner && deviceCallback === this) refresh()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (running && generation == owner && deviceCallback === this) refresh()
            }
        }
        if (runCatching { audio?.registerAudioDeviceCallback(devices, handler); audio != null }.getOrDefault(false)) {
            deviceCallback = devices
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val communication = AudioManager.OnCommunicationDeviceChangedListener {
                if (running && generation == owner && observePocketAudio) refresh()
            }
            if (runCatching {
                    audio?.addOnCommunicationDeviceChangedListener(executor, communication)
                    audio != null
                }.getOrDefault(false)) communicationListener = communication
        }
    }

    private fun unregisterPocketRoutes() {
        deviceCallback?.let { runCatching { audio?.unregisterAudioDeviceCallback(it) } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            communicationListener?.let { runCatching { audio?.removeOnCommunicationDeviceChangedListener(it) } }
        }
        deviceCallback = null
        communicationListener = null
    }

    fun stop() {
        checkMainThread()
        if (!running) return
        running = false
        liveMonitors.remove(this)
        generation++
        handler.removeCallbacks(poll)
        cancelDeadline()
        observePocketAudio = false
        playingPocketNotice = false
        unregisterPocketRoutes()
        playbackCallback?.let { runCatching { audio?.unregisterAudioPlaybackCallback(it) } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            modeListener?.let { runCatching { audio?.removeOnModeChangedListener(it) } }
        }
        playbackCallback = null
        modeListener = null
        internalAudio.clear()
        quiet.clear()
        state = State()
    }

    /** Bracket actual wake/feedback audio, not an entire command or recording. */
    fun beginInternalAudio(timeoutMs: Long = HandsFreeInternalAudioWindows.MAX_CUE_MS): Long {
        checkMainThread()
        if (!running) return NO_AUDIO_TOKEN
        val token = internalAudio.begin(SystemClock.elapsedRealtime(), timeoutMs)
        refresh()
        return token
    }

    /** Only for an own STREAM_MUSIC beep; its allowance can never reach one second. */
    fun beginMusicTone(maxMs: Long): Long {
        checkMainThread()
        if (!running) return NO_AUDIO_TOKEN
        val token = internalAudio.beginMusicTone(SystemClock.elapsedRealtime(), maxMs)
        refresh()
        return token
    }

    fun endInternalAudio(token: Long) {
        checkMainThread()
        if (!running || token == NO_AUDIO_TOKEN) return
        internalAudio.end(token, SystemClock.elapsedRealtime())
        refresh()
    }

    fun refresh() {
        checkMainThread()
        update()
    }

    private fun update(
        playbackSnapshot: List<AudioPlaybackConfiguration>? = null,
        usePlaybackSnapshot: Boolean = false,
        callEvent: Boolean? = null
    ) {
        if (!running) return
        val owner = generation
        val updateRevision = ++revision
        val now = SystemClock.elapsedRealtime()
        val own = internalAudio.active(now)
        val configurations = if (usePlaybackSnapshot) playbackSnapshot else
            runCatching { audio?.activePlaybackConfigurations }.getOrNull()
        val playback = runCatching { configurations?.map { playbackKind(it.audioAttributes.usage) } }.getOrNull()
        val mode = runCatching { audio?.mode?.let(::callMode) }.getOrNull()
        val gatewayCall = runCatching { CallControlGateway.hasOngoingCall(appContext) }.getOrNull()
        val call = when {
            callEvent == true || mode == true || gatewayCall == true -> true
            mode == false && gatewayCall == false -> false
            else -> null
        }
        val music = if (observePocketAudio) runCatching { audio?.isMusicActive }.getOrNull() else null
        val session = if (observePocketAudio) MediaControlGateway.hasPlayingLocalSession(appContext) else null
        val activity = HandsFreeAudioPlaybackPolicy.observe(
            musicActive = music,
            playback = playback,
            externalMediaSession = session == true,
            callModeOrNotification = call,
            internalCueCount = own.cueCount,
            internalMusicTone = own.musicTone
        )
        val headset = if (observePocketAudio) selectedHeadset() else HandsFreeAudioHeadsetPolicy.Selection()
        val since = if (observePocketAudio) quiet.observe(activity.mediaActive, now, playingPocketNotice) else null
        val quietElapsed = since != null && now - since > HandsFreeMediaQuietPeriod.QUIET_MS
        val ready = quietElapsed && headset.requestAddress != null && activity.callActive == false
        val mediaStatus = when {
            playingPocketNotice -> "Announcing pocket mode"
            activity.mediaActive == true -> "Playing"
            activity.mediaActive == null -> "Playback unverified"
            quietElapsed -> "Paused or idle >3 s"
            else -> "Waiting for 3 s of quiet"
        }
        val next = State(
            selectedBluetoothAddress = headset.requestAddress,
            bluetoothRouteKnown = headset.routeKnown,
            mediaActive = activity.mediaActive.takeIf { observePocketAudio },
            mediaQuietSinceMs = since,
            quietForBluetooth = ready,
            callActive = activity.callActive,
            availableBluetoothAddresses = headset.communicationAddresses,
            selectedBluetoothRouteAddress = headset.selectedAddress,
            mediaDetail = if (!observePocketAudio) "" else
                "$mediaStatus · music ${music ?: "?"} · playing session ${session ?: "?"} · " +
                    "players ${playback?.joinToString()?.ifEmpty { "none" } ?: "?"} · app cue ${own.cueCount > 0 || own.musicTone}",
            headsetDetail = when {
                headset.address != null -> "Bluetooth mic and output available"
                headset.requestAddress != null -> "Bluetooth output selected · waiting for mic"
                headset.selectedAddress != null -> "Selected headset lacks a matching communication output"
                headset.routeKnown -> "Bluetooth audio not selected"
                else -> "Bluetooth route unverified"
            }
        )
        if (next != state) {
            state = next
            onChanged(next)
        }
        // A state callback may stop listening or begin/end an own-audio window.
        // Do not replace the deadline scheduled by that newer observation.
        if (!running || generation != owner || revision != updateRevision) return
        val quietDeadline = since?.plus(HandsFreeMediaQuietPeriod.QUIET_MS + 1L)?.takeIf { it > now }
        scheduleDeadline(listOfNotNull(quietDeadline, own.nextExpiryMs).minOrNull())
    }

    private fun selectedHeadset(): HandsFreeAudioHeadsetPolicy.Selection {
        // AudioManager routing does not require the optional RSSI/GATT permission.
        // Older Android versions cannot identify a media route with this public API;
        // they may still confirm an already selected communication headset.
        val media = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) runCatching {
            audio?.getAudioDevicesForAttributes(mediaAttributes)?.map(::device)
        }.getOrNull() else null
        var communicationKnown = false
        val communication = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching {
            val manager = audio ?: return@runCatching null
            manager.communicationDevice.also { communicationKnown = true }?.let(::device)
        }.getOrNull() else null
        val inputs = runCatching {
            audio?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.filter { it.isSource }?.map(::device)
        }.getOrNull()
        val outputs = runCatching {
            audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.filter { it.isSink }?.map(::device)
        }.getOrNull()
        val available = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching {
            audio?.availableCommunicationDevices?.map(::device)
        }.getOrNull() else null
        val selected = HandsFreeAudioHeadsetPolicy.select(media, communication, communicationKnown, inputs,
            outputs, available, previousSelection = state.selectedBluetoothRouteAddress)
        // No communication outputs on a successful query proves there is no
        // usable headset, even on an OS without a selected media route API.
        val absent = available?.none { it.bluetooth && it.communication } == true &&
            outputs?.none { it.bluetooth } == true
        return if (absent || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) selected.copy(routeKnown = true)
            else selected
    }

    private fun device(info: AudioDeviceInfo): HandsFreeAudioHeadsetPolicy.Device {
        val communication = info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        val bluetooth = communication || info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            info.type == AudioDeviceInfo.TYPE_HEARING_AID ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && info.type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
        return HandsFreeAudioHeadsetPolicy.Device(info.type, info.address, bluetooth, communication,
            known = info.type != AudioDeviceInfo.TYPE_UNKNOWN)
    }

    private fun scheduleDeadline(atMs: Long?) {
        if (atMs == deadlineAtMs) return
        cancelDeadline()
        if (atMs == null) return
        val owner = generation
        deadlineAtMs = atMs
        deadline = Runnable {
            deadline = null
            deadlineAtMs = null
            if (running && generation == owner) refresh()
        }.also { handler.postDelayed(it, (atMs - SystemClock.elapsedRealtime()).coerceAtLeast(1L)) }
    }

    private fun cancelDeadline() {
        deadline?.let(handler::removeCallbacks)
        deadline = null
        deadlineAtMs = null
    }

    private fun checkMainThread() = check(Looper.myLooper() == handler.looper) {
        "Hands-free audio activity monitoring must run on the main thread."
    }

    private fun callMode(mode: Int): Boolean? = when {
        mode == AudioManager.MODE_NORMAL -> false
        mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION -> true
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING -> true
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            (mode == AudioManager.MODE_CALL_REDIRECT || mode == AudioManager.MODE_COMMUNICATION_REDIRECT) -> true
        else -> null
    }

    private fun playbackKind(usage: Int): HandsFreePlaybackKind = when (usage) {
        AudioAttributes.USAGE_MEDIA -> HandsFreePlaybackKind.MEDIA
        AudioAttributes.USAGE_GAME -> HandsFreePlaybackKind.GAME
        AudioAttributes.USAGE_UNKNOWN -> HandsFreePlaybackKind.UNKNOWN
        AudioAttributes.USAGE_VOICE_COMMUNICATION,
        AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING -> HandsFreePlaybackKind.VOICE
        AudioAttributes.USAGE_NOTIFICATION_RINGTONE -> HandsFreePlaybackKind.RINGTONE
        AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
        AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
        AudioAttributes.USAGE_ASSISTANT -> HandsFreePlaybackKind.CUE
        else -> HandsFreePlaybackKind.OTHER
    }

    /** A service-owned cue may outlive its originating hands-free session. */
    class AppAudioLease internal constructor(
        private val stillCurrent: () -> Boolean,
        private val finish: () -> Unit
    ) : AutoCloseable {
        private var closed = false

        fun isCurrent(): Boolean {
            checkAppAudioThread()
            return !closed && stillCurrent()
        }

        override fun close() {
            checkAppAudioThread()
            if (closed) return
            closed = true
            finish()
        }
    }

    companion object {
        private const val NO_AUDIO_TOKEN = 0L
        private val liveMonitors = linkedSetOf<HandsFreeAudioActivityMonitor>()

        /** No monitor is created or restarted for a cue outside hands-free. */
        fun beginAppCue(timeoutMs: Long): AppAudioLease = beginAppAudio(timeoutMs, musicTone = false)

        /** Each actual STREAM_MUSIC tone needs its own sub-second allowance. */
        fun beginAppMusicTone(maxMs: Long): AppAudioLease = beginAppAudio(maxMs, musicTone = true)

        private fun beginAppAudio(timeoutMs: Long, musicTone: Boolean): AppAudioLease {
            checkAppAudioThread()
            require(timeoutMs in 1L..(if (musicTone) 999L else HandsFreeInternalAudioWindows.MAX_CUE_MS))
            val expiresAt = SystemClock.elapsedRealtime() + timeoutMs
            val targets = liveMonitors.toList().map { monitor ->
                val owner = monitor.generation
                val token = if (musicTone) monitor.beginMusicTone(timeoutMs) else monitor.beginInternalAudio(timeoutMs)
                Triple(monitor, owner, token)
            }
            return AppAudioLease(
                stillCurrent = {
                    SystemClock.elapsedRealtime() < expiresAt && targets.all { (monitor, owner, _) ->
                        monitor.running && monitor.generation == owner && monitor.state.callActive != true
                    }
                },
                finish = {
                    targets.forEach { (monitor, owner, token) ->
                        if (monitor.running && monitor.generation == owner) monitor.endInternalAudio(token)
                    }
                }
            )
        }

        private fun checkAppAudioThread() = check(Looper.myLooper() == Looper.getMainLooper()) {
            "App audio cues must be registered on the main thread."
        }
    }
}
