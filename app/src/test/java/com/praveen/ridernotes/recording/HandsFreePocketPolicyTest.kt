package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreePocketPolicyTest {
    @Test fun darknessAloneOrCoverageWithScreenOnNeverPauses() {
        val policy = started(screenInteractive = true)
        policy.proximity(0f, 5f, 100L, 100L)
        policy.light(0f, 100L, 100L)
        assertFalse(policy.evaluate(10_000L).state.shouldSuspend)
        assertNull(policy.evaluate(10_000L).nextCheckAtElapsedMs)

        policy.proximity(5f, 5f, 10_001L, 10_001L)
        policy.screenChanged(false, 10_001L)
        assertFalse(policy.evaluate(20_000L).state.shouldSuspend)
        assertNull(policy.evaluate(20_000L).nextCheckAtElapsedMs)

        policy.light(100f, 20_001L, 20_001L)
        policy.proximity(0f, 5f, 20_001L, 20_001L)
        assertFalse(policy.evaluate(30_000L).state.shouldSuspend)
        assertNull(policy.evaluate(30_000L).nextCheckAtElapsedMs)
    }

    @Test fun coverageMustRemainStableAndDuplicateReadingsDoNotExtendTheDeadline() {
        val policy = started()
        policy.proximity(0f, 5f, 100L, 100L)
        assertEquals(2_600L, policy.light(1f, 100L, 100L).nextCheckAtElapsedMs)
        assertEquals(2_600L, policy.proximity(0f, 5f, 500L, 500L).nextCheckAtElapsedMs)
        assertFalse(policy.evaluate(2_599L).state.shouldSuspend)
        assertTrue(policy.evaluate(2_600L).state.shouldSuspend)
        assertNull(policy.evaluate(2_600L).nextCheckAtElapsedMs)
    }

    @Test fun briefCoverageDoesNotPauseAndTheNextAttemptGetsAFullDebounce() {
        val policy = started()
        policy.light(0f, 100L, 100L)
        policy.proximity(0f, 5f, 100L, 100L)
        assertNull(policy.proximity(5f, 5f, 2_500L, 2_500L).nextCheckAtElapsedMs)
        assertFalse(policy.evaluate(2_600L).state.shouldSuspend)
        assertEquals(5_500L, policy.proximity(0f, 5f, 3_000L, 3_000L).nextCheckAtElapsedMs)
        assertFalse(policy.evaluate(5_499L).state.shouldSuspend)
        assertTrue(policy.evaluate(5_500L).state.shouldSuspend)
    }

    @Test fun farReadingMustRemainStableBeforeClearingTheEstimate() {
        val policy = pocketed()
        assertEquals(4_000L, policy.proximity(5f, 5f, 3_000L, 3_000L).nextCheckAtElapsedMs)
        assertTrue(policy.evaluate(3_999L).state.shouldSuspend)
        // A brief opening followed by coverage should not clear the estimate.
        assertNull(policy.proximity(0f, 5f, 3_999L, 3_999L).nextCheckAtElapsedMs)
        assertTrue(policy.evaluate(4_000L).state.shouldSuspend)
        policy.proximity(5f, 5f, 4_001L, 4_001L)
        assertFalse(policy.evaluate(5_001L).state.shouldSuspend)
    }

    @Test fun screenOnClearsTheEstimateWithoutWaitingForAnotherSensorEvent() {
        val policy = pocketed()
        assertEquals(4_000L, policy.screenChanged(true, 3_000L).nextCheckAtElapsedMs)
        assertTrue(policy.evaluate(3_999L).state.shouldSuspend)
        assertFalse(policy.evaluate(4_000L).state.shouldSuspend)
        assertNull(policy.evaluate(4_000L).nextCheckAtElapsedMs)
    }

    @Test fun separateDarkAndBrightThresholdsAvoidLightLevelFlapping() {
        val policy = started()
        policy.proximity(0f, 5f, 100L, 100L)
        assertNull(policy.light(10f, 100L, 100L).nextCheckAtElapsedMs)
        assertEquals(2_700L, policy.light(5f, 200L, 200L).nextCheckAtElapsedMs)
        assertTrue(policy.evaluate(2_700L).state.shouldSuspend)
        assertNull(policy.light(14.9f, 3_000L, 3_000L).nextCheckAtElapsedMs)
        assertEquals(4_100L, policy.light(15f, 3_100L, 3_100L).nextCheckAtElapsedMs)
        assertFalse(policy.evaluate(4_100L).state.shouldSuspend)
        assertNull(policy.light(10f, 4_200L, 4_200L).nextCheckAtElapsedMs)
    }

    @Test fun unchangedOnChangeReadingsRemainValidWithoutPolling() {
        val policy = pocketed()
        val before = policy.evaluate(3_000L)
        val anHourLater = policy.evaluate(3_603_000L)
        assertEquals(before, anHourLater)
        assertTrue(anHourLater.state.shouldSuspend)
        assertNull(anHourLater.nextCheckAtElapsedMs)
    }

    @Test fun aNewRegistrationDiscardsOldSamplesAndPendingTimers() {
        val policy = pocketed()
        policy.start(true, true, false, 10_000L)
        policy.proximity(0f, 5f, 9_999L, 10_001L)
        policy.light(0f, 9_999L, 10_001L)
        assertEquals(HandsFreePocketStatus.WAITING, policy.evaluate(20_000L).state.status)
        assertNull(policy.evaluate(20_000L).nextCheckAtElapsedMs)
        policy.proximity(0f, 5f, 20_001L, 20_001L)
        assertEquals(22_501L, policy.light(0f, 20_001L, 20_001L).nextCheckAtElapsedMs)
        assertFalse(policy.evaluate(22_500L).state.shouldSuspend)
    }

    @Test fun staleOutOfOrderAndFutureEventsCannotChangeNewerEvidence() {
        val policy = started()
        policy.proximity(5f, 5f, 200L, 200L)
        policy.light(100f, 200L, 200L)
        policy.proximity(0f, 5f, 199L, 300L)
        policy.light(0f, 400L, 300L)
        assertFalse(policy.evaluate(10_000L).state.shouldSuspend)
        assertNull(policy.evaluate(10_000L).nextCheckAtElapsedMs)
    }

    @Test fun delayedEvidenceStillNeedsTheFullConfirmationDelayFromReceipt() {
        val policy = started()
        policy.proximity(0f, 5f, 100L, 10_000L)
        val update = policy.light(0f, 100L, 10_000L)
        assertEquals(12_500L, update.nextCheckAtElapsedMs)
        assertFalse(update.state.shouldSuspend)
    }

    @Test fun disabledUnavailableAndInvalidSensorsDoNotAssertPocketCoverage() {
        val policy = pocketed()
        val disabled = policy.stop()
        assertEquals(HandsFreePocketStatus.DISABLED, disabled.state.status)
        assertFalse(disabled.state.shouldSuspend)
        assertNull(disabled.nextCheckAtElapsedMs)
        val unavailable = policy.start(true, false, false, 10_000L, "Light sensor unavailable.")
        policy.proximity(0f, 5f, 10_001L, 10_001L)
        policy.light(0f, 10_001L, 10_001L)
        assertEquals(unavailable, policy.evaluate(20_000L))
        assertEquals("Light sensor unavailable.", unavailable.state.diagnostic)
        assertFalse(unavailable.state.shouldSuspend)

        val active = pocketed()
        val invalid = active.light(Float.NaN, 3_000L, 3_000L)
        assertEquals(HandsFreePocketStatus.WAITING, invalid.state.status)
        assertFalse(invalid.state.shouldSuspend)
        assertNull(invalid.nextCheckAtElapsedMs)
    }

    @Test fun proximityUsesTheDevicesMaximumRangeForShortRangeSensors() {
        val policy = started()
        policy.light(0f, 100L, 100L)
        assertNull(policy.proximity(1f, 1f, 100L, 100L).nextCheckAtElapsedMs)
        assertEquals(2_700L, policy.proximity(0f, 1f, 200L, 200L).nextCheckAtElapsedMs)
    }

    private fun started(screenInteractive: Boolean = false) = HandsFreePocketPolicy().apply {
        start(true, true, screenInteractive, 100L)
    }

    private fun pocketed() = started().apply {
        proximity(0f, 5f, 100L, 100L)
        light(0f, 100L, 100L)
        evaluate(2_600L)
    }
}
