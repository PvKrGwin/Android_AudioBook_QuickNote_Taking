package com.praveen.ridernotes.recording

/**
 * One bounded candidate waits behind the native stop detector. This gate also owns
 * the single in-flight check and submission cooldown; it never schedules background work.
 * PCM callbacks and Scrib completion/close callbacks may arrive on different threads.
 * nowMs is monotonic processed-audio time, including the quiet tail after the utterance.
 */
internal class RecordingStopFallbackGate<T : Any>(
    private val nativeGraceMs: Long = 600L,
    private val cooldownMs: Long = 3000L
) : AutoCloseable {
    private var candidate: T? = null
    private var readyAtMs = 0L
    private var lastSubmittedAtMs: Long? = null
    private var inFlight = false
    private var closed = false

    @Synchronized
    fun offer(value: T, nowMs: Long): Boolean {
        if (closed || inFlight || candidate != null) return false
        if (lastSubmittedAtMs?.let { nowMs - it < cooldownMs } == true) return false
        candidate = value
        readyAtMs = nowMs + nativeGraceMs
        return true
    }

    @Synchronized
    fun takeReady(nowMs: Long, primaryAvailable: Boolean): T? {
        if (closed || inFlight) return null
        val ready = candidate ?: return null
        if (primaryAvailable && nowMs < readyAtMs) return null
        candidate = null
        inFlight = true
        lastSubmittedAtMs = nowMs
        return ready
    }

    @Synchronized
    fun onSpeechResumed() {
        candidate = null
    }

    @Synchronized
    fun onProbeFinished() {
        inFlight = false
    }

    /** The caller must invalidate its old probe callback before resetting. */
    @Synchronized
    fun reset() {
        if (closed) return
        candidate = null
        inFlight = false
        readyAtMs = 0L
        lastSubmittedAtMs = null
    }

    @Synchronized
    override fun close() {
        closed = true
        candidate = null
        inFlight = false
    }
}
