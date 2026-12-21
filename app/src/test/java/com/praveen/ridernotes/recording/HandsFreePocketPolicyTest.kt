package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreePocketPolicyTest {
    private fun headsetWithOldLight() = started(screenInteractive = true).apply {
        light(60f, 150L, 150L)
        bluetoothSelected(true, true, 200L)
        screenChanged(false, 300L)
    }

    @Test fun newHeadsetCoverageRechecksStaleLightOnceAndSuppressesSignalWhileWaiting() {
        val policy = headsetWithOldLight()
        val start = policy.proximity(0f, 5f, 400L, 400L)
        assertEquals(HandsFreePocketPolicy.Recheck.LIGHT, start.recheckSensor)
        assertTrue(start.state.suppressSignal)
        assertEquals(5_400L, start.nextCheckAtElapsedMs)
        assertEquals(HandsFreePocketPolicy.Recheck.NONE, policy.bluetoothSelected(true, false, 500L).recheckSensor)
        assertFalse(policy.evaluate(5_399L).state.shouldSuspend)
        assertTrue(policy.evaluate(5_400L).state.shouldSuspend)
        assertTrue(policy.evaluate(25_000L).state.suppressSignal)
        assertTrue(policy.proximity(5f, 5f, 25_100L, 25_100L).state.suppressSignal)
        assertFalse(policy.evaluate(26_100L).state.suppressSignal)
    }

    @Test fun freshLightVetoesHeadsetFallbackOrStartsNormalConfirmation() {
        for (lux in listOf(2f, 3f, 4f, 100f)) {
            val policy = headsetWithOldLight()
            policy.proximity(0f, 5f, 400L, 400L)
            assertFalse(policy.light(lux, 1_000L, 1_000L).state.suppressSignal)
            assertFalse(policy.evaluate(8_000L).state.shouldSuspend)
        }
        val normal = headsetWithOldLight()
        normal.proximity(0f, 5f, 400L, 400L)
        assertEquals(3_500L, normal.light(1f, 1_000L, 1_000L).nextCheckAtElapsedMs)
        assertTrue(normal.evaluate(3_500L).state.shouldSuspend)
    }

    @Test fun oldCoverageScreenOnFarOrHeadsetLossCannotCompleteFallback() {
        val stale = headsetWithOldLight()
        assertFalse(stale.proximity(0f, 5f, 250L, 400L).state.suppressSignal)
        for (event in listOf("screen", "far", "phone")) {
            val policy = headsetWithOldLight()
            policy.proximity(0f, 5f, 400L, 400L)
            when (event) {
                "screen" -> policy.screenChanged(true, 4_500L)
                "far" -> policy.proximity(5f, 5f, 4_500L, 4_500L)
                else -> policy.bluetoothSelected(false, false, 4_500L)
            }
            assertFalse(policy.evaluate(6_000L).state.suppressSignal)
        }
    }

    @Test fun headsetDarknessRetriesProximityButCannotAloneSwitchTheMic() {
        val policy = headsetWithOldLight()
        assertEquals(HandsFreePocketPolicy.Recheck.PROXIMITY, policy.light(0f, 400L, 400L).recheckSensor)
        assertEquals(HandsFreePocketPolicy.Recheck.NONE, policy.light(0f, 600L, 600L).recheckSensor)
        assertFalse(policy.evaluate(6_000L).state.shouldSuspend)
        assertEquals(8_600L, policy.proximity(0f, 5f, 6_100L, 6_100L).nextCheckAtElapsedMs)
    }

    @Test fun pendingCoverageSuppressesSignalBeforeItCanSwitchMicrophones() {
        val policy = started()
        assertFalse(policy.proximity(0f, 5f, 100L, 100L).state.suppressSignal)
        val pending = policy.light(1f, 100L, 100L).state
        assertTrue(pending.entryPending)
        assertTrue(pending.suppressSignal)
        assertFalse(pending.shouldSuspend)
        assertFalse(policy.light(Float.NaN, 200L, 200L).state.suppressSignal)
        assertTrue(policy.light(1f, 300L, 300L).state.suppressSignal)
        assertFalse(policy.light(3f, 400L, 400L).state.suppressSignal)
        policy.light(0f, 500L, 500L)
        val confirmed = policy.evaluate(3_000L).state
        assertFalse(confirmed.entryPending)
        assertTrue(confirmed.shouldSuspend)
        assertTrue(confirmed.suppressSignal)
        assertTrue(policy.light(Float.NaN, 3_100L, 3_100L).state.suppressSignal)
        assertTrue(policy.screenChanged(true, 3_200L).state.suppressSignal)
        assertFalse(policy.evaluate(4_200L).state.suppressSignal)
    }

    @Test fun screenStateSampledWithSensorsHandlesDelayedScreenBroadcasts() {
        val policy = started(screenInteractive = true)
        policy.proximity(0f, 5f, 100L, 100L)
        val off = policy.light(1f, 200L, 200L, screenInteractive = false)
        assertTrue(off.state.entryPending)
        // A screen-on sample at the exact deadline cannot confirm stale coverage.
        val on = policy.proximity(0f, 5f, 2_700L, 2_700L, screenInteractive = true)
        assertFalse(on.state.suppressSignal)
        assertFalse(on.state.shouldSuspend)
        assertEquals("NEAR · 1.0 lux · checking pocket", on.state.lastScreenOffReading)
        assertTrue(on.state.diagnostic.contains("Last screen-off reading"))
        assertNull(policy.stop().state.lastScreenOffReading)
    }

    @Test fun acquisitionWindowsAreBoundedToScreenOffAndFirstNear() {
        val policy = started(screenInteractive = true)
        assertEquals(HandsFreePocketPolicy.SensorWindow.START, policy.screenChanged(false, 200L).sensorWindow)
        assertEquals(HandsFreePocketPolicy.SensorWindow.KEEP, policy.screenChanged(false, 300L).sensorWindow)
        assertEquals(HandsFreePocketPolicy.SensorWindow.START, policy.proximity(0f, 5f, 400L, 400L).sensorWindow)
        assertEquals(HandsFreePocketPolicy.SensorWindow.KEEP, policy.proximity(0f, 5f, 500L, 500L).sensorWindow)
        assertEquals(HandsFreePocketPolicy.SensorWindow.END, policy.screenChanged(true, 600L).sensorWindow)
        assertEquals(HandsFreePocketPolicy.SensorWindow.START, policy.screenChanged(false, 700L).sensorWindow)
    }

    @Test fun screenOnlyIsOptInAndKeepsBothDebouncesWithoutSensors() {
        val policy = HandsFreePocketPolicy()
        assertEquals(HandsFreePocketStatus.UNAVAILABLE, policy.start(true, false, false, 100L).state.status)
        val off = policy.start(true, false, false, 200L, screenOffOnly = true)
        assertEquals(HandsFreePocketPolicy.SensorWindow.END, off.sensorWindow)
        assertTrue(off.state.diagnostic.contains("Screen-only"))
        assertTrue(off.state.suppressSignal)
        assertFalse(policy.evaluate(2_699L).state.shouldSuspend)
        assertTrue(policy.evaluate(2_700L).state.shouldSuspend)
        assertTrue(policy.screenChanged(true, 3_000L).state.suppressSignal)
        assertTrue(policy.evaluate(3_999L).state.shouldSuspend)
        assertFalse(policy.evaluate(4_000L).state.suppressSignal)
        assertFalse(policy.start(false, false, false, 4_100L, screenOffOnly = true).state.suppressSignal)
        assertEquals(HandsFreePocketStatus.UNAVAILABLE, policy.start(true, false, false, 4_200L).state.status)
    }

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

    @Test fun lightMustBeStrictlyBelowTwoToEnterAndStrictlyAboveFourToExit() {
        val policy = started()
        policy.proximity(0f, 5f, 100L, 100L)
        assertNull(policy.light(2f, 100L, 100L).nextCheckAtElapsedMs)
        assertNull(policy.light(4f, 200L, 200L).nextCheckAtElapsedMs)
        assertFalse(policy.evaluate(300L).state.shouldSuspend)
        assertEquals(2_800L, policy.light(1.99f, 300L, 300L).nextCheckAtElapsedMs)
        assertFalse(policy.evaluate(2_799L).state.shouldSuspend)
        assertTrue(policy.evaluate(2_800L).state.shouldSuspend)
        assertNull(policy.light(2f, 2_900L, 2_900L).nextCheckAtElapsedMs)
        assertNull(policy.light(4f, 3_000L, 3_000L).nextCheckAtElapsedMs)
        assertTrue(policy.evaluate(3_000L).state.shouldSuspend)
        assertEquals(4_100L, policy.light(4.01f, 3_100L, 3_100L).nextCheckAtElapsedMs)
        assertTrue(policy.evaluate(4_099L).state.shouldSuspend)
        assertFalse(policy.evaluate(4_100L).state.shouldSuspend)
        assertNull(policy.light(3.5f, 4_200L, 4_200L).nextCheckAtElapsedMs)
    }

    @Test fun middleBandCancelsPendingEntryAndTheNextAttemptNeedsItsFullDelay() {
        for (middleLux in listOf(2f, 2.99f, 3f, 3.5f, 4f)) {
            val policy = started()
            policy.proximity(0f, 5f, 100L, 100L)
            assertEquals(2_600L, policy.light(1.9f, 100L, 100L).nextCheckAtElapsedMs)
            assertNull(policy.light(middleLux, 2_000L, 2_000L).nextCheckAtElapsedMs)
            assertFalse(policy.evaluate(10_000L).state.shouldSuspend)
            assertEquals(12_501L, policy.light(1.9f, 10_001L, 10_001L).nextCheckAtElapsedMs)
            assertFalse(policy.evaluate(12_500L).state.shouldSuspend)
            assertTrue(policy.evaluate(12_501L).state.shouldSuspend)
        }
    }

    @Test fun middleBandCancelsPendingExitAndTheNextAttemptNeedsItsFullDelay() {
        for (middleLux in listOf(2f, 2.99f, 3f, 3.5f, 4f)) {
            val policy = pocketed()
            assertEquals(4_000L, policy.light(4.1f, 3_000L, 3_000L).nextCheckAtElapsedMs)
            assertNull(policy.light(middleLux, 3_500L, 3_500L).nextCheckAtElapsedMs)
            assertTrue(policy.evaluate(10_000L).state.shouldSuspend)
            assertEquals(11_001L, policy.light(4.1f, 10_001L, 10_001L).nextCheckAtElapsedMs)
            assertTrue(policy.evaluate(11_000L).state.shouldSuspend)
            assertFalse(policy.evaluate(11_001L).state.shouldSuspend)
        }
    }

    @Test fun farOrScreenOnStillClearsTheEstimateWhenLightIsInTheMiddleBand() {
        val far = pocketed()
        far.light(3.5f, 3_000L, 3_000L)
        assertEquals(4_001L, far.proximity(5f, 5f, 3_001L, 3_001L).nextCheckAtElapsedMs)
        assertFalse(far.evaluate(4_001L).state.shouldSuspend)

        val screenOn = pocketed()
        screenOn.light(3.5f, 3_000L, 3_000L)
        assertEquals(4_001L, screenOn.screenChanged(true, 3_001L).nextCheckAtElapsedMs)
        assertFalse(screenOn.evaluate(4_001L).state.shouldSuspend)
    }

    @Test fun nearSensorInALitPhoneBoxDoesNotStartPocketDetection() {
        for (lux in listOf(4.01f, 5f, 6f, 14.9f, 100f)) {
            val policy = started()
            policy.proximity(0f, 5f, 100L, 100L)
            assertNull(policy.light(lux, 100L, 100L).nextCheckAtElapsedMs)
            assertFalse(policy.evaluate(10_000L).state.shouldSuspend)
        }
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

    @Test fun neitherSensorAloneCanEstablishPocketCoverage() {
        val proximityOnly = started()
        proximityOnly.proximity(0f, 5f, 100L, 100L)
        assertEquals(HandsFreePocketStatus.WAITING, proximityOnly.evaluate(10_000L).state.status)
        assertFalse(proximityOnly.evaluate(10_000L).state.shouldSuspend)
        assertNull(proximityOnly.evaluate(10_000L).nextCheckAtElapsedMs)

        val lightOnly = started()
        lightOnly.light(0f, 100L, 100L)
        assertEquals(HandsFreePocketStatus.WAITING, lightOnly.evaluate(10_000L).state.status)
        assertFalse(lightOnly.evaluate(10_000L).state.shouldSuspend)
        assertNull(lightOnly.evaluate(10_000L).nextCheckAtElapsedMs)
    }

    @Test fun invalidLightBreaksPendingCoverageAndNeedsFreshValidEvidence() {
        for (invalidLux in listOf(-1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val policy = started()
            policy.proximity(0f, 5f, 100L, 100L)
            policy.light(0f, 100L, 100L)
            val invalid = policy.light(invalidLux, 2_000L, 2_000L)
            assertEquals(HandsFreePocketStatus.WAITING, invalid.state.status)
            assertNull(invalid.nextCheckAtElapsedMs)
            assertFalse(policy.evaluate(2_600L).state.shouldSuspend)
            assertEquals(5_500L, policy.light(0f, 3_000L, 3_000L).nextCheckAtElapsedMs)
            assertFalse(policy.evaluate(5_499L).state.shouldSuspend)
            assertTrue(policy.evaluate(5_500L).state.shouldSuspend)
        }
    }

    @Test fun invalidLightThenMiddleBandCannotEraseConfirmedPocketState() {
        val policy = pocketed()
        val invalid = policy.light(Float.NaN, 3_000L, 3_000L)
        assertEquals(HandsFreePocketStatus.WAITING, invalid.state.status)
        assertNull(invalid.nextCheckAtElapsedMs)
        val middle = policy.light(3.5f, 4_000L, 4_000L)
        assertTrue(middle.state.shouldSuspend)
        assertNull(middle.nextCheckAtElapsedMs)
        assertTrue(policy.evaluate(10_000L).state.shouldSuspend)
        assertEquals(11_001L, policy.light(4.1f, 10_001L, 10_001L).nextCheckAtElapsedMs)
        assertTrue(policy.evaluate(11_000L).state.shouldSuspend)
        assertFalse(policy.evaluate(11_001L).state.shouldSuspend)
    }

    @Test fun invalidEvidenceCancelsAnExitTimerWithoutErasingConfirmedPocketState() {
        val policy = pocketed()
        assertEquals(4_000L, policy.light(4.1f, 3_000L, 3_000L).nextCheckAtElapsedMs)
        assertNull(policy.light(Float.NaN, 3_500L, 3_500L).nextCheckAtElapsedMs)
        assertEquals(5_001L, policy.light(4.1f, 4_001L, 4_001L).nextCheckAtElapsedMs)
        assertTrue(policy.evaluate(5_000L).state.shouldSuspend)
        assertFalse(policy.evaluate(5_001L).state.shouldSuspend)
    }

    @Test fun explicitClearEvidenceCanExitWhenTheOtherSensorIsUnknown() {
        val far = pocketed()
        far.light(Float.NaN, 3_000L, 3_000L)
        assertEquals(4_001L, far.proximity(5f, 5f, 3_001L, 3_001L).nextCheckAtElapsedMs)
        assertTrue(far.evaluate(4_000L).state.shouldSuspend)
        assertFalse(far.evaluate(4_001L).state.shouldSuspend)

        val bright = pocketed()
        bright.proximity(Float.NaN, 5f, 3_000L, 3_000L)
        assertEquals(4_001L, bright.light(4.1f, 3_001L, 3_001L).nextCheckAtElapsedMs)
        assertTrue(bright.evaluate(4_000L).state.shouldSuspend)
        assertFalse(bright.evaluate(4_001L).state.shouldSuspend)

        val screenOn = pocketed()
        screenOn.light(Float.NaN, 3_000L, 3_000L)
        screenOn.proximity(Float.NaN, 5f, 3_000L, 3_000L)
        assertEquals(4_001L, screenOn.screenChanged(true, 3_001L).nextCheckAtElapsedMs)
        assertTrue(screenOn.evaluate(4_000L).state.shouldSuspend)
        assertFalse(screenOn.evaluate(4_001L).state.shouldSuspend)
    }

    @Test fun invalidProximityCannotUseDarknessAloneToEstablishCoverage() {
        for (invalidProximity in listOf(-1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val policy = started()
            policy.light(0f, 100L, 100L)
            policy.proximity(invalidProximity, 5f, 100L, 100L)
            assertEquals(HandsFreePocketStatus.WAITING, policy.evaluate(10_000L).state.status)
            assertFalse(policy.evaluate(10_000L).state.shouldSuspend)
            assertNull(policy.evaluate(10_000L).nextCheckAtElapsedMs)
        }
    }

    @Test fun diagnosticsReportSensorValuesWithoutClaimingACalibratedDistance() {
        val policy = started()
        policy.proximity(0f, 5f, 100L, 100L)
        val detail = policy.light(2.75f, 100L, 100L).state.diagnostic
        assertTrue(detail.contains("Proximity: NEAR (reported value 0.0; sensor maximum 5.0)"))
        assertTrue(detail.contains("Light: 2.75 lux"))
        assertTrue(detail.contains("Screen: off"))
        assertFalse(detail.contains("cm"))

        val invalid = policy.light(Float.NaN, 200L, 200L).state.diagnostic
        assertTrue(invalid.contains("Light: unavailable"))
        assertFalse(invalid.contains("2.75 lux"))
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
