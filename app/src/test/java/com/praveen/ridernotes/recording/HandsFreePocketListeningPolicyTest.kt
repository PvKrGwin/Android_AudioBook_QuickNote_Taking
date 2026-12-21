package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreePocketListeningPolicyTest {
    private val policy = HandsFreePocketListeningPolicy()

    @Test fun onePlaybackNoticePerPocketVisitDoesNotEndListeningOrRepeatOnAudioCallbacks() {
        assertFalse(policy.takePlaybackNotice(true))
        assertTrue(observe(mediaActive = true, quietSince = null).waiting)
        assertTrue(policy.needsPlaybackNotice(true))
        assertTrue(policy.takePlaybackNotice(true))
        assertFalse(policy.state.shouldEnd)
        for (active in listOf(true, null, false, true)) {
            assertTrue(observe(pocket = null, mediaActive = active, quietSince = null).waiting)
            assertFalse(policy.takePlaybackNotice(active))
        }
        observe(pocket = false, mediaActive = true)
        assertFalse(policy.takePlaybackNotice(true))
        observe(mediaActive = true, quietSince = null)
        assertTrue(policy.takePlaybackNotice(true))
        policy.reset()
        observe(mediaActive = true, quietSince = null)
        assertTrue(policy.takePlaybackNotice(true))
    }

    @Test fun failedPocketSpeechGetsOnlyOneRetryPerVisitAndYieldsToRemovalOrPause() {
        observe(mediaActive = true, quietSince = null)
        assertTrue(policy.takePlaybackNotice(true))
        observe(mediaActive = false, quietSince = null)
        assertTrue(policy.retryPlaybackNotice())
        assertFalse(policy.takePlaybackNotice(false))
        assertFalse(policy.takePlaybackNotice(null))
        observe(mediaActive = true, quietSince = null)
        assertTrue(policy.takePlaybackNotice(true))
        assertFalse(policy.retryPlaybackNotice())
        assertFalse(policy.needsPlaybackNotice(true))
        observe(pocket = false, mediaActive = true)
        assertFalse(policy.retryPlaybackNotice())
        observe(mediaActive = true, quietSince = null)
        assertTrue(policy.takePlaybackNotice(true))
        assertTrue(policy.retryPlaybackNotice())
    }

    @Test fun recheckPlaybackAfterMicClosureAndSkipObsoleteNotices() {
        observe(mediaActive = true, quietSince = null)
        assertTrue(policy.needsPlaybackNotice(true))
        assertFalse(policy.takePlaybackNotice(null))
        assertFalse(policy.takePlaybackNotice(false))
        observe(mediaActive = false, quietSince = 4_000L, now = 7_001L)
        assertFalse(policy.takePlaybackNotice(true))
        assertTrue(observe(mediaActive = true, quietSince = null, now = 8_000L).shouldEnd)
        assertFalse(policy.takePlaybackNotice(true))
    }

    @Test fun pendingNoticeYieldsToRemovalCallOrConfirmedHeadsetLoss() {
        for (event in listOf("removal", "call", "loss")) {
            val fresh = HandsFreePocketListeningPolicy()
            observe(fresh, mediaActive = true, quietSince = null)
            assertTrue(fresh.needsPlaybackNotice(true))
            observe(fresh, pocket = event != "removal", call = event == "call",
                bluetooth = event != "loss", mediaActive = true, quietSince = null)
            assertFalse(fresh.takePlaybackNotice(true))
        }
    }

    @Test fun pocketBluetoothRequiresStrictlyMoreThanThreeSecondsOfConfirmedQuiet() {
        for (elapsed in listOf(0L, 2_999L, 3_000L)) {
            val fresh = HandsFreePocketListeningPolicy()
            assertTrue(observe(fresh, now = 10_000L + elapsed, quietSince = 10_000L).waiting)
        }
        val eligible = observe(now = 13_001L, quietSince = 10_000L)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, eligible.wakeMode)
        assertFalse(eligible.shouldEnd)
    }

    @Test fun firstQuietWindowStartsOnlyAfterPocketConfirmation() {
        assertFalse(observe(pocket = null, bluetooth = null, mediaActive = null,
            quietSince = null, now = 100L).shouldEnd)
        val waiting = observe(now = 2_500L, quietSince = 2_500L)
        assertTrue(waiting.waiting)
        assertFalse(waiting.shouldEnd)
        val ready = observe(now = 5_501L, quietSince = 2_500L)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, ready.wakeMode)
        assertFalse(ready.shouldEnd)
    }

    @Test fun enteringWithMediaPlayingWaitsUntilTheSameSessionIsQuiet() {
        assertTrue(observe(mediaActive = true, quietSince = null, now = 2_500L).waiting)
        assertTrue(observe(mediaActive = true, quietSince = null, now = 30_000L).waiting)
        assertTrue(observe(quietSince = 31_000L, now = 34_000L).waiting)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH,
            observe(quietSince = 31_000L, now = 34_001L).wakeMode)
        assertFalse(policy.state.shouldEnd)
    }

    @Test fun removingWhileWaitingImmediatelyRestoresPhoneAndCannotStartBluetooth() {
        assertTrue(observe(mediaActive = true, quietSince = null).waiting)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.PHONE,
            observe(pocket = false, mediaActive = true, now = 5_000L).wakeMode)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.PHONE, observe(pocket = false, now = 10_000L).wakeMode)
    }

    @Test fun aThirtySecondPauseBeforePocketingNeedsNoPrePocketPolling() {
        val history = HandsFreeMediaQuietPeriod()
        val sensors = HandsFreePocketPolicy()
        sensors.start(true, true, true, 0L)
        sensors.proximity(0f, 5f, 30_000L, 30_000L)
        sensors.light(1.99f, 30_000L, 30_000L)
        sensors.screenChanged(false, 30_000L)
        assertFalse(HandsFreeAudioSchedule.observePocket(true,
            sensors.evaluate(32_499L).state.shouldSuspend, false))
        assertTrue(HandsFreeAudioSchedule.observePocket(true,
            sensors.evaluate(32_500L).state.shouldSuspend, false))
        assertTrue(observe(quietSince = history.observe(false, 32_500L), now = 32_500L).waiting)
        for (ms in 33_500L..35_500L step 1_000L) history.observe(false, ms)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH,
            observe(quietSince = history.observe(false, 35_501L), now = 35_501L).wakeMode)
        assertFalse(policy.state.shouldEnd)
    }

    @Test fun aGapInThePocketResetsTheTimerButKeepsTheSession() {
        val history = HandsFreeMediaQuietPeriod()
        history.observe(false, 100L)
        val cue = HandsFreeAudioPlaybackPolicy.observe(true, listOf(HandsFreePlaybackKind.CUE),
            externalMediaSession = false, callModeOrNotification = false, internalCueCount = 1)
        assertEquals(100L, history.observe(cue.mediaActive, 500L))
        assertTrue(observe(quietSince = history.observe(false, 3_000L), now = 3_000L).waiting)
        for (ms in 4_000L..6_000L step 1_000L) history.observe(false, ms)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH,
            observe(quietSince = history.observe(false, 6_001L), now = 6_001L).wakeMode)
    }

    @Test fun unknownSensorStateCannotStartBluetoothOrAnExitBeforePocketConfirmation() {
        val waiting = observe(pocket = null, bluetooth = null, mediaActive = null, quietSince = null)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.PHONE, waiting.wakeMode)
        assertFalse(waiting.shouldEnd)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, observe(now = 5_000L).wakeMode)
    }

    @Test fun routeUncertaintyWaitsAndAConfirmedMissingHeadsetExits() {
        assertTrue(observe(bluetooth = null).waiting)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, observe(now = 5_000L).wakeMode)
        val fresh = HandsFreePocketListeningPolicy()
        val ended = observe(fresh, bluetooth = false)
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.BLUETOOTH_UNAVAILABLE, ended.exitReason)
        assertEquals(ended, observe(fresh, pocket = false, now = 20_000L))
    }

    @Test fun activeUnknownAndInvalidQuietEvidenceCannotAuthorizeBluetooth() {
        for ((active, since) in listOf(
            true to 0L,
            null to 0L,
            false to null,
            false to -1L,
            false to 4_001L
        )) {
            val fresh = HandsFreePocketListeningPolicy()
            assertTrue(observe(fresh, mediaActive = active, quietSince = since).waiting)
        }
    }

    @Test fun takingThePhoneOutAndPuttingItBackSwitchesModesWithinTheSamePolicy() {
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, observe().wakeMode)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.PHONE, observe(pocket = false, now = 5_000L).wakeMode)
        val repocketed = observe(now = 6_000L)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, repocketed.wakeMode)
        assertFalse(repocketed.shouldEnd)
    }

    @Test fun sensorUncertaintyDoesNotPretendThePhoneHasBeenTakenOut() {
        observe()
        val uncertain = observe(pocket = null, now = 5_000L)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, uncertain.wakeMode)
        assertFalse(uncertain.shouldEnd)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.PHONE, observe(pocket = false, now = 6_000L).wakeMode)
    }

    @Test fun mediaStartingDuringBluetoothModeCommitsAnExitEvenIfPocketClears() {
        observe()
        val ended = observe(pocket = false, mediaActive = true, quietSince = null, now = 5_000L)
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.MEDIA_STARTED, ended.exitReason)
        assertEquals(ended, observe(pocket = false, quietSince = 6_000L, now = 20_000L))
    }

    @Test fun confirmedHeadsetLossStillEndsBluetoothListening() {
        observe()
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.BLUETOOTH_UNAVAILABLE,
            observe(pocket = false, bluetooth = false, now = 5_000L).exitReason)
    }

    @Test fun unknownPlaybackReleasesTheMicAndRechecksQuiet() {
        observe()
        assertTrue(observe(mediaActive = null, quietSince = null, now = 5_000L).waiting)
        assertTrue(observe(quietSince = 5_500L, now = 5_500L).waiting)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH,
            observe(quietSince = 5_500L, now = 8_501L).wakeMode)
    }

    @Test fun pollGapWithoutPositivePlaybackIsNotAMediaRestart() {
        val active = observe()
        assertEquals(active, observe(quietSince = 12_000L, now = 12_000L))
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.MEDIA_STARTED,
            observe(mediaActive = true, quietSince = null, now = 12_001L).exitReason)
        assertTrue(observe(quietSince = 13_000L, now = 17_000L).shouldEnd)
    }

    @Test fun uninterruptedQuietDoesNotExpireOrRequirePeriodicModeReentry() {
        val initial = observe()
        assertEquals(initial, observe(now = 3_604_000L))
        assertFalse(policy.state.shouldEnd)
    }

    @Test fun ordinaryPhoneModeCanPlayMediaAndLaterEnterPocketBluetoothAfterQuiet() {
        observe()
        observe(pocket = false, now = 5_000L)
        assertFalse(observe(pocket = false, mediaActive = true, quietSince = null, now = 6_000L).shouldEnd)
        val repocketed = observe(quietSince = 7_000L, now = 10_001L)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, repocketed.wakeMode)
        assertFalse(repocketed.shouldEnd)
    }

    @Test fun routeLossDuringSetupWaitsWithoutUsingAnUnconfirmedPhoneMic() {
        observe()
        assertTrue(observe(bluetooth = null, mediaActive = null, quietSince = null,
            now = 5_000L).waiting)
        assertTrue(observe(pocket = null, now = 10_000L).waiting)
        assertTrue(observe(call = true, now = 10_001L).shouldEnd)
    }

    @Test fun playbackDuringHeadsetSetupWaitsUntilQuietWithoutEndingTheSession() {
        observe()
        assertTrue(policy.observe(true, true, true, null, true, false, 5_000L,
            bluetoothListening = false).waiting)
        assertFalse(policy.state.shouldEnd)
    }

    @Test fun disabledBluetoothOptionEndsPocketListeningEvenWhenQuiet() {
        val state = policy.observe(true, true, true, 0L, false, false, 4_000L, useBluetoothMic = false)
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.POCKET, state.exitReason)
    }

    @Test fun disabledPocketRoutingStaysOnThePhoneButCannotUndoACommittedExit() {
        val disabled = observe(enabled = false, bluetooth = null, mediaActive = true, quietSince = null)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.PHONE, disabled.wakeMode)
        assertFalse(disabled.shouldEnd)
        val ended = observe(bluetooth = false, now = 5_000L)
        assertEquals(ended, observe(enabled = false, pocket = false, now = 10_000L))
    }

    @Test fun everyCallEndsListeningRegardlessOfPocketSettingModeOrStartupReadiness() {
        for (enabled in listOf(false, true)) {
            for (pocket in listOf<Boolean?>(null, false, true)) {
                val fresh = HandsFreePocketListeningPolicy()
                val call = observe(fresh, enabled = enabled, pocket = pocket,
                    bluetooth = null, mediaActive = null, quietSince = null, call = true,
                    now = 100L)
                assertEquals(HandsFreePocketListeningPolicy.ExitReason.CALL, call.exitReason)
                assertEquals(call, observe(fresh, pocket = false, now = 10_000L))
            }
        }
        observe()
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.CALL,
            observe(call = true, now = 5_000L).exitReason)
    }

    @Test fun aCallSupersedesAnOrdinaryPendingExitAndCannotBeReplacedByPlay() {
        observe(bluetooth = false)
        val call = observe(call = true, now = 5_000L)
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.CALL, call.exitReason)
        assertEquals(call, policy.requestPlayExit(fromPocketBluetooth = true))
    }

    @Test fun successfulPlayUsesItsCapturedPocketOriginEvenAfterRemoval() {
        val fromPocketBluetooth = observe().wakeMode == HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH
        observe(pocket = false, now = 5_000L)
        val exit = policy.requestPlayExit(fromPocketBluetooth)
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.PLAY_FROM_POCKET, exit.exitReason)
        assertEquals(exit, observe(pocket = false, now = 6_000L))
    }

    @Test fun aPlayOriginatingInPhoneModeDoesNotCommitAPocketExit() {
        val phone = observe(pocket = false)
        assertEquals(phone, policy.requestPlayExit(fromPocketBluetooth = false))
        assertFalse(policy.state.shouldEnd)
        val bluetooth = observe(now = 5_000L)
        assertFalse(bluetooth.shouldEnd)
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.PLAY_FROM_POCKET,
            policy.requestPlayExit().exitReason)
    }

    @Test fun aNewManualSessionResetClearsExitAndRestartsObservationReadiness() {
        observe(call = true)
        policy.reset()
        assertEquals(HandsFreePocketListeningPolicy.State(), policy.state)
        assertFalse(observe(pocket = true, bluetooth = null, mediaActive = null,
            quietSince = null, now = 100L).shouldEnd)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH,
            observe(now = 3_101L).wakeMode)
    }

    private fun observe(
        subject: HandsFreePocketListeningPolicy = policy,
        enabled: Boolean = true,
        pocket: Boolean? = true,
        bluetooth: Boolean? = true,
        mediaActive: Boolean? = false,
        quietSince: Long? = 0L,
        call: Boolean = false,
        now: Long = 4_000L
    ) = subject.observe(
        enabled = enabled,
        pocket = pocket,
        bluetoothAvailable = bluetooth,
        mediaQuietSinceMs = quietSince,
        mediaActive = mediaActive,
        callActive = call,
        nowMs = now
    )
}
