package com.praveen.ridernotes.recording

/**
 * Timing and request ownership for one manual, bounded controller-RSSI experiment.
 *
 * This policy deliberately has no signal-strength thresholds or unit conversion.
 * A successful callback is still raw diagnostic evidence, not proof of LE dBm.
 * The owner must fence callbacks to the current session, GATT client and headset.
 * All calls use the same monotonic clock and execute serially.
 */
internal class HeadsetSignalProbePolicy(private val startedAtMs: Long) {
    enum class Action { WAIT, REQUEST, FINISHED }

    enum class Outcome {
        DEADLINE,
        REGISTRATION_UNAVAILABLE,
        RESPONSE_TIMEOUT,
        CANCELLED,
        CLOCK_INVALID
    }

    data class Sample(val elapsedMs: Long, val rawRssi: Int, val status: Int)

    var outcome: Outcome? = if (startedAtMs < 0L) Outcome.CLOCK_INVALID else null
        private set

    var hasAcceptedRequest: Boolean = false
        private set

    val requestPending: Boolean get() = pendingSinceMs != null

    /** A snapshot: callers cannot mutate the session's captured evidence. */
    val samples: List<Sample> get() = captured.toList()

    private val captured = mutableListOf<Sample>()
    private var lastObservedAtMs = startedAtMs
    private var lastAttemptAtMs: Long? = null
    private var lastAcceptedAtMs: Long? = null
    private var pendingSinceMs: Long? = null

    fun next(nowMs: Long): Action {
        if (!advance(nowMs)) return Action.FINISHED
        if (requestPending) return Action.WAIT
        if (lastAttemptAtMs?.let { nowMs - it < REGISTRATION_RETRY_MS } == true) return Action.WAIT
        if (lastAcceptedAtMs?.let { nowMs - it < SAMPLE_INTERVAL_MS } == true) return Action.WAIT
        return Action.REQUEST
    }

    /**
     * Record the immediate result of readRemoteRssi(), including a false result.
     * Returns whether this was an eligible attempt, not whether Android accepted it.
     * The owner calls next(), makes one synchronous request and immediately records
     * its result before processing callbacks or making another request.
     */
    fun requested(nowMs: Long, accepted: Boolean): Boolean {
        if (next(nowMs) != Action.REQUEST) return false
        lastAttemptAtMs = nowMs
        if (accepted) {
            hasAcceptedRequest = true
            lastAcceptedAtMs = nowMs
            pendingSinceMs = nowMs
        }
        return true
    }

    /**
     * Preserve every response to a pending request, including zero, sentinel-looking
     * values and failure statuses. The report must distinguish status from raw value.
     * Unsolicited/duplicate callbacks cannot create samples or refresh the deadline.
     */
    fun onResult(nowMs: Long, rawRssi: Int, status: Int): Boolean {
        if (outcome != null || !requestPending) return false
        if (!advance(nowMs)) return false
        pendingSinceMs = null
        captured += Sample(nowMs - startedAtMs, rawRssi, status)
        return true
    }

    fun stop() {
        finish(Outcome.CANCELLED)
    }

    private fun advance(nowMs: Long): Boolean {
        if (outcome != null) return false
        if (nowMs < startedAtMs || nowMs < lastObservedAtMs) {
            finish(Outcome.CLOCK_INVALID)
            return false
        }
        lastObservedAtMs = nowMs
        // Compare durations instead of adding deadlines: elapsedRealtime values
        // remain safe even near Long.MAX_VALUE.
        val elapsedMs = nowMs - startedAtMs
        when {
            elapsedMs >= TEST_DURATION_MS -> finish(Outcome.DEADLINE)
            !hasAcceptedRequest && elapsedMs >= REGISTRATION_TIMEOUT_MS ->
                finish(Outcome.REGISTRATION_UNAVAILABLE)
            pendingSinceMs?.let { nowMs - it >= RESPONSE_TIMEOUT_MS } == true ->
                finish(Outcome.RESPONSE_TIMEOUT)
        }
        return outcome == null
    }

    private fun finish(reason: Outcome) {
        if (outcome != null) return
        outcome = reason
        pendingSinceMs = null
    }

    companion object {
        const val TEST_DURATION_MS = 15_000L
        const val REGISTRATION_TIMEOUT_MS = 3_000L
        const val REGISTRATION_RETRY_MS = 500L
        const val SAMPLE_INTERVAL_MS = 1_000L
        const val RESPONSE_TIMEOUT_MS = 3_000L
    }
}
