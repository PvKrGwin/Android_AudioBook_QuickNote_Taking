package com.praveen.ridernotes.recording

internal enum class HandsFreeSuspensionReason(val label: String) {
    WEAK_BLUETOOTH("Weak Bluetooth signal"),
    POCKET("Phone appears to be in a pocket or covered")
}

/** RSSI is a link-strength estimate, not a measurement of distance or audibility. */
internal class HandsFreeBluetoothSignalPolicy {
    data class State(val suspended: Boolean = false, val awaitingReading: Boolean = false)

    private var weak = false
    private var lastSampleAt: Long? = null
    private var weakCount = 0
    private var strongCount = 0

    fun observe(
        enabled: Boolean,
        routeKnown: Boolean,
        bluetooth: Boolean,
        rssiDbm: Int?,
        measuredAt: Long?,
        nowMs: Long
    ): State {
        if (!enabled || (routeKnown && !bluetooth)) {
            reset()
            return State()
        }
        val fresh = routeKnown && bluetooth && rssiDbm != null && rssiDbm in -127..20 &&
            measuredAt != null && measuredAt <= nowMs && nowMs - measuredAt <= MAX_SAMPLE_AGE_MS
        if (!fresh) {
            // Missing evidence never proves recovery. A confirmed switch back to
            // phone audio, above, clears the previous weak-signal suspension.
            weakCount = 0
            strongCount = 0
            return State(weak, awaitingReading = true)
        }
        val sampleAt = checkNotNull(measuredAt)
        if (lastSampleAt == sampleAt) return State(weak)
        if (lastSampleAt != null && sampleAt < checkNotNull(lastSampleAt)) return State(weak)
        if (lastSampleAt != null && sampleAt - checkNotNull(lastSampleAt) > MAX_SAMPLE_AGE_MS) {
            weakCount = 0
            strongCount = 0
        }
        lastSampleAt = sampleAt
        val level = checkNotNull(rssiDbm)
        if (!weak) {
            weakCount = if (level <= WEAK_DBM) weakCount + 1 else 0
            if (weakCount >= REQUIRED_SAMPLES) {
                weak = true
                strongCount = 0
            }
        } else {
            strongCount = if (level >= RECOVER_DBM) strongCount + 1 else 0
            if (strongCount >= REQUIRED_SAMPLES) {
                weak = false
                weakCount = 0
            }
        }
        return State(weak)
    }

    fun reset() {
        weak = false
        lastSampleAt = null
        weakCount = 0
        strongCount = 0
    }

    companion object {
        // Suspend earlier while keeping a 10 dB gap before resuming. These are
        // link-strength thresholds, not a calibrated distance from the phone.
        const val WEAK_DBM = -65
        const val RECOVER_DBM = -55
        const val REQUIRED_SAMPLES = 2
        const val MAX_SAMPLE_AGE_MS = 15_000L
    }
}

/** Pocket here means a committed exit, not the eligible Bluetooth pocket wake mode. */
internal fun handsFreeSuspensionReasons(weakBluetooth: Boolean, pocket: Boolean): Set<HandsFreeSuspensionReason> = buildSet {
    if (weakBluetooth) add(HandsFreeSuspensionReason.WEAK_BLUETOOTH)
    if (pocket) add(HandsFreeSuspensionReason.POCKET)
}

internal fun handsFreeSuspensionMessage(reasons: Set<HandsFreeSuspensionReason>): String =
    if (HandsFreeSuspensionReason.POCKET in reasons) {
        "Phone appeared to be in a pocket · ending hands-free mode. Start listening again manually when ready."
    } else {
        "Hands-free temporarily suspended · " + reasons.joinToString(" · ") { it.label } +
            ". Resumes when clear, within the original 6-hour session."
    }

internal fun handsFreeSuspensionSpeech(
    reasons: Set<HandsFreeSuspensionReason>,
    estimatedAway: Boolean = false
): String = when {
    reasons.isEmpty() -> "Hands-free listening resumed."
    HandsFreeSuspensionReason.POCKET in reasons ->
        "The phone appears to be in a pocket. The microphone may be muffled. Hands-free mode is ending. Start listening again manually when you are ready."
    estimatedAway -> "Hands-free mode is temporarily suspended. You appear to be more than three metres away from your phone."
    else -> "The Bluetooth signal is weak. Hands-free listening is temporarily paused."
}
