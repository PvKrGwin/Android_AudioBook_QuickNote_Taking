package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeOwnershipLifecycleTest {
    @Test fun delayedWakeThenRecordOwnsInputThroughSilenceAndSaveOnBothCueTails() {
        for (tail in listOf(20L, 120L)) {
            val owner = ControlStateMachine()
            val turn = HandsFreeCommandTurn()
            val lease = checkNotNull(owner.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
            checkNotNull(turn.begin(lease, 0L))
            val ready = 13_600L + tail
            val deadline = turn.openAfterWake(lease, ready)
            assertEquals(ready + 4_000L, deadline)
            assertTrue(turn.canContinueAfterMiss(lease, deadline - 1))
            assertTrue(turn.cancel(lease))
            assertTrue(owner.promote(lease, ControlOperation.RECORDING))
            assertTrue(owner.markPreparing(lease))
            assertFalse(turn.suspend(lease))
            assertTrue(owner.markActive(lease))
            val silence = HandsFreeRecordingInactivity()
            val started = deadline + 2_000L
            silence.onMicrophoneStarted(lease, started)
            val quiet = RecordingSpeechActivity.NO_SPEECH
            assertFalse(silence.accept(lease, started + 4_999L, quiet, true))
            assertTrue(silence.accept(lease, started + 5_000L, quiet, true))
            assertFalse(silence.accept(lease, started + 5_001L, quiet, true))
            assertTrue(owner.markFinishing(lease))
            assertNull(owner.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.PLAYBACK))
            assertFalse(shouldResumeHandsFreeListening(true, owner.snapshot.lease, false, true))
            assertTrue(owner.release(lease))
            assertTrue(shouldResumeHandsFreeListening(true, owner.snapshot.lease, false, false))
        }
    }

    @Test fun inNoteWakeWinsRaceWithPendingSilenceStopAndGetsOneNewQuietInterval() {
        val lease = ControlLease("note", ControlOwner.HANDS_FREE)
        val silence = HandsFreeRecordingInactivity()
        val gate = RecordingStopCommandGate()
        val quiet = RecordingSpeechActivity.NO_SPEECH
        silence.onMicrophoneStarted(lease, 0L)
        assertTrue(silence.accept(lease, 5_000L, quiet, true))
        checkNotNull(gate.match(RecordingStopCommandGate.Keyword.WAKE, "Hey Notes", 5_000L))
        assertFalse(gate.claimInactivityStop(5_001L))
        assertTrue(silence.withdrawPendingStop(lease))
        val cue = gate.afterAudio(false, 8_000, 5_500L) as RecordingStopCommandGate.Event.CueRequested
        assertTrue(gate.finishCue(cue.generation, 7_000L, 120L))
        assertFalse(silence.accept(lease, 11_119L, quiet, false))
        assertNull(gate.expire(11_119L))
        val expired = gate.expire(11_120L) as RecordingStopCommandGate.Event.Expired
        assertTrue(expired.announceSuspended)
        assertTrue(gate.finishSuspensionCue(expired.generation, 11_720L, 80L))
        assertFalse(gate.claimInactivityStop(11_799L))
        assertFalse(silence.accept(lease, 11_800L, quiet, true))
        assertFalse(silence.accept(lease, 16_799L, quiet, true))
        assertTrue(silence.accept(lease, 16_800L, quiet, true))
        assertTrue(gate.claimInactivityStop(16_800L))
        assertFalse(gate.claimInactivityStop(16_801L))
    }

    @Test fun enabledListeningResumesOnlyAfterTheOwnerAndRecordingCleanupFinish() {
        for (owner in ControlOwner.entries) {
            val lease = ControlLease("operation", owner)
            assertFalse(shouldResumeHandsFreeListening(true, lease, false, false))
            assertFalse(shouldResumeHandsFreeListening(true, lease, true, false))
        }
        assertFalse(shouldResumeHandsFreeListening(true, null, true, false))
        assertFalse(shouldResumeHandsFreeListening(true, null, false, true))
        assertTrue(shouldResumeHandsFreeListening(true, null, false, false))
    }

    @Test fun endingListeningWhileSuspendedPreventsAutomaticRearm() {
        assertFalse(shouldResumeHandsFreeListening(false, ControlLease("button", ControlOwner.BLUETOOTH), false, false))
        assertFalse(shouldResumeHandsFreeListening(false, null, false, false))
    }
}
