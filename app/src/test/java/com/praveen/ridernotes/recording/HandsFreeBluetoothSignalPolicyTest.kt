package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class HandsFreeBluetoothSignalPolicyTest {
    private val policy = HandsFreeBluetoothSignalPolicy()
    private fun sample(dbm: Int?, at: Long, now: Long = at) =
        policy.observe(true, true, true, dbm, at, now)

    @Test fun earlierWeakCutoffRequiresTwoDifferentReadings() {
        // This level did not cross the previous -75 dBm cutoff.
        assertFalse(sample(-68, 1_000).suspended)
        assertFalse(sample(-68, 1_000, 2_000).suspended)
        assertTrue(sample(-68, 6_000).suspended)
    }

    @Test fun oneWeakReadingOrThresholdJitterDoesNotPause() {
        assertFalse(sample(-65, 1_000).suspended)
        assertFalse(sample(-64, 6_000).suspended)
        assertFalse(sample(-65, 11_000).suspended)
        assertTrue(sample(-65, 16_000).suspended)
    }

    @Test fun recoveryRequiresTwoStrongReadingsAndRejectsJitter() {
        sample(-80, 1_000)
        sample(-80, 6_000)
        assertTrue(sample(-60, 11_000).suspended)
        assertTrue(sample(-55, 16_000).suspended)
        assertTrue(sample(-56, 21_000).suspended)
        assertTrue(sample(-55, 26_000).suspended)
        assertTrue(sample(-55, 26_000, 27_000).suspended)
        assertFalse(sample(-55, 31_000).suspended)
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
        assertTrue(sample(-50, 16_000).suspended)
        assertFalse(sample(-50, 21_000).suspended)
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

    @Test fun pocketExitUsesShortSpeechEvenWhenBluetoothSignalIsWeak() {
        val expected = "In pocket mode, hence hands-free suspending."
        assertEquals(expected, handsFreeSuspensionSpeech(handsFreeSuspensionReasons(false, true)))
        assertEquals(expected, handsFreeSuspensionSpeech(handsFreeSuspensionReasons(true, true), estimatedAway = true))
    }

    @Test fun nonPocketGuardSpeechIsUnchanged() {
        val weak = handsFreeSuspensionReasons(true, false)
        assertEquals("Hands-free mode is temporarily suspended. You appear to be more than three metres away from your phone.",
            handsFreeSuspensionSpeech(weak, estimatedAway = true))
        assertEquals("The Bluetooth signal is weak. Hands-free listening is temporarily paused.",
            handsFreeSuspensionSpeech(weak))
        assertEquals("Hands-free listening resumed.", handsFreeSuspensionSpeech(emptySet()))
    }

    @Test fun bluetoothRecoveryCannotClearAConfirmedPocketExit() {
        val pocketExit = HandsFreePocketExitPolicy()
        pocketExit.observe(true)
        sample(-80, 1_000)
        val weak = sample(-80, 6_000)
        assertEquals(2, handsFreeSuspensionReasons(weak.suspended, pocketExit.pending).size)
        sample(-50, 11_000)
        val recovered = sample(-50, 16_000)
        pocketExit.observe(false)
        assertEquals(setOf(HandsFreeSuspensionReason.POCKET),
            handsFreeSuspensionReasons(recovered.suspended, pocketExit.pending))
        pocketExit.reset()
        assertTrue(handsFreeSuspensionReasons(recovered.suspended, pocketExit.pending).isEmpty())
    }
}
