package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.HandsFreeControllerSignalPolicy.State
import org.junit.Assert.*
import org.junit.Test

class HandsFreeControllerSignalPolicyTest {
    private val policy = HandsFreeControllerSignalPolicy()

    @Test fun weakRequiresMoreThanSixSecondsOfDistinctMeasurementTime() {
        for (at in 0L..6_000L step 1_000L) {
            assertFalse(sample(-17, at, now = at + 2_000L).suspended)
        }
        assertTrue(sample(-17, 6_001, now = 8_001).suspended)
    }

    @Test fun exactMinusSixteenAndOldThresholdNeverSuspend() {
        for (at in 0L..10_000L step 1_000L) assertFalse(sample(-16, at).suspended)
        for (at in 11_000L..20_000L step 1_000L) assertFalse(sample(-11, at).suspended)
    }

    @Test fun exactMinusFiveNeverRecovers() {
        confirmWeak()
        for (at in 7_000L..13_000L step 1_000L) assertTrue(sample(-5, at).suspended)
        for (at in 14_000L..16_000L step 1_000L) assertTrue(sample(-4, at).suspended)
        assertFalse(sample(-4, 17_000L).suspended)
    }

    @Test fun fiveQuickSamplesAreNotSixSeconds() {
        for (at in 0L..400L step 100L) assertFalse(sample(-20, at).suspended)
    }

    @Test fun exactlyMinusSixteenBreaksTheWeakCandidate() {
        for (at in listOf(0L, 2_000L, 4_000L)) assertFalse(sample(-17, at).suspended)
        assertFalse(sample(-16, 5_000).suspended)
        for (at in listOf(6_000L, 8_000L, 10_000L, 12_000L)) {
            assertFalse(sample(-17, at).suspended)
        }
        assertTrue(sample(-17, 12_001).suspended)
    }

    @Test fun mediaDiagnosticSequenceDoesNotConfirmAtTheNewThreshold() {
        // Synthetic exact one-second spacing; the report did not calibrate metres.
        val raw = listOf(0, 0, 0, 0, -2, -10, -5, -8, -12, -17, -20, -18, -16, -18, -17)
        raw.forEachIndexed { index, value ->
            assertEquals("sample $index", false,
                sample(value, index * 1_000L).suspended)
        }
    }

    @Test fun recoveryRequiresAboveMinusFiveAndIncludesExactlyThreeSeconds() {
        confirmWeak()
        assertTrue(sample(-4, 7_000).suspended)
        assertTrue(sample(-4, 9_000).suspended)
        assertTrue(sample(-4, 9_999).suspended)
        assertFalse(sample(-4, 10_000).suspended)
    }

    @Test fun deadbandKeepsSuspensionButRestartsRecoveryTiming() {
        confirmWeak()
        assertTrue(sample(-4, 7_000).suspended)
        assertTrue(sample(-5, 8_000).suspended)
        assertTrue(sample(-4, 9_000).suspended)
        assertTrue(sample(-4, 10_000).suspended)
        assertTrue(sample(-4, 11_000).suspended)
        assertFalse(sample(-4, 12_000).suspended)
    }

    @Test fun duplicatePollingCannotAdvanceOrReverseAWeakCandidate() {
        for (at in 0L..6_000L step 1_000L) assertFalse(sample(-17, at).suspended)
        assertFalse(sample(-17, 6_000, now = 6_001).suspended)
        assertFalse(sample(0, 6_000, now = 7_000).suspended)
        assertTrue(sample(-17, 6_001, now = 7_001).suspended)
    }

    @Test fun duplicatePollingCannotConfirmRecovery() {
        confirmWeak()
        assertTrue(sample(0, 7_000).suspended)
        assertTrue(sample(0, 7_000, now = 9_000).suspended)
        assertTrue(sample(0, 9_000).suspended)
        assertTrue(sample(0, 9_000, now = 10_000).suspended)
        assertFalse(sample(0, 10_000).suspended)
    }

    @Test fun outOfOrderReadingCannotReplaceTheLatestDirection() {
        for (at in listOf(0L, 2_000L, 4_000L)) assertFalse(sample(-17, at).suspended)
        assertFalse(sample(0, 3_000, now = 4_500).suspended)
        assertFalse(sample(-17, 5_000).suspended)
        assertFalse(sample(-17, 6_000).suspended)
        assertTrue(sample(-17, 6_001).suspended)
    }

    @Test fun exactlyTwoAndAHalfSecondGapsAreAllowedButLongerGapsRestart() {
        for (at in listOf(0L, 2_500L, 5_000L, 6_000L)) assertFalse(sample(-17, at).suspended)
        assertTrue(sample(-17, 6_001).suspended)

        policy.reset()
        for (at in listOf(0L, 2_000L, 4_000L, 6_501L, 9_001L, 11_501L, 12_501L)) {
            assertFalse(sample(-17, at).suspended)
        }
        assertTrue(sample(-17, 12_502).suspended)
    }

    @Test fun missingEvidenceBreaksCandidateAndReplayCannotRestartIt() {
        for (at in listOf(0L, 2_000L, 4_000L)) assertFalse(sample(-17, at).suspended)
        assertEquals(State(awaitingReading = true), sample(null, 4_500))
        assertFalse(sample(-17, 4_000, now = 4_600).suspended)
        for (at in listOf(5_000L, 7_000L, 9_000L, 11_000L)) {
            assertFalse(sample(-17, at).suspended)
        }
        assertTrue(sample(-17, 11_001).suspended)
    }

    @Test fun missingOrSentinelRawValuesKeepSuspensionAndBreakRecovery() {
        for (invalid in listOf<Int?>(null, 127, -128, 128, -129, Int.MIN_VALUE, Int.MAX_VALUE)) {
            policy.reset()
            confirmWeak()
            assertTrue(sample(0, 7_000).suspended)
            assertEquals(State(suspended = true, awaitingReading = true), sample(invalid, 8_000))
            assertTrue(sample(0, 9_000).suspended)
            assertTrue(sample(0, 10_000).suspended)
            assertTrue(sample(0, 11_000).suspended)
            assertFalse(sample(0, 12_000).suspended)
        }
    }

    @Test fun rawZeroAndTheAcceptedRangeEndpointsRemainUsable() {
        for (at in 0L..6_000L step 1_000L) sample(-127, at)
        assertTrue(sample(-127, 6_001).suspended)
        assertTrue(sample(0, 7_000).suspended)
        assertTrue(sample(126, 9_000).suspended)
        assertFalse(sample(126, 10_000).suspended)
        assertFalse(sample(0, 11_000).awaitingReading)
    }

    @Test fun staleFutureMissingAndNegativeTimestampsNeverProveRecovery() {
        val invalidTimes = listOf(
            Pair<Long?, Long>(null, 8_000),
            Pair<Long?, Long>(8_001, 8_000),
            Pair<Long?, Long>(5_499, 8_000),
            Pair<Long?, Long>(-1, 8_000)
        )
        for ((measured, now) in invalidTimes) {
            policy.reset()
            confirmWeak()
            assertTrue(sample(0, 7_000).suspended)
            assertEquals(State(true, true), observe(0, measured, now))
            assertTrue(sample(0, 9_000).suspended)
            assertTrue(sample(0, 11_000).suspended)
            assertFalse(sample(0, 12_000).suspended)
        }
    }

    @Test fun freshnessIncludesExactlyTwoAndAHalfSeconds() {
        assertFalse(sample(-20, 0, now = 2_500).awaitingReading)
        assertEquals(State(awaitingReading = true), sample(-20, 0, now = 2_501))
        assertEquals(State(awaitingReading = true), sample(-20, -1, now = -1))
    }

    @Test fun unknownRouteAndIdentityKeepSuspensionButBreakRecovery() {
        confirmWeak()
        assertTrue(sample(0, 7_000).suspended)
        assertEquals(State(true, true), observe(0, 8_000, 8_000,
            routeKnown = false, bluetooth = false, address = OTHER_HEADSET))
        assertEquals(State(true, true), observe(null, null, 8_100, address = null))
        assertEquals(State(true, true), observe(null, null, 8_200, address = " "))
        assertTrue(sample(0, 9_000).suspended)
        assertTrue(sample(0, 11_000).suspended)
        assertFalse(sample(0, 12_000).suspended)
    }

    @Test fun confirmedHeadsetSwitchCannotInheritSuspensionOrCandidateTime() {
        confirmWeak()
        assertTrue(sample(-17, 7_000, address = " aa:bb:cc:dd:ee:ff ").suspended)
        assertEquals(State(awaitingReading = true), observe(null, null, 7_500,
            address = OTHER_HEADSET))
        for (at in listOf(8_000L, 10_000L, 12_000L, 14_000L)) {
            assertFalse(sample(-17, at, address = OTHER_HEADSET).suspended)
        }
        assertTrue(sample(-17, 14_001, address = OTHER_HEADSET).suspended)
    }

    @Test fun aCandidateAlsoCannotSpanTwoKnownHeadsets() {
        for (at in listOf(0L, 2_000L, 4_000L)) assertFalse(sample(-17, at).suspended)
        for (at in listOf(5_000L, 7_000L, 9_000L, 11_000L)) {
            assertFalse(sample(-17, at, address = OTHER_HEADSET).suspended)
        }
        assertTrue(sample(-17, 11_001, address = OTHER_HEADSET).suspended)
    }

    @Test fun onlyConfirmedPhoneRouteOrDisabledSettingClearsMissingEvidenceLatch() {
        confirmWeak()
        assertEquals(State(true, true), observe(null, null, 7_000,
            routeKnown = false, bluetooth = false))
        assertEquals(State(), observe(null, null, 8_000, bluetooth = false))
        confirmWeak(start = 9_000)
        assertEquals(State(), observe(null, null, 16_000,
            enabled = false, routeKnown = false))
        assertFalse(sample(-20, 17_000).suspended)
    }

    @Test fun stopClearsEvidenceAndPolicyCanBeUsedForAnotherSession() {
        confirmWeak()
        assertEquals(State(), policy.stop())
        assertEquals(State(), policy.stop())
        assertFalse(sample(-20, 7_000).suspended)
        policy.reset()
        assertFalse(sample(-20, 0).suspended)
    }

    @Test fun durationArithmeticRemainsSafeNearLongLimit() {
        val start = Long.MAX_VALUE - 10_000L
        for (elapsed in 0L..6_000L step 1_000L) {
            assertFalse(sample(-20, start + elapsed).suspended)
        }
        assertTrue(sample(-20, start + 6_001L).suspended)
        assertTrue(sample(0, start + 7_000L).suspended)
        assertTrue(sample(0, start + 9_000L).suspended)
        assertFalse(sample(0, start + 10_000L).suspended)
    }

    private fun confirmWeak(start: Long = 0L) {
        for (elapsed in 0L..6_000L step 1_000L) {
            assertFalse(sample(-20, start + elapsed).suspended)
        }
        assertTrue(sample(-20, start + 6_001L).suspended)
    }

    private fun sample(raw: Int?, at: Long, now: Long = at, address: String = HEADSET): State =
        observe(raw, at, now, address = address)

    private fun observe(
        raw: Int?,
        measuredAt: Long?,
        now: Long,
        enabled: Boolean = true,
        routeKnown: Boolean = true,
        bluetooth: Boolean = true,
        address: String? = HEADSET
    ): State = policy.observe(enabled, routeKnown, bluetooth, address, raw, measuredAt, now)

    companion object {
        private const val HEADSET = "AA:BB:CC:DD:EE:FF"
        private const val OTHER_HEADSET = "11:22:33:44:55:66"
    }
}
