package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class HandsFreeBluetoothSignalPolicyTest {
    private val policy = HandsFreeBluetoothSignalPolicy()
    private fun sample(dbm: Int?, at: Long, now: Long = at) =
        policy.observe(true, true, true, dbm, at, now)

    @Test fun weakSignalRequiresTwoDifferentReadings() {
        assertFalse(sample(-80, 1_000).suspended)
        assertFalse(sample(-80, 1_000, 2_000).suspended)
        assertTrue(sample(-80, 6_000).suspended)
    }

    @Test fun oneWeakReadingOrThresholdJitterDoesNotPause() {
        assertFalse(sample(-80, 1_000).suspended)
        assertFalse(sample(-70, 6_000).suspended)
        assertFalse(sample(-80, 11_000).suspended)
        assertTrue(sample(-79, 16_000).suspended)
    }

    @Test fun recoveryRequiresTwoStrongReadingsAndRejectsJitter() {
        sample(-80, 1_000)
        sample(-80, 6_000)
        assertTrue(sample(-70, 11_000).suspended)
        assertTrue(sample(-60, 16_000).suspended)
        assertTrue(sample(-70, 21_000).suspended)
        assertTrue(sample(-60, 26_000).suspended)
        assertTrue(sample(-60, 26_000, 27_000).suspended)
        assertFalse(sample(-60, 31_000).suspended)
    }

    @Test fun unavailableEvidenceDoesNotInventWeakness() {
        for (invalid in listOf<Int?>(null, 127, -128, 21)) {
            val state = sample(invalid, 1_000)
            assertFalse(state.suspended)
            assertTrue(state.awaitingReading)
        }
        assertFalse(sample(-80, 2_000).suspended)
    }

    @Test fun unavailableAfterWeakDoesNotClaimRecovery() {
        sample(-80, 1_000)
        sample(-80, 6_000)
        val unknown = sample(null, 11_000)
        assertTrue(unknown.suspended)
        assertTrue(unknown.awaitingReading)
        assertTrue(sample(-60, 16_000).suspended)
        assertFalse(sample(-60, 21_000).suspended)
    }

    @Test fun staleFutureAndReplayedSamplesCannotSatisfyDebounce() {
        sample(-80, 1_000)
        assertFalse(sample(-80, 500, 2_000).suspended)
        assertFalse(sample(-80, 5_000, 4_000).suspended)
        assertFalse(sample(-80, 6_000).suspended)
        assertTrue(sample(-80, 11_000).suspended)
        val stale = sample(-50, 11_000, 30_000)
        assertTrue(stale.suspended)
        assertTrue(stale.awaitingReading)
        assertTrue(sample(-50, 31_000).suspended)
        assertFalse(sample(-50, 36_000).suspended)
    }

    @Test fun onlyConfirmedPhoneModeOrDisabledSettingClearsTheLatch() {
        sample(-80, 1_000)
        sample(-80, 6_000)
        assertTrue(policy.observe(true, false, false, null, null, 11_000).suspended)
        assertFalse(policy.observe(true, true, false, null, null, 12_000).suspended)
        assertFalse(sample(-80, 16_000).suspended)
        assertTrue(sample(-80, 21_000).suspended)
        assertFalse(policy.observe(false, false, true, null, null, 22_000).suspended)
    }

    @Test fun bothReasonsMustClearBeforeWakeListeningCanResume() {
        assertEquals(2, handsFreeSuspensionReasons(true, true).size)
        assertEquals(setOf(HandsFreeSuspensionReason.POCKET), handsFreeSuspensionReasons(false, true))
        assertEquals(setOf(HandsFreeSuspensionReason.WEAK_BLUETOOTH), handsFreeSuspensionReasons(true, false))
        assertTrue(handsFreeSuspensionReasons(false, false).isEmpty())
    }
}
