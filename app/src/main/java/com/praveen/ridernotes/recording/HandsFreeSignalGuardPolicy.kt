package com.praveen.ridernotes.recording

/**
 * Owns one confirmed headset/source decision without mixing raw controller values with LE dBm.
 * Unknown routes and redacted identities break pending confirmations, but cannot select another
 * backend or clear a confirmed suspension. Only a confirmed route/source change or reset can do so.
 */
internal class HandsFreeSignalGuardPolicy {
    data class State(val suspended: Boolean = false, val awaitingReading: Boolean = false)

    private enum class Source { LE_DBM, CONTROLLER_RAW }

    private val lePolicy = HandsFreeBluetoothSignalPolicy()
    private val controllerPolicy = HandsFreeControllerSignalPolicy()
    private var activeSource: Source? = null
    private var activeAddress: String? = null
    private var lastContinuityEpoch: Long? = null

    fun observe(
        enabled: Boolean,
        routeKnown: Boolean,
        bluetooth: Boolean,
        address: String?,
        controllerReading: Boolean,
        rssiDbm: Int?,
        rawControllerRssi: Int?,
        measuredAt: Long?,
        nowMs: Long,
        continuityEpoch: Long = 0L
    ): State {
        if (!enabled || (routeKnown && !bluetooth)) {
            reset()
            return State()
        }

        val confirmedAddress = if (routeKnown && bluetooth) {
            address?.let(HandsFreeBluetoothRoutePolicy::normalizeAddress)
        } else null
        if (confirmedAddress != null) {
            val source = if (controllerReading) Source.CONTROLLER_RAW else Source.LE_DBM
            if (source != activeSource || confirmedAddress != activeAddress) {
                // A new physical headset or measurement source must start with its own evidence.
                reset()
                activeSource = source
                activeAddress = confirmedAddress
            }
        }

        if (lastContinuityEpoch?.let { it != continuityEpoch } == true) {
            // The producer may invalidate a queued unknown-route publication before main
            // receives it. An epoch change still proves that the continuous run broke.
            // Missing evidence resets only a candidate, preserving a confirmed weak latch.
            interruptConfirmation(nowMs)
        }
        lastContinuityEpoch = continuityEpoch

        val confirmed = confirmedAddress != null
        return when (activeSource) {
            Source.CONTROLLER_RAW -> controllerPolicy.observe(
                enabled = true,
                routeKnown = confirmed,
                bluetooth = bluetooth,
                address = activeAddress,
                rawRssi = rawControllerRssi.takeIf { confirmed },
                measuredAt = measuredAt.takeIf { confirmed },
                nowMs = nowMs
            ).let { State(it.suspended, it.awaitingReading) }
            Source.LE_DBM -> lePolicy.observe(
                enabled = true,
                routeKnown = confirmed,
                bluetooth = bluetooth,
                rssiDbm = rssiDbm.takeIf { confirmed },
                measuredAt = measuredAt.takeIf { confirmed },
                nowMs = nowMs
            ).let { State(it.suspended, it.awaitingReading) }
            null -> State(awaitingReading = true)
        }
    }

    private fun interruptConfirmation(nowMs: Long) {
        when (activeSource) {
            Source.CONTROLLER_RAW -> controllerPolicy.observe(
                enabled = true, routeKnown = false, bluetooth = true, address = activeAddress,
                rawRssi = null, measuredAt = null, nowMs = nowMs
            )
            Source.LE_DBM -> lePolicy.observe(
                enabled = true, routeKnown = false, bluetooth = true,
                rssiDbm = null, measuredAt = null, nowMs = nowMs
            )
            null -> Unit
        }
    }

    fun reset() {
        lePolicy.reset()
        controllerPolicy.reset()
        activeSource = null
        activeAddress = null
        lastContinuityEpoch = null
    }
}
