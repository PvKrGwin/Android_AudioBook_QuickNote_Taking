package com.praveen.ridernotes.recording

internal enum class HandsFreePocketStatus(val diagnostic: String) {
    DISABLED("Pocket handling is off."),
    UNAVAILABLE("Pocket detection is unavailable."),
    WAITING("Waiting for fresh proximity and light readings."),
    CLEAR("No sustained pocket or covered-phone condition detected."),
    POCKET("Phone appears pocketed or covered.")
}

internal data class HandsFreePocketState(
    val status: HandsFreePocketStatus,
    val diagnostic: String = status.diagnostic
) {
    val shouldSuspend: Boolean get() = status == HandsFreePocketStatus.POCKET
}

/**
 * A conservative screen-off estimate, not a way to distinguish a pocket from a
 * covered phone on a table. All times use the same monotonic elapsed clock.
 * Registered on-change readings stay valid until replaced or monitoring stops.
 * Proximity values are sensor reports; some devices expose only near/far values.
 */
internal class HandsFreePocketPolicy {
    data class Update(val state: HandsFreePocketState, val nextCheckAtElapsedMs: Long? = null)

    private var enabled = false
    private var available = false
    private var unavailableReason = HandsFreePocketStatus.UNAVAILABLE.diagnostic
    private var startedAt = 0L
    private var interactive = true
    private var near: Boolean? = null
    private var reportedProximity: Float? = null
    private var proximityMaximumRange: Float? = null
    private var lightLux: Float? = null
    private var lastProximityAt: Long? = null
    private var lastLightAt: Long? = null
    private var pocket = false
    private var pendingPocket: Boolean? = null
    private var pendingAt: Long? = null

    fun start(
        enabled: Boolean,
        sensorsAvailable: Boolean,
        screenInteractive: Boolean,
        nowElapsedMs: Long,
        unavailableReason: String = HandsFreePocketStatus.UNAVAILABLE.diagnostic
    ): Update {
        this.enabled = enabled
        available = sensorsAvailable
        this.unavailableReason = unavailableReason
        startedAt = nowElapsedMs
        interactive = screenInteractive
        near = null
        reportedProximity = null
        proximityMaximumRange = null
        lightLux = null
        lastProximityAt = null
        lastLightAt = null
        pocket = false
        clearPending()
        return evaluate(nowElapsedMs)
    }

    fun stop(): Update = start(false, false, true, startedAt)

    fun screenChanged(screenInteractive: Boolean, nowElapsedMs: Long): Update {
        interactive = screenInteractive
        return evaluate(nowElapsedMs)
    }

    fun proximity(
        distanceCm: Float,
        maximumRangeCm: Float,
        measuredAtElapsedMs: Long,
        nowElapsedMs: Long
    ): Update {
        if (accepts(measuredAtElapsedMs, lastProximityAt, nowElapsedMs)) {
            lastProximityAt = measuredAtElapsedMs
            reportedProximity = distanceCm.takeIf { it.isFinite() && it >= 0f }
            proximityMaximumRange = maximumRangeCm.takeIf { it.isFinite() && it > 0f }
            near = if (reportedProximity != null && proximityMaximumRange != null) {
                distanceCm < minOf(NEAR_DISTANCE_CM, maximumRangeCm)
            } else null
        }
        return evaluate(nowElapsedMs)
    }

    fun light(lux: Float, measuredAtElapsedMs: Long, nowElapsedMs: Long): Update {
        if (accepts(measuredAtElapsedMs, lastLightAt, nowElapsedMs)) {
            lastLightAt = measuredAtElapsedMs
            lightLux = lux.takeIf { it.isFinite() && it >= 0f }
        }
        return evaluate(nowElapsedMs)
    }

    fun evaluate(nowElapsedMs: Long): Update {
        val inactive = when {
            !enabled -> HandsFreePocketState(HandsFreePocketStatus.DISABLED)
            !available -> HandsFreePocketState(HandsFreePocketStatus.UNAVAILABLE, unavailableReason)
            else -> null
        }
        if (inactive != null) {
            pocket = false
            clearPending()
            return Update(inactive)
        }

        val clearEvidence = interactive || near == false || lightLux?.let { it > BRIGHT_LUX } == true
        if (!clearEvidence && (near == null || lightLux == null)) {
            // Unknown evidence cannot complete a transition or erase the last
            // confirmed state. A later middle-band reading must still hold it.
            clearPending()
            return Update(readingState(HandsFreePocketStatus.WAITING))
        }
        val desired = when {
            clearEvidence -> false
            checkNotNull(lightLux) < DARK_LUX -> true
            // The middle band holds only the confirmed state. It cannot finish
            // either debounce after the evidence left its threshold region.
            else -> null
        }
        if (desired == null || desired == pocket) {
            clearPending()
        } else {
            if (pendingPocket != desired) {
                pendingPocket = desired
                // Start from receipt, not a delayed sample's older timestamp.
                pendingAt = nowElapsedMs + if (desired) ENTER_DELAY_MS else EXIT_DELAY_MS
            }
            if (nowElapsedMs >= checkNotNull(pendingAt)) {
                pocket = desired
                clearPending()
            }
        }
        return Update(
            readingState(if (pocket) HandsFreePocketStatus.POCKET else HandsFreePocketStatus.CLEAR),
            pendingAt
        )
    }

    private fun readingState(status: HandsFreePocketStatus): HandsFreePocketState {
        val proximity = when (near) {
            true -> "NEAR"
            false -> "FAR"
            null -> "unavailable"
        }
        val reported = reportedProximity?.toString() ?: "unavailable"
        val maximum = proximityMaximumRange?.toString() ?: "unavailable"
        val light = lightLux?.let { "$it lux" } ?: "unavailable"
        return HandsFreePocketState(
            status,
            "${status.diagnostic} Proximity: $proximity (reported value $reported; sensor maximum $maximum). " +
                "Light: $light. Screen: ${if (interactive) "on" else "off"}."
        )
    }

    private fun accepts(measuredAt: Long, previousAt: Long?, now: Long): Boolean =
        enabled && available && measuredAt >= startedAt && measuredAt <= now &&
            (previousAt == null || measuredAt >= previousAt)

    private fun clearPending() {
        pendingPocket = null
        pendingAt = null
    }

    companion object {
        const val ENTER_DELAY_MS = 2_500L
        const val EXIT_DELAY_MS = 1_000L
        const val DARK_LUX = 2f
        const val BRIGHT_LUX = 4f
        private const val NEAR_DISTANCE_CM = 5f
    }
}
