package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeSignalGuardPolicyTest {
    private val headset = "AA:BB:CC:DD:EE:01"
    private val second = "AA:BB:CC:DD:EE:02"
    private val policy = HandsFreeSignalGuardPolicy()

    private fun sample(
        at: Long,
        raw: Int? = -20,
        dbm: Int? = null,
        controller: Boolean = true,
        address: String? = headset,
        routeKnown: Boolean = true,
        bluetooth: Boolean = true,
        enabled: Boolean = true,
        now: Long = at,
        continuityEpoch: Long = 0L
    ) = policy.observe(enabled, routeKnown, bluetooth, address, controller, dbm, raw, at, now, continuityEpoch)

    private fun rawWeak(start: Long = 0L, address: String = headset) {
        for (second in 0..5) assertFalse(sample(start + second * 1_000L, address = address).suspended)
        assertTrue(sample(start + 6_000L, address = address).suspended)
    }

    private fun leWeak(start: Long = 0L, address: String = headset) {
        assertFalse(sample(start, dbm = -80, controller = false, address = address).suspended)
        assertTrue(sample(start + 5_000L, dbm = -80, controller = false, address = address).suspended)
    }

    @Test fun controllerSourceUsesOnlyRawValuesAndNeverFallsBackToDbm() {
        for (second in 0..6) {
            val missing = sample(second * 1_000L, raw = null, dbm = -80)
            assertFalse(missing.suspended)
            assertTrue(missing.awaitingReading)
        }
        for (second in 7..12) {
            assertFalse(sample(second * 1_000L, raw = -20, dbm = -40).suspended)
        }
        // Raw evidence confirms weakness despite an irrelevant strong LE value.
        assertTrue(sample(13_000, raw = -20, dbm = -40).suspended)
    }

    @Test fun leSourceUsesOnlyDbmAndNeverFallsBackToRawValues() {
        for (second in 0..6) {
            val missing = sample(second * 1_000L, raw = -80, controller = false)
            assertFalse(missing.suspended)
            assertTrue(missing.awaitingReading)
        }
        assertFalse(sample(7_000, raw = 0, dbm = -80, controller = false).suspended)
        // LE evidence confirms weakness despite an irrelevant strong raw value.
        assertTrue(sample(12_000, raw = 0, dbm = -80, controller = false).suspended)
    }

    @Test fun confirmedSourceChangesResetBothBackendsEvenForTheSameHeadset() {
        rawWeak()
        assertFalse(sample(7_000, dbm = -80, controller = false).suspended)
        assertTrue(sample(12_000, dbm = -80, controller = false).suspended)
        // Returning to raw must not revive its earlier confirmed suspension.
        rawWeak(start = 13_000)
        // Returning to LE must not revive its earlier confirmed suspension either.
        assertFalse(sample(20_000, dbm = -80, controller = false).suspended)
        assertTrue(sample(25_000, dbm = -80, controller = false).suspended)
    }

    @Test fun anotherControllerHeadsetStartsWithItsOwnEvidence() {
        rawWeak()
        rawWeak(start = 7_000, address = second)
        assertFalse(sample(14_000, address = headset).suspended)
    }

    @Test fun anotherLeHeadsetDoesNotInheritSuspensionOrSampleCount() {
        leWeak()
        assertFalse(sample(6_000, dbm = -80, controller = false, address = second).suspended)
        assertTrue(sample(11_000, dbm = -80, controller = false, address = second).suspended)
        assertFalse(sample(12_000, dbm = -80, controller = false, address = headset).suspended)
    }

    @Test fun unknownRouteCannotSwitchAwayFromAConfirmedRawSuspension() {
        rawWeak()
        val unknown = sample(7_000, raw = 0, dbm = -40, controller = false,
            address = second, routeKnown = false, bluetooth = false)
        assertTrue(unknown.suspended)
        assertTrue(unknown.awaitingReading)
        assertTrue(sample(8_000, raw = -5).suspended)
        assertTrue(sample(9_000, raw = -5).suspended)
        assertTrue(sample(10_000, raw = -5).suspended)
        assertFalse(sample(11_000, raw = -5).suspended)
    }

    @Test fun unknownRouteCannotSwitchAwayFromAConfirmedLeSuspension() {
        leWeak()
        val unknown = sample(6_000, raw = 0, dbm = -40, address = second,
            routeKnown = false, bluetooth = false)
        assertTrue(unknown.suspended)
        assertTrue(unknown.awaitingReading)
        assertTrue(sample(7_000, dbm = -50, controller = false).suspended)
        assertFalse(sample(12_000, dbm = -50, controller = false).suspended)
    }

    @Test fun missingMeasurementKeepsSuspensionWithoutUsingTheOtherValueField() {
        rawWeak()
        val rawMissing = sample(7_000, raw = null, dbm = -40)
        assertTrue(rawMissing.suspended)
        assertTrue(rawMissing.awaitingReading)
        assertTrue(sample(8_000, raw = -5).suspended)
        assertTrue(sample(9_000, raw = -5).suspended)
        assertTrue(sample(10_000, raw = -5).suspended)
        assertFalse(sample(11_000, raw = -5).suspended)
        leWeak(start = 12_000)
        val leMissing = sample(18_000, raw = 0, dbm = null, controller = false)
        assertTrue(leMissing.suspended)
        assertTrue(leMissing.awaitingReading)
        assertTrue(sample(19_000, dbm = -50, controller = false).suspended)
        assertFalse(sample(24_000, dbm = -50, controller = false).suspended)
    }

    @Test fun missingAndRedactedIdentitiesCannotResetOrRecoverAWeakHeadset() {
        rawWeak()
        val unresolved = listOf(null, "", "  ", "02:00:00:00:00:00", "00:00:00:00:00:00", "redacted")
        unresolved.forEachIndexed { index, address ->
            val state = sample(7_000L + index * 1_000L, raw = 0, dbm = -40,
                controller = false, address = address)
            assertTrue(state.suspended)
            assertTrue(state.awaitingReading)
        }
        assertTrue(sample(13_000, raw = -5).suspended)
        assertTrue(sample(14_000, raw = -5).suspended)
        assertTrue(sample(15_000, raw = -5).suspended)
        assertFalse(sample(16_000, raw = -5).suspended)
    }

    @Test fun redactedIdentityBreaksAnUnfinishedRawConfirmation() {
        for (second in 0..4) assertFalse(sample(second * 1_000L).suspended)
        val unknown = sample(5_000, address = "02:00:00:00:00:00")
        assertFalse(unknown.suspended)
        assertTrue(unknown.awaitingReading)
        for (second in 6..11) assertFalse(sample(second * 1_000L).suspended)
        assertTrue(sample(12_000).suspended)
    }

    @Test fun confirmedNewIdentityCanResetEvenBeforeItsFirstMeasurement() {
        rawWeak()
        val newHeadset = sample(7_000, raw = null, address = second)
        assertFalse(newHeadset.suspended)
        assertTrue(newHeadset.awaitingReading)
        rawWeak(start = 8_000, address = second)
        val newSource = sample(15_000, raw = -20, dbm = null,
            controller = false, address = second)
        assertFalse(newSource.suspended)
        assertTrue(newSource.awaitingReading)
    }

    @Test fun addressCaseAndSurroundingSpacesDoNotInventAnotherHeadset() {
        for (second in 0..5) {
            val spelling = if (second % 2 == 0) headset else " ${headset.lowercase()} "
            assertFalse(sample(second * 1_000L, address = spelling).suspended)
        }
        assertTrue(sample(6_000, address = headset.lowercase()).suspended)
        assertTrue(sample(7_000, raw = -8, address = " $headset ").suspended)
    }

    @Test fun confirmedPhoneRouteDisableAndExplicitResetClearEveryBackend() {
        rawWeak()
        val phone = sample(7_000, routeKnown = true, bluetooth = false, address = null)
        assertFalse(phone.suspended)
        assertFalse(phone.awaitingReading)
        rawWeak(start = 8_000)
        val disabled = sample(15_000, enabled = false, routeKnown = false, address = null)
        assertFalse(disabled.suspended)
        assertFalse(disabled.awaitingReading)
        leWeak(start = 16_000)
        policy.reset()
        assertFalse(sample(22_000, dbm = -80, controller = false).suspended)
        assertTrue(sample(27_000, dbm = -80, controller = false).suspended)
    }

    @Test fun noConfirmedIdentityCannotInventAnInitialSuspension() {
        for (second in 0..10) {
            val unknown = sample(second * 1_000L, raw = -100, dbm = -100,
                controller = second % 2 == 0, address = second.toString(), routeKnown = false)
            assertFalse(unknown.suspended)
            assertTrue(unknown.awaitingReading)
        }
        assertFalse(sample(11_000).suspended)
    }

    @Test fun unseenRouteGapBreaksRawWeakConfirmationForTheSameHeadset() {
        for (second in 0..4) {
            assertFalse(sample(second * 1_000L, continuityEpoch = 1L).suspended)
        }
        // Unknown and return events occurred on the worker, but the unknown publication
        // was superseded before main received it. The fresh sample still carries the gap.
        for (second in 5..10) {
            assertFalse(sample(second * 1_000L, continuityEpoch = 3L).suspended)
        }
        assertTrue(sample(11_000, continuityEpoch = 3L).suspended)
    }

    @Test fun unseenRouteGapRestartsRawRecoveryWithoutClearingItsWeakLatch() {
        rawWeak()
        assertTrue(sample(7_000, raw = -5).suspended)
        assertTrue(sample(8_000, raw = -5).suspended)
        assertTrue(sample(9_000, raw = -5, continuityEpoch = 2L).suspended)
        assertTrue(sample(10_000, raw = -5, continuityEpoch = 2L).suspended)
        assertTrue(sample(11_000, raw = -5, continuityEpoch = 2L).suspended)
        assertFalse(sample(12_000, raw = -5, continuityEpoch = 2L).suspended)
    }

    @Test fun unseenRouteGapBreaksLeWeakConfirmationForTheSameHeadset() {
        assertFalse(sample(0, dbm = -80, controller = false, continuityEpoch = 1L).suspended)
        assertFalse(sample(1_000, dbm = -80, controller = false, continuityEpoch = 3L).suspended)
        assertTrue(sample(2_000, dbm = -80, controller = false, continuityEpoch = 3L).suspended)
    }

    @Test fun unseenRouteGapRestartsLeRecoveryWithoutClearingItsWeakLatch() {
        leWeak()
        assertTrue(sample(6_000, dbm = -50, controller = false).suspended)
        assertTrue(sample(7_000, dbm = -50, controller = false, continuityEpoch = 2L).suspended)
        assertFalse(sample(8_000, dbm = -50, controller = false, continuityEpoch = 2L).suspended)
    }
}
