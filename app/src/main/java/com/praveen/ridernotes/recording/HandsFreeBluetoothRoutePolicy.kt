package com.praveen.ridernotes.recording

import java.util.Locale

/** Only an unambiguous system media route may nominate a device for a signal probe. */
internal object HandsFreeBluetoothRoutePolicy {
    enum class Transport { UNKNOWN, CLASSIC, LE }

    data class Output(
        val bluetooth: Boolean,
        val address: String,
        val known: Boolean = true,
        val transport: Transport = Transport.UNKNOWN
    )

    enum class Route { UNKNOWN, NON_BLUETOOTH, BLUETOOTH }

    data class Selection(
        val route: Route,
        val address: String?,
        val status: String,
        val transport: Transport = Transport.UNKNOWN
    )

    /** Positive matches survive incomplete entries; only a complete list can prove absence. */
    data class Presence(val addresses: Set<String>, val complete: Boolean = true) {
        fun hasAddress(address: String): Boolean? = when {
            address in addresses -> true
            complete -> false
            else -> null
        }
    }

    fun select(outputs: List<Output>?): Selection {
        if (outputs.isNullOrEmpty() || outputs.any { !it.known }) {
            return Selection(Route.UNKNOWN, null, "System media route is unavailable; Bluetooth signal is unknown.")
        }
        val bluetooth = outputs.filter { it.bluetooth }
        if (bluetooth.isEmpty()) {
            return Selection(Route.NON_BLUETOOTH, null, "Non-Bluetooth media route; Bluetooth signal guard is inactive.")
        }
        if (bluetooth.size != outputs.size) {
            return Selection(Route.UNKNOWN, null, "Multiple media routes are selected; Bluetooth signal is unknown.")
        }
        val addresses = bluetooth.map { normalizeAddress(it.address) }
        if (addresses.any { it == null }) {
            return Selection(Route.BLUETOOTH, null, "Bluetooth media address is unavailable; signal is unknown.")
        }
        val unique = addresses.filterNotNull().distinct()
        if (unique.size != 1) {
            return Selection(Route.BLUETOOTH, null, "Several Bluetooth media devices are selected; signal is unknown.")
        }
        // A shared address does not make mixed/unspecified audio transports equivalent.
        // Only the confirmed selected route type may nominate the signal-reading backend.
        val transport = bluetooth.map { it.transport }.distinct().singleOrNull() ?: Transport.UNKNOWN
        return Selection(Route.BLUETOOTH, unique.single(), "Checking Bluetooth signal for the system media route.", transport)
    }

    /** A temporary SCO route or a disconnected headset is not proof of a switch to phone audio. */
    fun resolve(
        media: Selection,
        communication: Selection,
        present: Presence?,
        trackedAddress: String?
    ): Selection {
        val selected = when {
            communication.route == Route.BLUETOOTH -> {
                if (communication.address == null) {
                    return Selection(Route.UNKNOWN, null,
                        "Bluetooth communication device is unconfirmed; signal is unknown.")
                }
                communication.copy(status = "Checking Bluetooth signal for the communication route.")
            }
            media.route == Route.NON_BLUETOOTH && communication.route == Route.UNKNOWN ->
                return Selection(Route.UNKNOWN, null, "Communication route is unavailable; Bluetooth signal is unknown.")
            else -> media
        }
        if (selected.route == Route.NON_BLUETOOTH && trackedAddress != null) {
            when (present?.hasAddress(trackedAddress)) {
                null -> return Selection(Route.UNKNOWN, null,
                    "Bluetooth device presence cannot be verified; signal is unknown.")
                false -> return Selection(Route.UNKNOWN, null,
                    "Bluetooth headset disconnected; signal is unavailable.")
                true -> Unit
            }
        }
        if (selected.route == Route.BLUETOOTH && selected.address != null) {
            when (present?.hasAddress(selected.address)) {
                null -> return Selection(Route.BLUETOOTH, null,
                    "Bluetooth device presence cannot be verified; signal is unknown.")
                false -> return Selection(Route.UNKNOWN, null,
                    "Bluetooth media device disconnected; signal is unavailable.")
                true -> Unit
            }
        }
        return selected
    }

    /** Unknown routing pauses reads; a confirmed phone route or disconnect releases the client. */
    fun retainProbe(address: String, selected: Selection, present: Presence?): Boolean =
        selected.route != Route.NON_BLUETOOTH && present?.hasAddress(address) != false &&
            (selected.address == null || selected.address == address)

    fun normalizeAddress(value: String): String? = value.trim().uppercase(Locale.ROOT).takeIf {
        addressPattern.matches(it) && it != "00:00:00:00:00:00" && it != "02:00:00:00:00:00"
    }

    /** Incomplete unrelated outputs must neither hide a known headset nor invent a disconnect. */
    fun inspectPresence(outputs: List<Output>?): Presence? {
        if (outputs == null) return null
        var complete = true
        val addresses = buildSet {
            for (output in outputs) {
                if (!output.known) {
                    complete = false
                } else if (output.bluetooth) {
                    val address = normalizeAddress(output.address)
                    if (address == null) complete = false else add(address)
                }
            }
        }
        return Presence(addresses, complete)
    }

    /** LE HCI RSSI is in dBm; 127 means unavailable and must never count as a strong signal. */
    fun validLeRssi(value: Int): Boolean = value in -127..20

    private val addressPattern = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")
}

/**
 * One probe per actual audio-device presence epoch. Failed, never-supported devices get
 * at most two attempts per monitor lifetime. A device that has supplied a valid reading
 * may be probed again after a real disappearance/reappearance or a deliberate release
 * for a confirmed route change, without retrying in a loop.
 */
internal class HandsFreeBluetoothProbeBudget {
    private data class Device(
        var attempts: Int = 0,
        var succeeded: Boolean = false,
        var present: Boolean = true,
        var absentAfterAttempt: Boolean = false,
        var eligible: Boolean = true
    )

    private val devices = mutableMapOf<String, Device>()

    fun observePresent(presence: HandsFreeBluetoothRoutePolicy.Presence) {
        devices.forEach { (address, state) ->
            // A partial inventory can confirm a return, but cannot create a disappearance.
            val present = presence.hasAddress(address) ?: return@forEach
            if (!present && state.present && state.attempts > 0) state.absentAfterAttempt = true
            if (present && !state.present && state.absentAfterAttempt) {
                state.eligible = state.succeeded || state.attempts < MAX_UNSUPPORTED_ATTEMPTS
                state.absentAfterAttempt = false
            }
            state.present = present
        }
    }

    fun take(address: String): Boolean {
        val state = devices.getOrPut(address) { Device() }
        if (!state.present || !state.eligible || (!state.succeeded && state.attempts >= MAX_UNSUPPORTED_ATTEMPTS)) {
            return false
        }
        state.attempts += 1
        state.eligible = false
        return true
    }

    fun markSuccessful(address: String) {
        devices[address]?.succeeded = true
    }

    /** Called only when a live reader is closed for a confirmed switch away from its route. */
    fun releasedForRouteChange(address: String) {
        devices[address]?.let { state ->
            if (state.present && state.succeeded) state.eligible = true
        }
    }

    fun exhausted(address: String): Boolean = devices[address]?.let {
        !it.succeeded && it.attempts >= MAX_UNSUPPORTED_ATTEMPTS
    } == true

    fun clear() = devices.clear()

    private companion object {
        const val MAX_UNSUPPORTED_ATTEMPTS = 2
    }
}
