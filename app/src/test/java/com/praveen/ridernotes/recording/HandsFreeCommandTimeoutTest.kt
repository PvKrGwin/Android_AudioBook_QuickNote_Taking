package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class HandsFreeCommandTimeoutTest {
    private fun allowed(
        machine: ControlStateMachine,
        lease: ControlLease,
        expected: Long = 7L,
        current: Long = 7L,
        deadline: Long = 4_000L,
        now: Long = 4_000L,
        paused: Boolean = false,
        closed: Boolean = false,
        commandWindowOpen: Boolean = true
    ) = canAnnounceHandsFreeTimeout(
        machine.snapshot, lease, expected, current, deadline, now,
        paused, closed, commandWindowOpen
    )

    @Test fun timeoutUsesTheExistingDescendingAlert() {
        assertEquals(com.praveen.ridernotes.R.raw.cue_hands_free_retry_alert,
            com.praveen.ridernotes.voice.VoiceCommandFeedback.Cue.WAKE_SUSPENDED.resourceId)
    }

    @Test fun onlyElapsedCommandWindowMayRetainItsOriginalInputForTone() {
        val machine = ControlStateMachine()
        val lease = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        assertFalse(allowed(machine, lease, now = 3_999L))
        assertTrue(allowed(machine, lease))
        assertTrue(machine.isCurrent(lease))
        assertNull(machine.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.INPUT))
        assertFalse(allowed(machine, lease, deadline = 0L))
        assertFalse(allowed(machine, lease, commandWindowOpen = false))
    }

    @Test fun acceptedCommandCancellationAndStaleTimersStaySilent() {
        val machine = ControlStateMachine()
        val lease = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        assertFalse(allowed(machine, lease, paused = true))
        assertFalse(allowed(machine, lease, closed = true))
        assertFalse(allowed(machine, lease, expected = 6L))
        for (operation in listOf(ControlOperation.RECORDING, ControlOperation.PLAYBACK)) {
            val separate = ControlStateMachine()
            val promoted = checkNotNull(separate.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
            assertTrue(separate.promote(promoted, operation))
            assertFalse(allowed(separate, promoted))
        }
        machine.markFinishing(lease)
        assertFalse(allowed(machine, lease))
    }

    @Test fun aReleasedOrReplacedOwnerCannotPlayAToneFromAnOldDeadline() {
        for (owner in ControlOwner.entries) {
            val machine = ControlStateMachine()
            val old = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
            machine.release(old)
            assertFalse(allowed(machine, old))
            val next = checkNotNull(machine.tryAcquire(owner, ControlOperation.INPUT))
            assertFalse(allowed(machine, old))
            if (owner != ControlOwner.HANDS_FREE) assertFalse(allowed(machine, next))
        }
    }

    @Test fun totalTurnDeadlineStillExpiresWhileACueHasNoOpenCaptureWindow() {
        val machine = ControlStateMachine()
        val lease = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        val turns = HandsFreeCommandTurn()
        val turn = checkNotNull(turns.begin(lease, 1_000L))
        checkNotNull(turns.prepareRewindDuration(lease, 4_000L))
        assertFalse(allowed(machine, lease, now = turn.deadlineMs,
            paused = true, commandWindowOpen = false))
        assertFalse(canExpireHandsFreeTurn(machine.snapshot, turn, turns.current(), turn.deadlineMs - 1L, false))
        assertTrue(canExpireHandsFreeTurn(machine.snapshot, turn, turns.current(), turn.deadlineMs, false))
        assertFalse(canExpireHandsFreeTurn(machine.snapshot, turn, turns.current(), turn.deadlineMs, true))
        assertFalse(canExpireHandsFreeTurn(machine.snapshot, turn.copy(), turns.current(), turn.deadlineMs, false))
        assertTrue(turns.suspend(lease))
        assertFalse(canExpireHandsFreeTurn(machine.snapshot, turn, turns.current(), turn.deadlineMs, false))
    }

    @Test fun totalTurnTimerCannotInterruptAPromotedOrReplacedOwner() {
        for (operation in listOf(ControlOperation.RECORDING, ControlOperation.PLAYBACK)) {
            val machine = ControlStateMachine()
            val lease = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
            val turns = HandsFreeCommandTurn()
            val turn = checkNotNull(turns.begin(lease, 1_000L))
            assertTrue(machine.promote(lease, operation))
            assertFalse(canExpireHandsFreeTurn(machine.snapshot, turn, turn, turn.deadlineMs, false))
        }
        val machine = ControlStateMachine()
        val lease = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        val turns = HandsFreeCommandTurn()
        val turn = checkNotNull(turns.begin(lease, 1_000L))
        machine.markFinishing(lease)
        assertFalse(canExpireHandsFreeTurn(machine.snapshot, turn, turn, turn.deadlineMs, false))
        machine.release(lease)
        val replacement = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        assertFalse(canExpireHandsFreeTurn(machine.snapshot, turn, turn, turn.deadlineMs, false))
        turns.cancel(lease)
        val replacementTurn = checkNotNull(turns.begin(replacement, turn.deadlineMs))
        assertFalse(canExpireHandsFreeTurn(machine.snapshot, turn, replacementTurn, turn.deadlineMs, false))
    }
}
