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
    val diagnostic: String = status.diagnostic,
    val entryPending: Boolean = false,
    val suppressSignal: Boolean = status == HandsFreePocketStatus.POCKET || entryPending,
    val lastScreenOffReading: String? = null
) {
    val shouldSuspend: Boolean get() = status == HandsFreePocketStatus.POCKET
}

/**
 * Normal detection uses both sensors. With a selected Bluetooth headset and
 * no light update after lock, sustained new coverage gets a longer recheck.
 * In the explicit screen-only mode any sustained screen-off interval qualifies.
 * All times use the same monotonic elapsed clock.
 * Registered on-change readings stay valid until replaced or monitoring stops.
 * Proximity values are sensor reports; some devices expose only near/far values.
 */
internal class HandsFreePocketPolicy {
    enum class SensorWindow { START, KEEP, END }
    enum class Recheck { NONE, LIGHT, PROXIMITY }
    data class Update(
        val state: HandsFreePocketState,
        val nextCheckAtElapsedMs: Long? = null,
        val sensorWindow: SensorWindow = SensorWindow.END,
        val recheckSensor: Recheck = Recheck.NONE
    )

    private var enabled = false
    private var available = false
    private var screenOffOnly = false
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
    private var observedScreenOff = false
    private var bluetooth = false
    private var screenOffAt: Long? = null
    private var coveredAfterLock = false
    private var retriedLight = false
    private var retriedProximity = false
    private var pendingWithoutLight = false
    private var enteredWithoutLight = false
    private var observedNearWhileOff = false
    private var lastScreenOffReading: String? = null

    fun start(
        enabled: Boolean,
        sensorsAvailable: Boolean,
        screenInteractive: Boolean,
        nowElapsedMs: Long,
        unavailableReason: String = HandsFreePocketStatus.UNAVAILABLE.diagnostic,
        screenOffOnly: Boolean = false
    ): Update {
        this.enabled = enabled
        this.screenOffOnly = screenOffOnly
        available = sensorsAvailable || screenOffOnly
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
        bluetooth = false
        screenOffAt = null
        coveredAfterLock = false
        retriedLight = false
        retriedProximity = false
        enteredWithoutLight = false
        observedScreenOff = false
        observedNearWhileOff = false
        lastScreenOffReading = null
        clearPending()
        return evaluate(nowElapsedMs)
    }

    fun stop(): Update = start(false, false, true, startedAt)

    fun bluetoothSelected(selected: Boolean, screenInteractive: Boolean, nowElapsedMs: Long): Update {
        bluetooth = selected
        return screenChanged(screenInteractive, nowElapsedMs)
    }

    fun screenChanged(screenInteractive: Boolean, nowElapsedMs: Long): Update {
        interactive = screenInteractive
        return evaluate(nowElapsedMs)
    }

    fun proximity(
        distanceCm: Float,
        maximumRangeCm: Float,
        measuredAtElapsedMs: Long,
        nowElapsedMs: Long,
        screenInteractive: Boolean = interactive
    ): Update {
        if (accepts(measuredAtElapsedMs, lastProximityAt, nowElapsedMs)) {
            lastProximityAt = measuredAtElapsedMs
            reportedProximity = distanceCm.takeIf { it.isFinite() && it >= 0f }
            proximityMaximumRange = maximumRangeCm.takeIf { it.isFinite() && it > 0f }
            near = if (reportedProximity != null && proximityMaximumRange != null) {
                distanceCm < minOf(NEAR_DISTANCE_CM, maximumRangeCm)
            } else null
            // A sensor callback can be the first observation of screen-off.
            coveredAfterLock = !screenInteractive && near == true &&
                measuredAtElapsedMs >= (screenOffAt ?: nowElapsedMs - 250L)
        }
        return screenChanged(screenInteractive, nowElapsedMs)
    }

    fun light(
        lux: Float,
        measuredAtElapsedMs: Long,
        nowElapsedMs: Long,
        screenInteractive: Boolean = interactive
    ): Update {
        if (accepts(measuredAtElapsedMs, lastLightAt, nowElapsedMs)) {
            lastLightAt = measuredAtElapsedMs
            lightLux = lux.takeIf { it.isFinite() && it >= 0f }
        }
        return screenChanged(screenInteractive, nowElapsedMs)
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

        // Give a non-waking sensor a chance to report before both readings
        // qualify for the debounce. Repeated events cannot extend the window.
        val sensorWindow = when {
            interactive || screenOffOnly -> SensorWindow.END
            !observedScreenOff || (near == true && !observedNearWhileOff) -> SensorWindow.START
            else -> SensorWindow.KEEP
        }
        if (interactive) {
            screenOffAt = null
            coveredAfterLock = false
            retriedLight = false
            retriedProximity = false
        } else if (!observedScreenOff) {
            screenOffAt = nowElapsedMs
        }
        observedScreenOff = !interactive
        observedNearWhileOff = !interactive && (observedNearWhileOff || near == true)

        // A pre-lock reading can be the last event ever delivered by a sleeping
        // light sensor. Never replace a post-lock lux reading or a real FAR.
        val offAt = screenOffAt
        val recentNear = offAt != null && coveredAfterLock && near == true
        val freshLight = offAt != null && (lastLightAt ?: -1L) >= offAt
        val dark = lightLux?.let { it < DARK_LUX } == true
        val waitingForLight = !screenOffOnly && bluetooth && recentNear && !freshLight && !dark
        val recheck = when {
            screenOffOnly || !bluetooth || interactive || pocket -> Recheck.NONE
            waitingForLight && !retriedLight -> {
                retriedLight = true
                Recheck.LIGHT
            }
            freshLight && dark && near != true && !retriedProximity -> {
                retriedProximity = true
                Recheck.PROXIMITY
            }
            else -> Recheck.NONE
        }
        val clearEvidence = interactive || (!screenOffOnly &&
            (near == false || (!waitingForLight && lightLux?.let { it > BRIGHT_LUX } == true)))
        if (!screenOffOnly && !waitingForLight && !clearEvidence && (near == null || lightLux == null)) {
            // Unknown evidence cannot complete a transition or erase the last
            // confirmed state. A later middle-band reading must still hold it.
            clearPending()
            return Update(readingState(HandsFreePocketStatus.WAITING), sensorWindow = sensorWindow,
                recheckSensor = recheck)
        }
        val desired = when {
            clearEvidence -> false
            screenOffOnly || waitingForLight || dark -> true
            // The middle band holds only the confirmed state. It cannot finish
            // either debounce after the evidence left its threshold region.
            else -> null
        }
        if (desired == null || desired == pocket) {
            clearPending()
        } else {
            if (pendingPocket != desired || pendingWithoutLight != waitingForLight) {
                pendingPocket = desired
                pendingWithoutLight = waitingForLight
                // Start from receipt, not a delayed sample's older timestamp.
                pendingAt = nowElapsedMs + when {
                    !desired -> EXIT_DELAY_MS
                    waitingForLight -> HEADSET_COVER_DELAY_MS
                    else -> ENTER_DELAY_MS
                }
            }
            if (nowElapsedMs >= checkNotNull(pendingAt)) {
                pocket = desired
                enteredWithoutLight = desired && waitingForLight
                clearPending()
            }
        }
        return Update(
            readingState(if (pocket) HandsFreePocketStatus.POCKET else HandsFreePocketStatus.CLEAR),
            pendingAt,
            sensorWindow,
            recheck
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
        val decision = when {
            pendingWithoutLight -> "Bluetooth · rechecking light"
            pendingPocket == true -> "checking pocket"
            pendingPocket == false -> "checking removal"
            pocket && enteredWithoutLight -> "pocket · Bluetooth coverage without a new light reading"
            pocket -> "pocket"
            status == HandsFreePocketStatus.WAITING -> "waiting"
            else -> "clear"
        }
        if (!interactive) {
            lastScreenOffReading = if (screenOffOnly) "Screen only · $decision" else "$proximity · $light · $decision"
        }
        val history = if (interactive && lastScreenOffReading != null)
            " Last screen-off reading: $lastScreenOffReading." else ""
        val summary = if (screenOffOnly) {
            "Screen-only pocket mode ($decision). Sensors are off."
        } else {
            val result = when {
                pendingWithoutLight -> "Bluetooth · waiting for updated light or 5 seconds of coverage."
                pendingPocket == true -> "Checking for sustained pocket coverage."
                enteredWithoutLight -> "Pocket entered after 5 seconds of coverage without a new light reading."
                else -> status.diagnostic
            }
            "$result Proximity: $proximity (reported value $reported; sensor maximum $maximum). Light: $light."
        }
        return HandsFreePocketState(
            status,
            "$summary Screen: ${if (interactive) "on" else "off"}.$history",
            entryPending = pendingPocket == true,
            // Invalid evidence cancels an unconfirmed entry but cannot turn
            // monitoring back on during an already confirmed pocket visit.
            suppressSignal = pocket || pendingPocket == true,
            lastScreenOffReading = lastScreenOffReading
        )
    }

    private fun accepts(measuredAt: Long, previousAt: Long?, now: Long): Boolean =
        enabled && available && measuredAt >= startedAt && measuredAt <= now &&
            (previousAt == null || measuredAt >= previousAt)

    private fun clearPending() {
        pendingPocket = null
        pendingWithoutLight = false
        pendingAt = null
    }

    companion object {
        const val ENTER_DELAY_MS = 2_500L
        const val HEADSET_COVER_DELAY_MS = 5_000L
        const val EXIT_DELAY_MS = 1_000L
        const val DARK_LUX = 2f
        const val BRIGHT_LUX = 4f
        private const val NEAR_DISTANCE_CM = 5f
    }
}
