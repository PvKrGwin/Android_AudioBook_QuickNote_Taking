package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure service admission/state contracts; native microphone and TTS need device coverage. */
class HandsFreeAvailabilityLifecycleTest {
    private val signal = HandsFreeSignalGuardPolicy()

    private fun weakSample(time: Long, classic: Boolean = true) = signal.observe(
        enabled = true, routeKnown = true, bluetooth = true, address = "12:34:56:78:9A:BC",
        controllerReading = classic, rssiDbm = if (classic) null else -90,
        rawControllerRssi = if (classic) -30 else null, measuredAt = time, nowMs = time
    )

    @Test fun coveredPhoneStopsWeakGuardBeforeEntryButWaitsForFullQuietAfterAnnouncement() {
        val pocket = HandsFreePocketPolicy()
        val listening = HandsFreePocketListeningPolicy()
        val quiet = HandsFreeMediaQuietPeriod()
        pocket.start(true, true, false, 0L)
        for (ms in 0L..7_000L step 1_000L) weakSample(ms)
        assertTrue(signal.state.suspended)
        pocket.proximity(0f, 5f, 7_100L, 7_100L)
        val pending = pocket.light(0.3f, 7_150L, 7_150L).state
        assertTrue(pending.entryPending)
        assertTrue(signal.pocketChanged(pending.suppressSignal))
        assertFalse(weakSample(8_000L).suspended)
        assertFalse(pending.shouldSuspend)
        val confirmed = pocket.evaluate(9_650L).state
        assertTrue(confirmed.shouldSuspend)
        assertFalse(signal.pocketChanged(confirmed.suppressSignal))
        assertTrue(listening.observe(true, true, true, null, true, false, 9_650L).waiting)
        assertTrue(listening.takePlaybackNotice(true))
        for (ms in 10_000L..14_000L step 1_000L) {
            val since = quiet.observe(false, ms, playingPocketNotice = true)
            assertNull(since)
            assertTrue(listening.observe(true, true, true, since, false, false, ms).waiting)
            assertFalse(weakSample(ms).suspended)
        }
        for (ms in 14_100L..17_100L step 1_000L) {
            assertTrue(listening.observe(true, true, true, quiet.observe(false, ms), false, false, ms).waiting)
        }
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH,
            listening.observe(true, true, true, quiet.observe(false, 17_101L), false, false, 17_101L).wakeMode)
        assertFalse(weakSample(17_101L).suspended)
    }

    @Test fun confirmedPocketClearsAwayWarningAndAdmitsHeadsetEvenWithoutSignalRecovery() {
        val listening = HandsFreePocketListeningPolicy()
        for (ms in 0L..7_000L step 1_000L) weakSample(ms)
        assertTrue(signal.state.suspended)
        assertTrue(signal.pocketChanged(true))
        assertEquals(HandsFreeSignalGuardPolicy.State(), signal.state)
        val waiting = listening.observe(true, true, true, null, true, false, 8_000L)
        assertTrue(waiting.waiting)
        assertTrue(handsFreeSuspensionReasons(signal.state.suspended, waiting.shouldEnd).isEmpty())
        assertTrue(listening.takePlaybackNotice(true))
        // Even a full run of late weak readings cannot block a quiet headset.
        for (ms in 8_000L..16_000L step 1_000L) assertFalse(weakSample(ms).suspended)
        val ready = listening.observe(true, true, true, 13_000L, false, false, 16_001L)
        assertEquals(HandsFreePocketListeningPolicy.WakeMode.BLUETOOTH, ready.wakeMode)
        assertTrue(handsFreeSuspensionReasons(signal.state.suspended, ready.shouldEnd).isEmpty())
        assertFalse(weakSample(17_000L).suspended)
        assertTrue(signal.pocketChanged(false))
        assertFalse(weakSample(18_000L).suspended)
        for (ms in 19_000L..25_000L step 1_000L) weakSample(ms)
        assertTrue(signal.state.suspended)
    }

    @Test fun unknownSensorOrReaderShutdownCannotRestartOrRelatchSignalChecks() {
        assertFalse(signal.pocketChanged(null))
        assertFalse(weakSample(100L, classic = false).suspended)
        assertTrue(weakSample(200L, classic = false).suspended)
        assertTrue(signal.pocketChanged(true))
        assertFalse(signal.pocketChanged(null))
        assertFalse(signal.pocketChanged(true))
        // stop() publishes one final unknown-route observation synchronously.
        val stopped = signal.observe(true, false, false, null, false, null, null, null, 300L)
        assertEquals(HandsFreeSignalGuardPolicy.State(), stopped)
        assertTrue(signal.inPocket)
        assertFalse(weakSample(400L, classic = false).suspended)
        assertTrue(signal.pocketChanged(false))
        assertFalse(signal.inPocket)
        assertFalse(weakSample(500L, classic = false).suspended)
        assertTrue(weakSample(600L, classic = false).suspended)
    }

    @Test fun pocketEntryDiscardsPartialSignalHistoryAndSessionResetForgetsThePocket() {
        assertFalse(weakSample(100L, classic = false).suspended)
        signal.pocketChanged(true)
        signal.pocketChanged(false)
        assertFalse(weakSample(200L, classic = false).suspended)
        signal.pocketChanged(true)
        signal.reset()
        assertFalse(signal.inPocket)
        assertFalse(weakSample(300L, classic = false).suspended)
        assertTrue(weakSample(400L, classic = false).suspended)
    }

    @Test fun weakSignalRecoveryStillWaitsForTheOwnerAndPhysicalMicrophoneClosure() {
        val control = ControlStateMachine()
        val recording = checkNotNull(control.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.RECORDING))
        control.markPreparing(recording)
        control.markActive(recording)

        assertFalse(shouldResumeHandsFreeListening(true, control.snapshot.lease, true, false, true))
        // Bluetooth recovery cannot take control from the recorder.
        assertFalse(shouldResumeHandsFreeListening(true, control.snapshot.lease, true, false, false))
        assertTrue(control.isCurrent(recording))
        assertEquals(ControlPhase.ACTIVE, control.snapshot.phase)

        control.markFinishing(recording)
        control.release(recording)
        assertFalse(shouldResumeHandsFreeListening(true, null, true, false, false))
        assertFalse(shouldResumeHandsFreeListening(true, null, false, true, false))
        assertTrue(shouldResumeHandsFreeListening(true, null, false, false, false))
    }

    @Test fun aResumeAnnouncementKeepsInputClosedUntilBothItsLeaseAndSuspensionClear() {
        val control = ControlStateMachine()
        val speech = checkNotNull(control.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        assertFalse(shouldResumeHandsFreeListening(true, speech, false, false, true))
        assertFalse(shouldResumeHandsFreeListening(true, speech, false, false, false))
        control.release(speech)
        assertFalse(shouldResumeHandsFreeListening(true, null, false, false, true))
        assertTrue(shouldResumeHandsFreeListening(true, null, false, false, false))
    }

    @Test fun temporaryWeakSignalSuspensionAndRecoveryPreserveTheOriginalReminderAndExpiry() {
        val active = HandsFreeSession.State(startedAtElapsedMs = 42_000L)
        val suspended = active.copy(
            suspendedForEnvironment = true,
            suspensionReasons = handsFreeSuspensionReasons(weakBluetooth = true, pocket = false),
            availabilityDetails = "Weak Bluetooth signal"
        )
        val pendingResumeSpeech = suspended.copy(suspensionReasons = emptySet())
        assertFalse(shouldResumeHandsFreeListening(
            pendingResumeSpeech.isActive, null, false, false, pendingResumeSpeech.suspendedForEnvironment
        ))
        val recovered = pendingResumeSpeech.copy(
            suspendedForEnvironment = false,
            suspensionReasons = emptySet(),
            availabilityDetails = "Conditions cleared"
        )
        for (state in listOf(suspended, pendingResumeSpeech, recovered)) {
            assertEquals(active.startedAtElapsedMs, state.startedAtElapsedMs)
            assertEquals(active.reminderAtElapsedMs, state.reminderAtElapsedMs)
            assertEquals(active.expiresAtElapsedMs, state.expiresAtElapsedMs)
        }
        assertTrue(HandsFreeSessionLifetime.canListen(
            active.startedAtElapsedMs, recovered.startedAtElapsedMs, active.expiresAtElapsedMs - 1L
        ))
        assertFalse(HandsFreeSessionLifetime.canListen(
            active.startedAtElapsedMs, recovered.startedAtElapsedMs, active.expiresAtElapsedMs
        ))
        assertFalse(HandsFreeSessionLifetime.canListen(
            active.startedAtElapsedMs, active.startedAtElapsedMs + 1_000L, active.expiresAtElapsedMs - 1L
        ))
    }

    @Test fun endingClearsAvailabilityWithoutDiscardingTheLastDiagnostics() {
        val suspended = HandsFreeSession.State(
            startedAtElapsedMs = 42_000L,
            diagnostics = "Phone microphone ready",
            lastCommand = "back twenty",
            controlOwner = ControlOwner.HANDS_FREE,
            controlPhase = ControlPhase.ACCEPTED,
            suspendedForEnvironment = true,
            suspensionReasons = handsFreeSuspensionReasons(true, true),
            availabilityDetails = "Waiting for a recovery reading"
        )
        val ended = suspended.ended(HandsFreeEndReason.TIMEOUT.message)
        assertFalse(ended.isActive)
        assertFalse(ended.suspendedForEnvironment)
        assertTrue(ended.suspensionReasons.isEmpty())
        assertNull(ended.availabilityDetails)
        assertNull(ended.controlOwner)
        assertEquals(suspended.diagnostics, ended.diagnostics)
        assertEquals(suspended.lastCommand, ended.lastCommand)
        assertFalse(shouldResumeHandsFreeListening(ended.isActive, null, false, false, false))
    }
}
