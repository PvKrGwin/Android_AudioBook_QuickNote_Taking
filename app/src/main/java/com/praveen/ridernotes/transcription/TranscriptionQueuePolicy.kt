package com.praveen.ridernotes.transcription

/** Keep persisted note status separate from the process-local Scrib queue. */
internal object TranscriptionQueuePolicy {
    const val CONNECTION_TIMEOUT_MS = 30_000L
    const val MAX_CONNECTION_RETRIES = 1

    fun isRecoverable(status: String?): Boolean =
        status in setOf("PENDING", "QUEUED", "TRANSCRIBING")

    fun isFailed(status: String?): Boolean = status in setOf("FAILED", "TIMED_OUT")

    fun needsSetup(status: String?): Boolean =
        status in setOf("MODEL_REQUIRED", "SCRIB_NOT_ENABLED")

    fun isBatchCandidate(status: String?, manual: Boolean): Boolean =
        isRecoverable(status) || isFailed(status) || status == "SCRIB_NOT_ENABLED" ||
            (manual && status in setOf("MODEL_REQUIRED", "NO_SPEECH"))

    fun isAutomaticCandidate(status: String?, automaticRetryEnabled: Boolean, localAudioAvailable: Boolean): Boolean =
        isBatchCandidate(status, manual = false) &&
            (automaticRetryEnabled ||
                (localAudioAvailable && (isRecoverable(status) || status == "SCRIB_NOT_ENABLED")))

    fun canResume(
        status: String?,
        textOnly: Boolean,
        localAudioBytes: Long,
        originDeviceType: String?,
        pcOnly: Boolean,
        cloudWriteLocked: Boolean
    ): Boolean =
        !cloudWriteLocked && !textOnly && localAudioBytes > 0L &&
            (!pcOnly || originDeviceType == "WINDOWS_PC") && isRecoverable(status)

    fun canRetryConnection(attempt: Int): Boolean = attempt < MAX_CONNECTION_RETRIES
}

/** Local retry history survives process restarts without changing a synced note's status. */
internal object TranscriptionRetryPolicy {
    const val MAX_AUTOMATIC_RETRIES = 3
    private val retryDelaysMs = listOf(60_000L, 5L * 60_000L, 30L * 60_000L)

    data class State(val attempts: Int = 0, val nextRetryAtMs: Long = 0L) {
        val exhausted: Boolean get() = attempts >= MAX_AUTOMATIC_RETRIES
    }

    fun afterFailure(state: State, nowMs: Long): State {
        if (state.exhausted || state.nextRetryAtMs > 0L) return state
        val delayMs = retryDelaysMs[state.attempts.coerceAtLeast(0)]
        val next = nowMs.coerceAtLeast(0L).coerceAtMost(Long.MAX_VALUE - delayMs) + delayMs
        return state.copy(nextRetryAtMs = next)
    }

    fun afterAttempt(state: State): State =
        State((state.attempts.coerceIn(0, MAX_AUTOMATIC_RETRIES) + 1).coerceAtMost(MAX_AUTOMATIC_RETRIES))

    /** The first failed restore starts the delay; each later failure consumes one retry. */
    fun afterRestoreFailure(state: State, nowMs: Long): State =
        afterFailure(if (state.nextRetryAtMs > 0L) afterAttempt(state) else state, nowMs)

    fun dueAt(state: State): Long? = if (state.exhausted) null else state.nextRetryAtMs
}
