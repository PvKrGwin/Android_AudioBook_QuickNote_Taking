package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.HandsFreeMicrophoneRecovery.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class HandsFreeMicrophoneRecoveryTest {
    @Test
    fun transientRouteLossRecoversWithoutChangingTheRoute() {
        val recovery = HandsFreeMicrophoneRecovery(3_000L)
        assertEquals(Action.CONTINUE, recovery.observe(0L, hasRoute = true, sampleCount = 640))
        assertEquals(Action.CONTINUE, recovery.observe(100L, hasRoute = false, sampleCount = 640))
        assertEquals(Action.CONTINUE, recovery.observe(3_099L, hasRoute = false, sampleCount = 640))
        assertEquals(Action.CONTINUE, recovery.observe(3_100L, hasRoute = true, sampleCount = 640))
    }

    @Test
    fun missingRouteGetsOnePhoneRetryThenFailsAtTheBound() {
        val recovery = HandsFreeMicrophoneRecovery(3_000L)
        assertEquals(Action.CONTINUE, recovery.observe(100L, hasRoute = false, sampleCount = 640))
        assertEquals(Action.RETRY_PHONE, recovery.observe(3_100L, hasRoute = false, sampleCount = 640))
        assertEquals(Action.CONTINUE, recovery.observe(6_099L, hasRoute = false, sampleCount = 640))
        assertEquals(Action.FAIL, recovery.observe(6_100L, hasRoute = false, sampleCount = 640))
        assertEquals(Action.FAIL, recovery.observe(9_100L, hasRoute = false, sampleCount = 640))
    }

    @Test
    fun zeroReadsDoNotKeepAnAvailableRouteAliveForever() {
        val recovery = HandsFreeMicrophoneRecovery(3_000L)
        assertEquals(Action.CONTINUE, recovery.observe(100L, hasRoute = true, sampleCount = 0))
        assertEquals(Action.RETRY_PHONE, recovery.observe(3_100L, hasRoute = true, sampleCount = 0))
        assertEquals(Action.FAIL, recovery.observe(6_100L, hasRoute = true, sampleCount = 0))
    }

    @Test
    fun usableAudioRestoresTheRecoveryBudgetForALaterRouteLoss() {
        val recovery = HandsFreeMicrophoneRecovery(3_000L)
        recovery.observe(100L, hasRoute = false, sampleCount = 0)
        assertEquals(Action.RETRY_PHONE, recovery.observe(3_100L, hasRoute = false, sampleCount = 0))
        assertEquals(Action.CONTINUE, recovery.observe(3_200L, hasRoute = true, sampleCount = 640))
        assertEquals(Action.CONTINUE, recovery.observe(10_000L, hasRoute = false, sampleCount = 0))
        assertEquals(Action.CONTINUE, recovery.observe(12_999L, hasRoute = false, sampleCount = 0))
        assertEquals(Action.RETRY_PHONE, recovery.observe(13_000L, hasRoute = false, sampleCount = 0))
    }

    @Test
    fun routeMetadataWithoutAudioDoesNotRestartTheDeadline() {
        val recovery = HandsFreeMicrophoneRecovery(3_000L)
        recovery.observe(100L, hasRoute = false, sampleCount = 0)
        assertEquals(Action.CONTINUE, recovery.observe(3_000L, hasRoute = true, sampleCount = 0))
        assertEquals(Action.RETRY_PHONE, recovery.observe(3_100L, hasRoute = true, sampleCount = 0))
        assertEquals(Action.CONTINUE, recovery.observe(6_000L, hasRoute = false, sampleCount = 640))
        assertEquals(Action.FAIL, recovery.observe(6_100L, hasRoute = false, sampleCount = 640))
    }
}
