package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure service admission/state contracts; native microphone and TTS need device coverage. */
class HandsFreeAvailabilityLifecycleTest {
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
