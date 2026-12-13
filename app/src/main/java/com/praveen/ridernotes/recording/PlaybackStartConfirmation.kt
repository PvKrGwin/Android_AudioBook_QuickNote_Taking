package com.praveen.ridernotes.recording

/** A dispatched Play or a buffering state is not evidence that media started. */
internal class PlaybackStartConfirmation(
    private val startedAtMs: Long,
    private val timeoutMs: Long = 5_000L,
    private val stablePlayingMs: Long = 150L
) {
    enum class Result { WAITING, CONFIRMED, TIMED_OUT }

    private var playingSinceMs: Long? = null
    private var result = Result.WAITING

    fun observe(isPlaying: Boolean, nowMs: Long): Result {
        if (result != Result.WAITING) return result
        if (nowMs - startedAtMs >= timeoutMs) {
            result = Result.TIMED_OUT
            return result
        }
        if (isPlaying) {
            val since = playingSinceMs ?: nowMs.also { playingSinceMs = it }
            if (nowMs - since >= stablePlayingMs) {
                result = Result.CONFIRMED
                return result
            }
        } else {
            playingSinceMs = null
        }
        return result
    }
}
