package com.praveen.ridernotes.recording

/**
 * A lease-bound no-speech deadline, evaluated only on fresh recording PCM.
 * Commands, application speech and their tails suspend it. Resuming dictation
 * grants a fresh interval. Any VAD failure disables this stop for the current note.
 */
internal class HandsFreeRecordingInactivity(private val timeoutMs: Long = TIMEOUT_MS) {
    private var activeLease: ControlLease? = null
    private var intervalMs = timeoutMs
    private var lastSpeechAtMs = 0L
    private var lastObservedAtMs = 0L
    private var wasEligible = true
    private var disabled = false
    private var stopRequested = false
    private var tentativeSpeechAtMs: Long? = null

    init { require(timeoutMs > 0L) }

    @Synchronized
    fun onMicrophoneStarted(lease: ControlLease, nowMs: Long, individualOnly: Boolean = false) {
        if (lease.owner != ControlOwner.HANDS_FREE || nowMs < 0L) {
            cancel()
            return
        }
        if (activeLease == lease) return
        activeLease = lease
        intervalMs = if (individualOnly) INDIVIDUAL_TIMEOUT_MS else timeoutMs
        lastSpeechAtMs = nowMs
        lastObservedAtMs = nowMs
        wasEligible = true
        disabled = false
        stopRequested = false
        tentativeSpeechAtMs = null
    }

    /** True exactly once, for this recording, after a confirmed no-speech interval. */
    @Synchronized
    fun accept(
        lease: ControlLease,
        nowMs: Long,
        activity: RecordingSpeechActivity,
        eligible: Boolean
    ): Boolean {
        if (activeLease != lease || disabled || stopRequested || nowMs < lastObservedAtMs) return false
        lastObservedAtMs = nowMs
        if (activity == RecordingSpeechActivity.UNAVAILABLE) {
            disabled = true
            return false
        }
        if (!eligible) {
            wasEligible = false
            return false
        }
        if (!wasEligible) {
            lastSpeechAtMs = nowMs
            wasEligible = true
            tentativeSpeechAtMs = null
        }
        when (activity) {
            RecordingSpeechActivity.SPEECH -> {
                lastSpeechAtMs = nowMs
                tentativeSpeechAtMs = null
            }
            // A word starting at the deadline gets time to qualify. A rejected
            // onset never resets the clock. Repeated noise bursts cannot keep
            // extending this one bounded grace interval without confirmed speech.
            RecordingSpeechActivity.POSSIBLE_SPEECH -> {
                if (nowMs - lastSpeechAtMs < intervalMs) return false
                val onset = tentativeSpeechAtMs ?: nowMs.also { tentativeSpeechAtMs = it }
                if (nowMs - onset < TENTATIVE_SPEECH_GRACE_MS) return false
            }
            RecordingSpeechActivity.NO_SPEECH -> Unit
            RecordingSpeechActivity.UNAVAILABLE -> return false
        }
        if (nowMs - lastSpeechAtMs < intervalMs) return false
        stopRequested = true
        return true
    }

    /**
     * The service may withdraw a queued silence stop when an accepted command
     * began before it committed. This never renews an ordinary active interval,
     * clears a VAD failure, or revives another recording's lease.
     */
    @Synchronized
    fun withdrawPendingStop(lease: ControlLease): Boolean {
        if (activeLease != lease || !stopRequested) return false
        stopRequested = false
        wasEligible = false
        tentativeSpeechAtMs = null
        return true
    }

    @Synchronized
    fun cancel() {
        activeLease = null
        disabled = false
        stopRequested = false
        wasEligible = true
        tentativeSpeechAtMs = null
    }

    companion object {
        const val INDIVIDUAL_TIMEOUT_MS = 5_000L
        const val TIMEOUT_MS = 15_000L
        const val TENTATIVE_SPEECH_GRACE_MS = 500L
    }
}
