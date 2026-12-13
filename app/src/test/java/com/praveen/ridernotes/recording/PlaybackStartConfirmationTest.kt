package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.PlaybackStartConfirmation.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackStartConfirmationTest {
    @Test
    fun dispatchedButPausedOrBufferingNeverAnnouncesPlaying() {
        val confirmation = PlaybackStartConfirmation(startedAtMs = 100L)
        assertEquals(Result.WAITING, confirmation.observe(isPlaying = false, nowMs = 100L))
        assertEquals(Result.WAITING, confirmation.observe(isPlaying = false, nowMs = 5_099L))
        assertEquals(Result.TIMED_OUT, confirmation.observe(isPlaying = false, nowMs = 5_100L))
    }

    @Test
    fun sustainedPlayingCanAcknowledgeBeforeTheDeadline() {
        val confirmation = PlaybackStartConfirmation(startedAtMs = 0L)
        assertEquals(Result.WAITING, confirmation.observe(isPlaying = false, nowMs = 400L))
        assertEquals(Result.WAITING, confirmation.observe(isPlaying = true, nowMs = 700L))
        assertEquals(Result.WAITING, confirmation.observe(isPlaying = true, nowMs = 849L))
        assertEquals(Result.CONFIRMED, confirmation.observe(isPlaying = true, nowMs = 850L))
    }

    @Test
    fun transientPlayingFollowedByBufferingMustStartConfirmationAgain() {
        val confirmation = PlaybackStartConfirmation(startedAtMs = 0L)
        assertEquals(Result.WAITING, confirmation.observe(isPlaying = true, nowMs = 100L))
        assertEquals(Result.WAITING, confirmation.observe(isPlaying = false, nowMs = 200L))
        assertEquals(Result.WAITING, confirmation.observe(isPlaying = true, nowMs = 250L))
        assertEquals(Result.WAITING, confirmation.observe(isPlaying = true, nowMs = 399L))
        assertEquals(Result.CONFIRMED, confirmation.observe(isPlaying = true, nowMs = 400L))
    }

    @Test
    fun latePlayerUpdateCannotTurnAnExpiredCommandIntoSuccess() {
        val confirmation = PlaybackStartConfirmation(startedAtMs = 0L)
        assertEquals(Result.TIMED_OUT, confirmation.observe(isPlaying = false, nowMs = 5_000L))
        assertEquals(Result.TIMED_OUT, confirmation.observe(isPlaying = true, nowMs = 5_100L))
        assertEquals(Result.TIMED_OUT, confirmation.observe(isPlaying = true, nowMs = 5_300L))
    }

    @Test
    fun delayedPollCannotConfirmAnOldPlayingSampleAfterTheDeadline() {
        val confirmation = PlaybackStartConfirmation(startedAtMs = 0L)
        assertEquals(Result.WAITING, confirmation.observe(isPlaying = true, nowMs = 4_900L))
        assertEquals(Result.TIMED_OUT, confirmation.observe(isPlaying = true, nowMs = 5_100L))
    }
}
