package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure service admission/state contracts; native microphone and TTS need device coverage. */
class HandsFreeAvailabilityLifecycleTest {
    @Test fun clearingTheEnvironmentStillWaitsForTheOwnerAndPhysicalMicrophoneClosure() {
        val control = ControlStateMachine()
        val recording = checkNotNull(control.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.RECORDING))
        control.markPreparing(recording)
        control.markActive(recording)

        assertFalse(shouldResumeHandsFreeListening(true, control.snapshot.lease, true, false, true))
        // Clearing the pocket/signal condition cannot take control from the recorder.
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

    @Test fun temporarySuspensionAndRecoveryPreserveTheOriginalReminderAndExpiry() {
        val active = HandsFreeSession.State(startedAtElapsedMs = 42_000L)
        val suspended = active.copy(
            suspendedForEnvironment = true,
            suspensionReasons = handsFreeSuspensionReasons(weakBluetooth = true, pocket = true),
            availabilityDetails = "Weak Bluetooth signal and covered phone"
        )
        val partlyRecovered = suspended.copy(suspensionReasons = handsFreeSuspensionReasons(false, true))
        assertTrue(partlyRecovered.suspensionReasons.isNotEmpty())
        assertFalse(shouldResumeHandsFreeListening(
            partlyRecovered.isActive, null, false, false, partlyRecovered.suspendedForEnvironment
        ))
        val recovered = partlyRecovered.copy(
            suspendedForEnvironment = false,
            suspensionReasons = emptySet(),
            availabilityDetails = "Conditions cleared"
        )
        for (state in listOf(suspended, partlyRecovered, recovered)) {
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

    @Test fun endingWhileSuspendedClearsAvailabilityWithoutDiscardingTheLastDiagnostics() {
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
