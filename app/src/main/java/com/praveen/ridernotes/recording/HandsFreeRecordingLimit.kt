package com.praveen.ridernotes.recording

/**
 * One fixed elapsed-time deadline per hands-free microphone recording. This is
 * independent of the wake-listening session, so app entry or its two-hour limit
 * cannot remove the cap from an already accepted note.
 */
internal class HandsFreeRecordingLimit {
    data class Deadline internal constructor(
        val lease: ControlLease,
        val microphoneStartedAtElapsedMs: Long,
        val expiresAtElapsedMs: Long
    )

    var activeDeadline: Deadline? = null
        private set

    fun onMicrophoneStarted(
        lease: ControlLease,
        handsFreeRecording: Boolean,
        startedAtElapsedMs: Long
    ): Deadline? {
        if (!handsFreeRecording || lease.owner != ControlOwner.HANDS_FREE || startedAtElapsedMs < 0L) {
            cancel()
            return null
        }
        // A repeated callback for this recording cannot extend its limit.
        activeDeadline?.takeIf { it.lease == lease }?.let { return it }
        return Deadline(lease, startedAtElapsedMs, startedAtElapsedMs + DURATION_MS)
            .also { activeDeadline = it }
    }

    /** Null means this timer no longer owns an active microphone recording. */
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

    fun cancel() {
        activeDeadline = null
    }

    companion object {
        const val DURATION_MS = 6 * 60 * 1_000L
    }
}
