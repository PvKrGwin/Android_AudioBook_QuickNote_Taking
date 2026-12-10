package com.praveen.ridernotes.cloud

internal object ManualUploadPolicy {
    const val START_WINDOW_MS = 60_000L
    const val QUEUE_TIMEOUT = "The upload could not start within one minute."
    const val INTERRUPTED = "The upload stopped before it finished."

    fun queueExpired(queuedAt: Long, now: Long): Boolean =
        queuedAt <= 0L || now < queuedAt || now - queuedAt >= START_WINDOW_MS

    fun expirationProblem(queuedAt: Long, now: Long, orphanedUpload: Boolean): String? = when {
        orphanedUpload -> INTERRUPTED
        queueExpired(queuedAt, now) -> QUEUE_TIMEOUT
        else -> null
    }

    fun startProblem(attempt: Int, queuedAt: Long, now: Long, connectionProblem: String?): String? =
        connectionProblem ?: when {
            attempt > 0 -> INTERRUPTED
            queueExpired(queuedAt, now) -> QUEUE_TIMEOUT
            else -> null
        }
}
