package com.praveen.ridernotes.recording

import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlOwnershipTest {
    @Test
    fun firstAcceptedOwnerWinsWithoutMarkingRecorderPreparation() {
        val machine = ControlStateMachine()
        val lease = requireNotNull(machine.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.INPUT))
        val accepted = machine.snapshot
        assertEquals(lease, accepted.lease)
        assertEquals(ControlOperation.INPUT, accepted.operation)
        assertEquals(ControlPhase.ACCEPTED, accepted.phase)
        for (owner in ControlOwner.entries) {
            for (operation in ControlOperation.entries) assertNull(machine.tryAcquire(owner, operation))
        }
        assertEquals(accepted, machine.snapshot)
        assertFalse(machine.markPreparing(lease))
        assertFalse(machine.markActive(lease))
        assertEquals(accepted, machine.snapshot)
    }

    @Test
    fun racingInputLoopsAdmitExactlyOneOperation() {
        val machine = ControlStateMachine()
        val ready = CountDownLatch(ControlOwner.entries.size)
        val start = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(ControlOwner.entries.size)
        try {
            val attempts = ControlOwner.entries.map { owner ->
                workers.submit<ControlLease?> {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    machine.tryAcquire(owner, ControlOperation.INPUT)
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            val winners = attempts.mapNotNull { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, winners.size)
            assertEquals(winners.single(), machine.snapshot.lease)
            assertEquals(1L, machine.snapshot.revision)
        } finally {
            start.countDown()
            workers.shutdownNow()
        }
    }

    @Test
    fun recordingOwnerCanControlOnlyTheAppropriatePhase() {
        for (owner in ControlOwner.entries) {
            val machine = ControlStateMachine()
            val lease = requireNotNull(machine.tryAcquire(owner, ControlOperation.RECORDING))
            assertAllowed(machine, lease, setOf(ControlAction.START, ControlAction.STOP))
            assertFalse(machine.markActive(lease))
            assertTrue(machine.markPreparing(lease))
            assertAllowed(machine, lease, setOf(ControlAction.STOP))
            assertFalse(machine.markPreparing(lease))
            assertTrue(machine.markActive(lease))
            assertAllowed(machine, lease, setOf(ControlAction.STOP, ControlAction.EXTEND))
            assertFalse(machine.markActive(lease))
            assertTrue(machine.markFinishing(lease))
            assertAllowed(machine, lease, emptySet())
            assertTrue(machine.isCurrent(lease))
            assertFalse(machine.markFinishing(lease))
            assertFalse(machine.markPreparing(lease))
            assertFalse(machine.markActive(lease))
            for (other in ControlOwner.entries) assertNull(machine.tryAcquire(other, ControlOperation.INPUT))
            assertTrue(machine.release(lease))
            assertIdle(machine.snapshot)
        }
    }

    @Test
    fun playbackOwnerCannotStartStopOrExtendARecording() {
        for (owner in ControlOwner.entries) {
            val machine = ControlStateMachine()
            val lease = requireNotNull(machine.tryAcquire(owner, ControlOperation.PLAYBACK))
            assertAllowed(machine, lease, setOf(ControlAction.PLAYBACK))
            assertFalse(machine.markPreparing(lease))
            assertTrue(machine.markActive(lease))
            assertAllowed(machine, lease, setOf(ControlAction.PLAYBACK))
            assertTrue(machine.markFinishing(lease))
            assertAllowed(machine, lease, emptySet())
            assertTrue(machine.release(lease))
        }
    }

    @Test
    fun inputReservationPromotesWithoutChangingItsOwnerOrToken() {
        for (operation in listOf(ControlOperation.RECORDING, ControlOperation.PLAYBACK)) {
            val machine = ControlStateMachine()
            val lease = requireNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
            assertAllowed(machine, lease, emptySet())
            assertFalse(machine.promote(lease, ControlOperation.INPUT))
            assertTrue(machine.promote(lease, operation))
            assertEquals(lease, machine.snapshot.lease)
            assertEquals(ControlPhase.ACCEPTED, machine.snapshot.phase)
            assertEquals(operation, machine.snapshot.operation)
            assertFalse(machine.promote(lease, operation))
            assertFalse(machine.promote(lease, ControlOperation.INPUT))
        }
    }

    @Test
    fun completedVoiceRecordingHandsOffToPlaybackWithoutAdmittingAnotherOwner() {
        val machine = ControlStateMachine()
        val recording = requireNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.RECORDING))
        assertTrue(machine.markPreparing(recording))
        assertTrue(machine.markActive(recording))
        assertTrue(machine.markFinishing(recording))
        val revision = machine.snapshot.revision
        val playback = requireNotNull(machine.completeRecordingForPlayback(recording))
        assertEquals(ControlOwner.HANDS_FREE, playback.owner)
        assertNotEquals(recording.id, playback.id)
        assertEquals(playback, machine.snapshot.lease)
        assertEquals(ControlOperation.PLAYBACK, machine.snapshot.operation)
        assertEquals(ControlPhase.ACCEPTED, machine.snapshot.phase)
        assertEquals(revision + 1L, machine.snapshot.revision)
        assertAllowed(machine, playback, setOf(ControlAction.PLAYBACK))
        for (owner in ControlOwner.entries) assertNull(machine.tryAcquire(owner, ControlOperation.INPUT))
        // A late save/stop/cancel callback from the recorder cannot touch playback.
        assertFalse(machine.isCurrent(recording))
        assertFalse(machine.release(recording))
        assertFalse(machine.markFinishing(recording))
        assertNull(machine.completeRecordingForPlayback(recording))
        assertTrue(machine.markActive(playback))
        assertTrue(machine.release(playback))
        assertIdle(machine.snapshot)
    }

    @Test
    fun playbackHandoffRequiresFinishedRecordingOwnedByHandsFree() {
        for (owner in ControlOwner.entries) {
            for (operation in ControlOperation.entries) {
                val machine = ControlStateMachine()
                val lease = requireNotNull(machine.tryAcquire(owner, operation))
                val accepted = machine.snapshot
                assertNull(machine.completeRecordingForPlayback(lease))
                assertEquals(accepted, machine.snapshot)
                if (operation == ControlOperation.RECORDING) {
                    assertTrue(machine.markPreparing(lease))
                    assertNull(machine.completeRecordingForPlayback(lease))
                    assertTrue(machine.markActive(lease))
                    assertNull(machine.completeRecordingForPlayback(lease))
                }
                assertTrue(machine.markFinishing(lease))
                val finishing = machine.snapshot
                if (owner == ControlOwner.HANDS_FREE && operation == ControlOperation.RECORDING) {
                    assertNotNull(machine.completeRecordingForPlayback(lease))
                } else {
                    assertNull(machine.completeRecordingForPlayback(lease))
                    assertEquals(finishing, machine.snapshot)
                }
            }
        }
    }

    @Test
    fun handoffNeverPublishesIdleOrReleasesAReplacementPlaybackLease() {
        assertIdle(ControlOwnership.snapshot)
        val seen = mutableListOf<ControlState>()
        val unsubscribe = ControlOwnership.addListener { seen.add(it) }
        try {
            val recording = requireNotNull(ControlOwnership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.RECORDING))
            assertTrue(ControlOwnership.markFinishing(recording))
            seen.clear()
            val playback = requireNotNull(ControlOwnership.completeRecordingForPlayback(recording))
            assertEquals(1, seen.size)
            assertEquals(playback, seen.single().lease)
            assertEquals(ControlOperation.PLAYBACK, seen.single().operation)
            assertFalse(ControlOwnership.release(recording))
            assertEquals(playback, ControlOwnership.snapshot.lease)
            assertNull(ControlOwnership.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.RECORDING))
        } finally {
            unsubscribe()
            ControlOwnership.snapshot.lease?.let(ControlOwnership::release)
        }
    }

    @Test
    fun finishingCanCancelAnyCurrentOperationButDoesNotReleaseItEarly() {
        for (operation in ControlOperation.entries) {
            val machine = ControlStateMachine()
            val lease = requireNotNull(machine.tryAcquire(ControlOwner.MANUAL, operation))
            assertTrue(machine.markFinishing(lease))
            assertFalse(machine.promote(lease, ControlOperation.RECORDING))
            assertAllowed(machine, lease, emptySet())
            assertNull(machine.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.RECORDING))
            assertTrue(machine.release(lease))
            assertFalse(machine.release(lease))
            assertNotNull(machine.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.RECORDING))
        }
    }

    @Test
    fun staleCallbacksCannotStartStopOrReleaseALaterOperationWithTheSameOwner() {
        val machine = ControlStateMachine()
        val stale = requireNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.RECORDING))
        assertTrue(machine.release(stale))
        val current = requireNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.RECORDING))
        assertNotEquals(stale.id, current.id)
        val before = machine.snapshot
        assertFalse(machine.isCurrent(stale))
        for (action in ControlAction.entries) assertFalse(machine.allows(stale.owner, action, stale))
        assertFalse(machine.promote(stale, ControlOperation.PLAYBACK))
        assertFalse(machine.markPreparing(stale))
        assertFalse(machine.markActive(stale))
        assertFalse(machine.markFinishing(stale))
        assertFalse(machine.release(stale))
        assertEquals(before, machine.snapshot)
        assertTrue(machine.allows(current.owner, ControlAction.START, current))
    }

    @Test
    fun leaseIdentityIncludesOwnerAndDoesNotRestartAtTheSameIdForANewMachine() {
        val firstMachine = ControlStateMachine()
        val lease = requireNotNull(firstMachine.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.RECORDING))
        assertEquals(lease.id, UUID.fromString(lease.id).toString())
        val forgedOwner = lease.copy(owner = ControlOwner.HANDS_FREE)
        assertFalse(firstMachine.isCurrent(forgedOwner))
        assertFalse(firstMachine.allows(forgedOwner.owner, ControlAction.START, forgedOwner))
        assertFalse(firstMachine.release(forgedOwner))
        val nextMachine = ControlStateMachine()
        val next = requireNotNull(nextMachine.tryAcquire(lease.owner, ControlOperation.RECORDING))
        assertNotEquals(lease.id, next.id)
        assertFalse(nextMachine.isCurrent(lease))
        assertFalse(nextMachine.release(lease))
    }

    @Test
    fun startupFailureCanReleaseItsOwnReservationOrPreparingCapture() {
        for (preparing in listOf(false, true)) {
            val machine = ControlStateMachine()
            val failed = requireNotNull(machine.tryAcquire(ControlOwner.MANUAL, ControlOperation.RECORDING))
            if (preparing) assertTrue(machine.markPreparing(failed))
            assertTrue(machine.release(failed))
            assertIdle(machine.snapshot)
            val next = requireNotNull(machine.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.INPUT))
            assertFalse(machine.release(failed))
            assertEquals(next, machine.snapshot.lease)
        }
    }

    @Test
    fun loopAvailabilityDependsOnItsEnablementAndOperationOwnerNotAudioRoute() {
        val machine = ControlStateMachine()
        for (owner in ControlOwner.entries) {
            assertEquals(ControlLoopState.READY, machine.snapshot.loopState(owner, enabled = true))
            assertEquals(ControlLoopState.OFF, machine.snapshot.loopState(owner, enabled = false))
        }
        val lease = requireNotNull(machine.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.RECORDING))
        for (owner in ControlOwner.entries) {
            assertEquals(
                if (owner == lease.owner) ControlLoopState.OWNED else ControlLoopState.SUSPENDED,
                machine.snapshot.loopState(owner, enabled = true)
            )
            assertEquals(ControlLoopState.OFF, machine.snapshot.loopState(owner, enabled = false))
        }
        assertTrue(machine.markFinishing(lease))
        assertEquals(ControlLoopState.SUSPENDED, machine.snapshot.loopState(ControlOwner.BLUETOOTH, enabled = true))
        assertTrue(machine.release(lease))
        assertEquals(ControlLoopState.READY, machine.snapshot.loopState(ControlOwner.BLUETOOTH, enabled = true))
        assertEquals(ControlLoopState.OFF, machine.snapshot.loopState(ControlOwner.HANDS_FREE, enabled = false))
    }

    @Test
    fun revisionsChangeOnlyForAcceptedTransitions() {
        val machine = ControlStateMachine()
        assertEquals(0L, machine.snapshot.revision)
        val lease = requireNotNull(machine.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.INPUT))
        assertEquals(1L, machine.snapshot.revision)
        assertFalse(machine.markActive(lease))
        assertFalse(machine.promote(lease, ControlOperation.INPUT))
        assertNull(machine.tryAcquire(ControlOwner.MANUAL, ControlOperation.PLAYBACK))
        assertEquals(1L, machine.snapshot.revision)
        assertTrue(machine.promote(lease, ControlOperation.RECORDING))
        assertEquals(2L, machine.snapshot.revision)
        assertTrue(machine.markPreparing(lease))
        assertEquals(3L, machine.snapshot.revision)
        assertTrue(machine.markActive(lease))
        assertEquals(4L, machine.snapshot.revision)
        assertTrue(machine.markFinishing(lease))
        assertFalse(machine.markFinishing(lease))
        assertEquals(5L, machine.snapshot.revision)
        assertTrue(machine.release(lease))
        assertFalse(machine.release(lease))
        assertEquals(6L, machine.snapshot.revision)
    }

    @Test
    fun coordinatorPublishesInitialSnapshotAndOnlyChangedStates() {
        assertIdle(ControlOwnership.snapshot)
        val seen = mutableListOf<ControlState>()
        val unsubscribe = ControlOwnership.addListener { seen.add(it) }
        try {
            assertEquals(listOf(ControlOwnership.snapshot), seen)
            val lease = requireNotNull(ControlOwnership.tryAcquire(ControlOwner.MANUAL, ControlOperation.INPUT))
            assertEquals(2, seen.size)
            assertEquals(ControlOwnership.snapshot, ControlOwnership.state.value)
            assertFalse(ControlOwnership.markActive(lease))
            assertNull(ControlOwnership.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.RECORDING))
            assertEquals(2, seen.size)
            unsubscribe()
            assertTrue(ControlOwnership.release(lease))
            assertEquals(2, seen.size)
            assertEquals(ControlOwnership.snapshot, ControlOwnership.state.value)
        } finally {
            unsubscribe()
            ControlOwnership.snapshot.lease?.let(ControlOwnership::release)
        }
    }

    @Test
    fun reentrantListenerChangesAreDeliveredInRevisionOrderToEverySubscriber() {
        assertIdle(ControlOwnership.snapshot)
        val baseline = ControlOwnership.snapshot.revision
        val first = mutableListOf<Long>()
        val second = mutableListOf<Long>()
        val unsubscribeFirst = ControlOwnership.addListener { state ->
            first.add(state.revision)
            if (state.operation == ControlOperation.INPUT && state.phase == ControlPhase.ACCEPTED) {
                state.lease?.let { ControlOwnership.promote(it, ControlOperation.RECORDING) }
            }
        }
        val unsubscribeSecond = ControlOwnership.addListener { second.add(it.revision) }
        try {
            val lease = requireNotNull(ControlOwnership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
            val expected = listOf(baseline, baseline + 1L, baseline + 2L)
            assertEquals(expected, first)
            assertEquals(expected, second)
            assertEquals(ControlOperation.RECORDING, ControlOwnership.snapshot.operation)
            assertEquals(lease, ControlOwnership.state.value.lease)
            assertEquals(baseline + 2L, ControlOwnership.state.value.revision)
        } finally {
            unsubscribeFirst()
            unsubscribeSecond()
            ControlOwnership.snapshot.lease?.let(ControlOwnership::release)
        }
    }

    @Test
    fun listenerAddedDuringDeliveryGetsCurrentSnapshotWithoutOlderQueuedEvents() {
        assertIdle(ControlOwnership.snapshot)
        val late = mutableListOf<Long>()
        var unsubscribeLate: (() -> Unit)? = null
        val unsubscribeFirst = ControlOwnership.addListener { state ->
            if (state.operation == ControlOperation.INPUT && state.phase == ControlPhase.ACCEPTED) {
                val lease = requireNotNull(state.lease)
                ControlOwnership.promote(lease, ControlOperation.RECORDING)
                unsubscribeLate = ControlOwnership.addListener { late.add(it.revision) }
            }
        }
        try {
            val lease = requireNotNull(ControlOwnership.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.INPUT))
            val acceptedRevision = ControlOwnership.snapshot.revision
            assertEquals(listOf(acceptedRevision), late)
            assertTrue(ControlOwnership.markPreparing(lease))
            assertEquals(listOf(acceptedRevision, acceptedRevision + 1L), late)
        } finally {
            unsubscribeFirst()
            unsubscribeLate?.invoke()
            ControlOwnership.snapshot.lease?.let(ControlOwnership::release)
        }
    }

    private fun assertAllowed(machine: ControlStateMachine, lease: ControlLease, allowed: Set<ControlAction>) {
        for (actor in ControlOwner.entries) {
            for (action in ControlAction.entries) {
                assertEquals("$actor $action in ${machine.snapshot}",
                    actor == lease.owner && action in allowed, machine.allows(actor, action, lease))
            }
        }
    }

    private fun assertIdle(state: ControlState) {
        assertNull(state.lease)
        assertNull(state.operation)
        assertNull(state.phase)
    }
}
