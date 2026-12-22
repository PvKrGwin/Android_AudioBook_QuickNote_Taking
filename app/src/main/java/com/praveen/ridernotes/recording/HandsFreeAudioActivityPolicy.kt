package com.praveen.ridernotes.recording

/** No pre-pocket playback history. A transient missing sensor reading
 * cannot deactivate checks while a confirmed pocket still owns a microphone. */
internal object HandsFreeAudioSchedule {
    fun observePocket(enabled: Boolean, pocket: Boolean?, previouslyActive: Boolean): Boolean =
        enabled && (pocket ?: previouslyActive)

    fun pollDelayMs(pocketActive: Boolean, callCallbacksAvailable: Boolean): Long? = when {
        // Preserve the call-only fallback on systems without reliable callbacks.
        !callCallbacksAvailable -> 500L
        pocketActive -> 1_000L
        else -> null
    }
}

/** Short bridge from a selected media route to the first pocket scan. */
internal class HandsFreePocketHeadsetSelection {
    private var address: String? = null
    private var lastAt = 0L

    fun selected(value: String?, now: Long) {
        address = value?.let(HandsFreeBluetoothRoutePolicy::normalizeAddress)
        lastAt = now
    }

    /** A route snapshot can confirm Bluetooth coverage without identifying a mic.
     * An empty route during pause must never refresh an earlier selection's age. */
    fun screenOff(outputs: List<HandsFreeBluetoothRoutePolicy.Output>?, now: Long): Boolean? {
        if (outputs.isNullOrEmpty()) return null
        val route = HandsFreeBluetoothRoutePolicy.select(outputs)
        selected(route.address, now)
        if (outputs.any { !it.known }) return null
        return route.route == HandsFreeBluetoothRoutePolicy.Route.BLUETOOTH
    }

    fun recent(now: Long): String? = address?.takeIf {
        now >= lastAt && now - lastAt <= HandsFreeBluetoothHandoffPolicy.MAX_TIMEOUT_MS
    }

    fun clear() { address = null }
}

/** A selected audio address needs a matching communication input/output pair. */
internal object HandsFreeAudioHeadsetPolicy {
    data class Device(
        val type: Int,
        val address: String,
        val bluetooth: Boolean,
        val communication: Boolean,
        val known: Boolean = true
    )

    data class Selection(
        val address: String? = null,
        val routeKnown: Boolean = false,
        val selectedAddress: String? = null,
        val availableAddresses: Set<String> = emptySet(),
        val communicationAddresses: Set<String> = emptySet()
    ) {
        // A selected communication output can start a request. Capture still
        // requires a matching microphone and samples on its verified route.
        val requestAddress: String? get() = address ?: selectedAddress?.takeIf { it in communicationAddresses }
    }

    fun availableAddresses(
        inputs: List<Device>?,
        outputs: List<Device>?,
        availableCommunicationDevices: List<Device>?
    ): Set<String> {
        if (inputs == null || outputs == null || availableCommunicationDevices == null) return emptySet()
        return availableCommunicationDevices.mapNotNull { output ->
            if (!output.known || !output.bluetooth || !output.communication) return@mapNotNull null
            val address = HandsFreeBluetoothRoutePolicy.normalizeAddress(output.address) ?: return@mapNotNull null
            val present = outputs.any {
                it.known && it.bluetooth && HandsFreeBluetoothRoutePolicy.normalizeAddress(it.address) == address
            }
            val input = inputs.any {
                it.known && it.bluetooth && it.communication && it.type == output.type &&
                    HandsFreeBluetoothRoutePolicy.normalizeAddress(it.address) == address
            }
            address.takeIf { present && input }
        }.toSet()
    }

    fun select(
        mediaOutputs: List<Device>?,
        communicationDevice: Device?,
        communicationKnown: Boolean,
        inputs: List<Device>?,
        outputs: List<Device>?,
        availableCommunicationDevices: List<Device>?,
        previousSelection: String? = null
    ): Selection {
        val available = availableAddresses(inputs, outputs, availableCommunicationDevices)
        // Some headsets expose the input only after setCommunicationDevice.
        // Never nominate one just because it is the only connected device.
        val communicationAddresses = availableCommunicationDevices.orEmpty().mapNotNull { port ->
            if (!port.known || !port.bluetooth || !port.communication) return@mapNotNull null
            val address = HandsFreeBluetoothRoutePolicy.normalizeAddress(port.address) ?: return@mapNotNull null
            address.takeIf { outputs.orEmpty().any { output ->
                output.known && output.bluetooth &&
                    HandsFreeBluetoothRoutePolicy.normalizeAddress(output.address) == address
            } }
        }.toSet()
        fun result(address: String? = null, routeKnown: Boolean = false, selectedAddress: String? = null) =
            Selection(address, routeKnown, selectedAddress, available, communicationAddresses)
        // A selected SCO/LE communication route remains authoritative while
        // Android temporarily moves the media strategy back to the phone.
        val selected = if (communicationDevice?.bluetooth == true) {
            if (!communicationDevice.communication) return result()
            listOf(communicationDevice)
        } else mediaOutputs
        // A pause can temporarily empty the media strategy. Only retain an
        // explicitly selected headset from this same visit, still present on
        // both inventories. A real phone route, ambiguity or an error vetoes it.
        if (selected != null && selected.isEmpty() && communicationKnown &&
            previousSelection != null && communicationAddresses.singleOrNull() == previousSelection) {
            return result(previousSelection.takeIf { it in available }, selectedAddress = previousSelection)
        }
        if (selected.isNullOrEmpty() || selected.any { !it.known }) return result()
        if (selected.none { it.bluetooth }) return result(routeKnown = communicationKnown)
        if (selected.any { !it.bluetooth }) return result()
        val addresses = selected.map { HandsFreeBluetoothRoutePolicy.normalizeAddress(it.address) }
        if (addresses.any { it == null } || addresses.distinct().size != 1) return result()
        val address = checkNotNull(addresses.first())
        if (inputs == null || outputs == null || availableCommunicationDevices == null) {
            return result(selectedAddress = address)
        }
        return result(address.takeIf { it in available }, routeKnown = true, selectedAddress = address)
    }
}

/** Playback configurations are public, active, anonymized observations, not app identities. */
internal enum class HandsFreePlaybackKind { MEDIA, GAME, UNKNOWN, VOICE, RINGTONE, CUE, OTHER }

internal object HandsFreeAudioPlaybackPolicy {
    data class Activity(val mediaActive: Boolean?, val callActive: Boolean?)

    fun observe(
        musicActive: Boolean?,
        playback: List<HandsFreePlaybackKind>?,
        externalMediaSession: Boolean,
        callModeOrNotification: Boolean?,
        internalCueCount: Int = 0,
        internalMusicTone: Boolean = false
    ): Activity {
        val mediaPlayers = playback?.count {
            it == HandsFreePlaybackKind.MEDIA || it == HandsFreePlaybackKind.UNKNOWN
        } ?: 0
        // Only a sub-second, explicitly bracketed STREAM_MUSIC tone may explain
        // one media player. Ordinary speech cues never hide media/game players.
        val explicitMedia = playback?.any { it == HandsFreePlaybackKind.GAME } == true ||
            mediaPlayers > if (internalMusicTone) 1 else 0
        val internalAudio = internalCueCount > 0 || internalMusicTone
        val onlyExpectedCue = playback != null && internalAudio && playback.all {
            it == HandsFreePlaybackKind.CUE || it == HandsFreePlaybackKind.VOICE ||
                (internalMusicTone && (it == HandsFreePlaybackKind.MEDIA || it == HandsFreePlaybackKind.UNKNOWN))
        }
        val media = when {
            externalMediaSession || explicitMedia -> true
            musicActive == true && !onlyExpectedCue -> true
            musicActive == null || playback == null -> null
            else -> false
        }
        val voicePlayers = playback?.count { it == HandsFreePlaybackKind.VOICE } ?: 0
        val allowedVoicePlayers = internalCueCount + if (internalMusicTone) 1 else 0
        val call = when {
            callModeOrNotification == true -> true
            playback?.any { it == HandsFreePlaybackKind.RINGTONE } == true -> true
            voicePlayers > allowedVoicePlayers -> true
            callModeOrNotification == null || playback == null -> null
            else -> false
        }
        return Activity(media, call)
    }
}

/** A missing observation cannot prove that the intervening time was quiet. */
internal class HandsFreeMediaQuietPeriod {
    var sinceMs: Long? = null
        private set
    private var lastObservedAtMs: Long? = null

    fun observe(mediaActive: Boolean?, nowMs: Long, playingPocketNotice: Boolean = false): Long? {
        val previous = lastObservedAtMs
        if (previous != null && (nowMs < previous || nowMs - previous > MAX_OBSERVATION_GAP_MS)) {
            sinceMs = null
        }
        lastObservedAtMs = nowMs
        sinceMs = if (!playingPocketNotice && mediaActive == false) sinceMs ?: nowMs else null
        return sinceMs
    }

    fun clear() {
        sinceMs = null
        lastObservedAtMs = null
    }

    companion object {
        const val QUIET_MS = 3_000L
        private const val MAX_OBSERVATION_GAP_MS = 2_000L
    }
}

/** Own audio has finite leases; late completions cannot suppress a later session. */
internal class HandsFreeInternalAudioWindows {
    private data class Window(val musicTone: Boolean, var expiresAtMs: Long)
    data class Active(val cueCount: Int, val musicTone: Boolean, val nextExpiryMs: Long?)

    private var nextToken = 0L
    private val windows = mutableMapOf<Long, Window>()

    fun begin(nowMs: Long, timeoutMs: Long = MAX_CUE_MS): Long {
        require(timeoutMs in 1..MAX_CUE_MS)
        return add(nowMs, timeoutMs, musicTone = false)
    }

    fun beginMusicTone(nowMs: Long, maxMs: Long): Long {
        require(maxMs in 1..MAX_MUSIC_TONE_MS)
        return add(nowMs, maxMs, musicTone = true)
    }

    private fun add(nowMs: Long, timeoutMs: Long, musicTone: Boolean): Long {
        val token = ++nextToken
        windows[token] = Window(musicTone, nowMs + timeoutMs)
        return token
    }

    fun end(token: Long, nowMs: Long) {
        // Audio callbacks may reach the main thread just after player release.
        // The small drain margin never extends the original hard deadline.
        windows[token]?.let { it.expiresAtMs = minOf(it.expiresAtMs, nowMs + DRAIN_MS) }
    }

    fun active(nowMs: Long): Active {
        windows.entries.removeAll { nowMs >= it.value.expiresAtMs }
        return Active(
            cueCount = windows.values.count { !it.musicTone },
            musicTone = windows.values.any { it.musicTone },
            nextExpiryMs = windows.values.minOfOrNull { it.expiresAtMs }
        )
    }

    fun clear() = windows.clear()

    companion object {
        const val MAX_CUE_MS = 12_000L
        private const val MAX_MUSIC_TONE_MS = 999L
        private const val DRAIN_MS = 150L
    }
}
