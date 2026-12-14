package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreePocketListeningPolicyTest {
    private val policy = HandsFreePocketListeningPolicy()

    @Test fun pocketBluetoothRequiresStrictlyMoreThanThreeSecondsOfConfirmedQuiet() {
        for (elapsed in listOf(0L, 2_999L, 3_000L)) {
            val fresh = HandsFreePocketListeningPolicy()
            assertEquals(HandsFreePocketListeningPolicy.ExitReason.MEDIA_NOT_QUIET,
                observe(fresh, now = 10_000L + elapsed, quietSince = 10_000L).exitReason)
        }
        val eligible = observe(now = 13_001L, quietSince = 10_000L)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, eligible.wakeMode)
        assertFalse(eligible.shouldEnd)
    }

    @Test fun boundedStartupGraceWaitsForSourcesAndEnoughInitialQuietHistory() {
        assertFalse(observe(pocket = null, bluetooth = null, mediaActive = null,
            quietSince = null, now = 100L, ready = false).shouldEnd)
        // The 2.5 s sensor debounce must not beat the service's initial 3.1 s grace.
        val waiting = observe(now = 2_500L, ready = false)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.PHONE, waiting.wakeMode)
        assertFalse(waiting.shouldEnd)
        val ready = observe(now = 3_101L)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, ready.wakeMode)
        assertFalse(ready.shouldEnd)
    }

    @Test fun aReadyBusySnapshotEndsPocketListeningEvenDuringTheInitialTimeWindow() {
        observe(pocket = null, bluetooth = null, mediaActive = null,
            quietSince = null, now = 100L, ready = false)
        val busy = observe(mediaActive = true, quietSince = null, now = 2_500L)
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.MEDIA_NOT_QUIET, busy.exitReason)
        assertTrue(observe(pocket = false, now = 10_000L).shouldEnd)
    }

    @Test fun unknownSensorStateCannotStartBluetoothOrAnExitBeforePocketConfirmation() {
        val waiting = observe(pocket = null, bluetooth = null, mediaActive = null, quietSince = null)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.PHONE, waiting.wakeMode)
        assertFalse(waiting.shouldEnd)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, observe(now = 5_000L).wakeMode)
    }

    @Test fun unavailableOrUnknownBluetoothCannotAuthorizePocketListening() {
        for (bluetooth in listOf<Boolean?>(false, null)) {
            val fresh = HandsFreePocketListeningPolicy()
            val ended = observe(fresh, bluetooth = bluetooth)
            assertEquals(HandsFreePocketListeningPolicy.ExitReason.BLUETOOTH_UNAVAILABLE, ended.exitReason)
            assertEquals(ended, observe(fresh, pocket = false, now = 20_000L))
        }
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
            assertEquals(HandsFreePocketListeningPolicy.ExitReason.MEDIA_NOT_QUIET,
                observe(fresh, mediaActive = active, quietSince = since).exitReason)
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
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.MEDIA_NOT_QUIET, ended.exitReason)
        assertEquals(ended, observe(pocket = false, quietSince = 6_000L, now = 20_000L))
    }

    @Test fun unknownMediaOrBluetoothLossDuringBluetoothModeEndsListening() {
        for (bluetooth in listOf<Boolean?>(false, null)) {
            val fresh = HandsFreePocketListeningPolicy()
            observe(fresh)
            assertEquals(HandsFreePocketListeningPolicy.ExitReason.BLUETOOTH_UNAVAILABLE,
                observe(fresh, pocket = false, bluetooth = bluetooth, now = 5_000L).exitReason)
        }
        val fresh = HandsFreePocketListeningPolicy()
        observe(fresh)
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.MEDIA_NOT_QUIET,
            observe(fresh, mediaActive = null, quietSince = null, now = 5_000L).exitReason)
    }

    @Test fun anInterveningMediaIntervalCannotBeHiddenByALaterQuietSnapshot() {
        observe()
        // Playback was seen by the monitor and stopped again before this observation.
        val quietAgain = observe(quietSince = 6_000L, now = 12_000L)
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.MEDIA_NOT_QUIET, quietAgain.exitReason)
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

    @Test fun sourceLossCannotRestartTheInitialGraceWhileAlreadyUsingBluetooth() {
        observe()
        val lost = observe(bluetooth = null, mediaActive = null, quietSince = null,
            now = 5_000L, ready = false)
        assertTrue(lost.shouldEnd)
        assertEquals(lost, observe(now = 10_000L))
    }

    @Test fun disabledPocketRoutingStaysOnThePhoneButCannotUndoACommittedExit() {
        val disabled = observe(enabled = false, bluetooth = null, mediaActive = true, quietSince = null)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.PHONE, disabled.wakeMode)
        assertFalse(disabled.shouldEnd)
        val ended = observe(mediaActive = true, quietSince = null, now = 5_000L)
        assertEquals(ended, observe(enabled = false, pocket = false, now = 10_000L))
    }

    @Test fun everyCallEndsListeningRegardlessOfPocketSettingModeOrStartupReadiness() {
        for (enabled in listOf(false, true)) {
            for (pocket in listOf<Boolean?>(null, false, true)) {
                val fresh = HandsFreePocketListeningPolicy()
                val call = observe(fresh, enabled = enabled, pocket = pocket,
                    bluetooth = null, mediaActive = null, quietSince = null, call = true,
                    now = 100L, ready = false)
                assertEquals(HandsFreePocketListeningPolicy.ExitReason.CALL, call.exitReason)
                assertEquals(call, observe(fresh, pocket = false, now = 10_000L))
            }
        }
        observe()
        assertEquals(HandsFreePocketListeningPolicy.ExitReason.CALL,
            observe(call = true, now = 5_000L).exitReason)
    }

    @Test fun aCallSupersedesAnOrdinaryPendingExitAndCannotBeReplacedByPlay() {
        observe(mediaActive = true, quietSince = null)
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
            quietSince = null, now = 100L, ready = false).shouldEnd)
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
        now: Long = 4_000L,
        ready: Boolean = true
    ) = subject.observe(
        enabled = enabled,
        pocket = pocket,
        bluetoothAvailable = bluetooth,
        mediaQuietSinceMs = quietSince,
        mediaActive = mediaActive,
        callActive = call,
        nowMs = now,
        sourcesReady = ready
    )
}
