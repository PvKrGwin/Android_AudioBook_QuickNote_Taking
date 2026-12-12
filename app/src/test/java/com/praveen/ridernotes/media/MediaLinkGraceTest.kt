package com.praveen.ridernotes.media

import com.praveen.ridernotes.media.MediaControlGateway.LinkedPlaybackObservation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaLinkGraceTest {
    @Test
    fun pausedMediaIsEligibleThroughTwelveSeconds() {
        val paused = LinkedPlaybackObservation(1_000L).observePause(3_000L, 3_000L)
        assertTrue(paused.isWithinPauseGrace(15_000L))
        assertFalse(paused.isWithinPauseGrace(15_001L))
    }

    @Test
    fun missingOrInvalidPauseTimeUsesLastPlayingObservation() {
        val playing = LinkedPlaybackObservation(1_000L)
        val missing = playing.observePause(0L, 13_000L)
        val invalid = playing.observePause(14_000L, 13_001L)
        assertTrue(missing.isWithinPauseGrace(13_000L))
        assertFalse(missing.isWithinPauseGrace(13_001L))
        assertFalse(invalid.isWithinPauseGrace(13_001L))
    }

    @Test
    fun seekingWhilePausedDoesNotResetTheGracePeriod() {
        val paused = LinkedPlaybackObservation(1_000L).observePause(3_000L, 3_000L)
        val afterSeek = paused.observePause(16_000L, 16_000L)
        assertFalse(afterSeek.isWithinPauseGrace(16_000L))
    }
}
