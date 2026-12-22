package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeCommandRetryTest {
    private fun canRetry(machine: ControlStateMachine, lease: ControlLease,
        paused: Boolean = true, closed: Boolean = false, windowActive: Boolean = false
    ) = canRetryHandsFreeCommand(machine.snapshot, lease, paused, closed, windowActive)

    @Test fun rewindQuestionReturnsToTheSameReservedInputWithoutExposingAnIdleGap() {
        val machine = ControlStateMachine()
        val lease = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        assertTrue(canRetry(machine, lease))
        assertTrue(machine.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.INPUT) == null)
        assertTrue(canRetry(machine, lease))
    }

    @Test fun aLateCueCannotReopenInputForANewerWakeOrAnotherOwner() {
        for (nextOwner in ControlOwner.entries) {
            val machine = ControlStateMachine()
            val old = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
            machine.release(old)
            assertFalse(canRetry(machine, old))
            val current = checkNotNull(machine.tryAcquire(nextOwner, ControlOperation.INPUT))
            assertFalse(canRetry(machine, old))
            assertTrue(machine.isCurrent(current))
            if (nextOwner != ControlOwner.HANDS_FREE) assertFalse(canRetry(machine, current))
        }
    }

    @Test fun commandPromotionAndCleanupPreventReopeningFromTheSameCue() {
        for (operation in listOf(ControlOperation.PLAYBACK, ControlOperation.RECORDING)) {
            val machine = ControlStateMachine()
            val lease = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
            assertTrue(machine.promote(lease, operation))
            assertFalse(canRetry(machine, lease))
        }
        val machine = ControlStateMachine()
        val lease = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        machine.markFinishing(lease)
        assertFalse(canRetry(machine, lease))
    }

    @Test fun cancellationOrAnAlreadyReopenedWindowRejectsDuplicateCompletion() {
        val machine = ControlStateMachine()
        val lease = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        assertFalse(canRetry(machine, lease, closed = true))
        assertFalse(canRetry(machine, lease, paused = false))
        assertFalse(canRetry(machine, lease, windowActive = true))
    }
}
