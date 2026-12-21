package com.praveen.ridernotes.recording

/**
 * One elapsed-time deadline per hands-free recording window. Only an explicit
 * continuation Yes can renew it; wake phrases and other callbacks cannot. This is
 * independent of the wake-listening session, so app entry or its six-hour limit
 * cannot remove the cap from an already accepted note.
 */
internal class HandsFreeRecordingLimit {
    data class Deadline internal constructor(
        val lease: ControlLease,
        val microphoneStartedAtElapsedMs: Long,
        val expiresAtElapsedMs: Long,
        val individualOnly: Boolean = false
    )

    @Volatile var activeDeadline: Deadline? = null
        private set

    private var warnedDeadline: Deadline? = null

    @Synchronized
    fun onMicrophoneStarted(
        lease: ControlLease,
        handsFreeRecording: Boolean,
        startedAtElapsedMs: Long,
        individualOnly: Boolean = false
    ): Deadline? {
        if (!handsFreeRecording || lease.owner != ControlOwner.HANDS_FREE || startedAtElapsedMs < 0L) {
            cancel()
            return null
        }
        // A repeated callback for this recording cannot extend its limit.
        activeDeadline?.takeIf { it.lease == lease }?.let { return it }
        val duration = if (individualOnly) INDIVIDUAL_DURATION_MS else DURATION_MS
        return Deadline(lease, startedAtElapsedMs, startedAtElapsedMs + duration, individualOnly)
            .also { activeDeadline = it; warnedDeadline = null }
    }

    /** Null means this timer no longer owns an active microphone recording. */
    @Synchronized
    fun remaining(
        expected: Deadline,
        currentLease: ControlLease?,
        recordingStarted: Boolean,
        stopping: Boolean,
        nowElapsedMs: Long
    ): Long? {
        if (activeDeadline !== expected || expected.lease != currentLease || !recordingStarted || stopping) return null
        return (expected.expiresAtElapsedMs - nowElapsedMs).coerceAtLeast(0L)
    }

    @Synchronized
    fun claimWarning(expected: Deadline, nowElapsedMs: Long): Boolean {
        if (expected.individualOnly || activeDeadline !== expected || warnedDeadline === expected ||
            nowElapsedMs < expected.expiresAtElapsedMs - WARNING_LEAD_MS ||
            nowElapsedMs >= expected.expiresAtElapsedMs) return false
        warnedDeadline = expected
        return true
    }

    /** Expiry and a timely Yes are mutually exclusive decisions for one exact window. */
    @Synchronized
    fun claimExpired(
        expected: Deadline, currentLease: ControlLease?, recordingStarted: Boolean,
        stopping: Boolean, nowElapsedMs: Long
    ): Boolean {
        if (activeDeadline !== expected || expected.lease != currentLease || !recordingStarted ||
            stopping || nowElapsedMs < expected.expiresAtElapsedMs) return false
        activeDeadline = null
        warnedDeadline = null
        return true
    }

    /** PCM-thread acceptance wins before an old main-thread timeout can stop the note. */
    @Synchronized
    fun continueAfterYes(expected: Deadline, currentLease: ControlLease?, acceptedAtElapsedMs: Long): Deadline? {
        if (expected.individualOnly || activeDeadline !== expected || warnedDeadline !== expected || currentLease != expected.lease ||
            acceptedAtElapsedMs < expected.expiresAtElapsedMs - WARNING_LEAD_MS ||
            acceptedAtElapsedMs >= expected.expiresAtElapsedMs) return null
        return Deadline(expected.lease, expected.microphoneStartedAtElapsedMs, acceptedAtElapsedMs + DURATION_MS)
            .also {
                activeDeadline = it
                warnedDeadline = null
            }
    }

    @Synchronized
    fun cancel() {
        activeDeadline = null
        warnedDeadline = null
    }

    companion object {
        const val INDIVIDUAL_DURATION_MS = 40_000L
        const val DURATION_MS = 6 * 60 * 1_000L
        const val WARNING_LEAD_MS = 30_000L
    }
}
