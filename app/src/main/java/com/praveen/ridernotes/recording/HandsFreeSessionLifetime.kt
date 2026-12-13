package com.praveen.ridernotes.recording

internal enum class HandsFreeEndReason(val message: String) {
    USER("Hands-free listening ended."),
    APP_OPEN("Hands-free listening ended when Rider Notes opened."),
    TIMEOUT("Hands-free listening ended after 6 hours.")
}

/** A session's elapsed-time deadline is fixed when listening is accepted. */
internal object HandsFreeSessionLifetime {
    const val DURATION_MS = 6 * 60 * 60 * 1_000L

    fun deadline(startedAtElapsedMs: Long): Long =
        if (startedAtElapsedMs > 0L) startedAtElapsedMs + DURATION_MS else 0L

    fun matches(expectedStartedAt: Long, activeStartedAt: Long): Boolean =
        expectedStartedAt > 0L && expectedStartedAt == activeStartedAt

    fun canListen(expectedStartedAt: Long, activeStartedAt: Long, nowElapsedMs: Long): Boolean =
        matches(expectedStartedAt, activeStartedAt) && nowElapsedMs < deadline(expectedStartedAt)

    fun remaining(startedAtElapsedMs: Long, nowElapsedMs: Long): Long =
        (deadline(startedAtElapsedMs) - nowElapsedMs).coerceAtLeast(0L)
}
