package com.praveen.ridernotes.recording

import java.util.Locale

/**
 * Debounces the experimental controller signal using raw values, not assumed dBm.
 * The owner supplies only successful readings for the identified audio headset,
 * with monotonic measurement timestamps, and calls this policy serially.
 * These provisional thresholds do not represent a calibrated distance.
 */
internal class HandsFreeControllerSignalPolicy {
    data class State(val suspended: Boolean = false, val awaitingReading: Boolean = false)

    private var weak = false
    private var headsetAddress: String? = null
    private var lastSampleAt: Long? = null
    private var candidateSince: Long? = null

    fun observe(
        enabled: Boolean,
        routeKnown: Boolean,
        bluetooth: Boolean,
        address: String?,
        rawRssi: Int?,
        measuredAt: Long?,
        nowMs: Long
    ): State {
        if (!enabled || (routeKnown && !bluetooth)) {
            reset()
            return State()
        }

        val knownAddress = if (routeKnown && bluetooth) {
            address?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.US)
        } else null
        if (knownAddress == null) return missingEvidence()
        if (knownAddress != headsetAddress) {
            // A confirmed new headset owns a new decision. An unknown address,
            // handled above, cannot clear an already confirmed suspension.
            reset()
            headsetAddress = knownAddress
        }

        val fresh = rawRssi != null && rawRssi in -127..126 &&
            measuredAt != null && measuredAt >= 0L && nowMs >= measuredAt &&
            nowMs - measuredAt <= MAX_SAMPLE_AGE_MS
        if (!fresh) return missingEvidence()

        val sampleAt = checkNotNull(measuredAt)
        val previousAt = lastSampleAt
        if (previousAt != null && sampleAt <= previousAt) {
            // Polling the same cached sample, or delivering an older callback,
            // supplies no new duration evidence and cannot change its direction.
            return State(weak)
        }
        if (previousAt != null && sampleAt - previousAt > MAX_SAMPLE_GAP_MS) {
            candidateSince = null
        }
        lastSampleAt = sampleAt

        val level = checkNotNull(rawRssi)
        val qualifies = if (weak) level >= RECOVER_RAW_THRESHOLD else level < WEAK_RAW_THRESHOLD
        if (!qualifies) {
            // The deadband holds the confirmed state, but breaks a candidate run.
            candidateSince = null
            return State(weak)
        }
        val since = candidateSince ?: sampleAt.also { candidateSince = it }
        val duration = sampleAt - since
        val confirmed = if (weak) duration >= RECOVER_DURATION_MS else duration > WEAK_DURATION_MS
        if (confirmed) {
            weak = !weak
            candidateSince = null
        }
        return State(weak)
    }

    /** Clear all evidence when the setting/session ends; the instance can be reused. */
    fun reset() {
        weak = false
        headsetAddress = null
        lastSampleAt = null
        candidateSince = null
    }

    fun stop(): State {
        reset()
        return State()
    }

    private fun missingEvidence(): State {
        // A gap never proves recovery or weakness. Keep the last accepted sample
        // timestamp so a replay cannot restart a candidate after missing evidence.
        candidateSince = null
        return State(weak, awaitingReading = true)
    }

    companion object {
        // Both the away threshold and its elapsed duration are deliberately strict.
        const val WEAK_RAW_THRESHOLD = -10
        const val WEAK_DURATION_MS = 5_000L
        const val RECOVER_RAW_THRESHOLD = -5
        const val RECOVER_DURATION_MS = 3_000L
        const val MAX_SAMPLE_AGE_MS = 2_500L
        const val MAX_SAMPLE_GAP_MS = 2_500L
    }
}
