package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class HandsFreeCommandTimeoutTest {
    private fun allowed(
        machine: ControlStateMachine,
        lease: ControlLease,
        expected: Long = 7L,
        current: Long = 7L,
        deadline: Long = 15_000L,
        now: Long = 15_000L,
        paused: Boolean = false,
        closed: Boolean = false,
        commandWindowOpen: Boolean = true
    ) = canAnnounceHandsFreeTimeout(
        machine.snapshot, lease, expected, current, deadline, now,
        paused, closed, commandWindowOpen
    )

    @Test fun onlyElapsedCommandWindowMayRetainItsOriginalInputForAnnouncement() {
        val machine = ControlStateMachine()
        val lease = checkNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        assertFalse(allowed(machine, lease, now = 14_999L))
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

    @Test fun aReleasedOrReplacedOwnerCannotSpeakFromAnOldDeadline() {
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
}
