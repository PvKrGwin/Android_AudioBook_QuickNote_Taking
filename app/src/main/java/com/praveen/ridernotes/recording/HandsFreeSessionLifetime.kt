package com.praveen.ridernotes.recording

internal enum class HandsFreeEndReason(val message: String) {
    USER("Hands-free listening ended."),
    BANNER("Hands-free listening ended."),
    APP_OPEN("Hands-free listening ended when Rider Notes opened."),
    TIMEOUT("Hands-free listening ended after 6 hours.");

    fun shouldChime(requestedAt: Long, activeAt: Long): Boolean =
        this == BANNER && HandsFreeSessionLifetime.matches(requestedAt, activeAt)
}

/** Owned by the service main thread. A replacement microphone has to become
 * ready itself, but opening one never rearms an already announced session. */
internal class HandsFreeEnableCue {
    private var pendingAt = 0L
    private var ready = false

    fun arm(startedAt: Long) {
        pendingAt = startedAt
        ready = false
    }

    fun pending(startedAt: Long) = HandsFreeSessionLifetime.matches(startedAt, pendingAt)

    fun openingMicrophone() { ready = false }
    fun microphoneReady() { ready = true }

    fun take(startedAt: Long, reserve: () -> ControlLease?): ControlLease? {
        if (!ready || !pending(startedAt)) return null
        val lease = reserve() ?: return null
        clear()
        return lease
    }

    fun clear() {
        pendingAt = 0L
        ready = false
    }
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
