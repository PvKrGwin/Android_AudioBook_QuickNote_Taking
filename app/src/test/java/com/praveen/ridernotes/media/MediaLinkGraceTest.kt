package com.praveen.ridernotes.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaLinkGraceTest {
    @Test
    fun pausedMediaIsEligibleThroughTwelveSeconds() {
        assertTrue(MediaControlGateway.isWithinLinkedRecordingGrace(1_000L, 3_000L, 15_000L))
        assertFalse(MediaControlGateway.isWithinLinkedRecordingGrace(1_000L, 3_000L, 15_001L))
    }

    @Test
    fun missingOrInvalidPauseTimeUsesLastPlayingObservation() {
        assertTrue(MediaControlGateway.isWithinLinkedRecordingGrace(1_000L, 0L, 13_000L))
        assertFalse(MediaControlGateway.isWithinLinkedRecordingGrace(1_000L, 0L, 13_001L))
        assertFalse(MediaControlGateway.isWithinLinkedRecordingGrace(1_000L, 14_000L, 13_001L))
    }
}
