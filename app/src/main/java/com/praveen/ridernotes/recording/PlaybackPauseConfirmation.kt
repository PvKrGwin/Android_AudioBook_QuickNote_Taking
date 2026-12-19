package com.praveen.ridernotes.recording

/** Audio focus may come back asynchronously. Confirm the same item remains
 * paused, with at most one correction after focus release. */
internal class PlaybackPauseConfirmation(private val releasedAtMs: Long) {
    enum class Step { WAIT, PAUSE_AGAIN, CONFIRMED, TIMED_OUT }

    private var pausedSince: Long? = null
    private var corrected = false
    private var terminal: Step? = null

    fun observe(paused: Boolean, nowMs: Long): Step {
        terminal?.let { return it }
        val elapsed = nowMs - releasedAtMs
        if (elapsed < 0 || elapsed >= 1_500L)
            return Step.TIMED_OUT.also { terminal = it }
        if (paused) {
            val since = pausedSince ?: nowMs.also { pausedSince = it }
            if (nowMs - since >= 300L) return Step.CONFIRMED.also { terminal = it }
        } else {
            pausedSince = null
            if (!corrected && elapsed >= 150L) {
                corrected = true
                return Step.PAUSE_AGAIN
            }
        }
        return Step.WAIT
    }
}
