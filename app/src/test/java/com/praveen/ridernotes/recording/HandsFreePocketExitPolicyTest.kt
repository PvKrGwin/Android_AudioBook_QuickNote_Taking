package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreePocketExitPolicyTest {
    @Test fun incompleteOrBriefCoverageDoesNotRequestAnExit() {
        val sensors = monitoring()
        val exit = HandsFreePocketExitPolicy()
        exit.observe(sensors.light(0f, 100L, 100L).state.shouldSuspend)
        exit.observe(sensors.proximity(0f, 5f, 100L, 100L).state.shouldSuspend)
        exit.observe(sensors.proximity(5f, 5f, 2_500L, 2_500L).state.shouldSuspend)
        exit.observe(sensors.evaluate(2_600L).state.shouldSuspend)
        assertFalse(exit.pending)
    }

    @Test fun takingThePhoneOutDuringAnExitDoesNotCancelIt() {
        val sensors = monitoring()
        val exit = HandsFreePocketExitPolicy()
        sensors.light(0f, 100L, 100L)
        sensors.proximity(0f, 5f, 100L, 100L)
        exit.observe(sensors.evaluate(2_600L).state.shouldSuspend)
        assertTrue(exit.pending)

        sensors.proximity(5f, 5f, 3_000L, 3_000L)
        sensors.screenChanged(true, 3_000L)
        val cleared = sensors.evaluate(4_000L).state
        assertFalse(cleared.shouldSuspend)
        exit.observe(cleared.shouldSuspend)
        assertTrue(exit.pending)
    }

    @Test fun invalidatedSensorEvidenceDoesNotCancelAnAlreadyConfirmedExit() {
        val sensors = monitoring()
        val exit = HandsFreePocketExitPolicy()
        sensors.light(0f, 100L, 100L)
        sensors.proximity(0f, 5f, 100L, 100L)
        exit.observe(sensors.evaluate(2_600L).state.shouldSuspend)
        exit.observe(sensors.light(Float.NaN, 3_000L, 3_000L).state.shouldSuspend)
        exit.observe(sensors.stop().state.shouldSuspend)
        assertTrue(exit.pending)
    }

    @Test fun waitingForAcceptedWorkAndItsCallbacksCannotClearTheExitIntent() {
        val exit = HandsFreePocketExitPolicy()
        val ownership = ControlStateMachine()
        val command = checkNotNull(ownership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        exit.observe(true)
        exit.observe(false)
        assertTrue(ownership.isCurrent(command))
        assertFalse(shouldResumeHandsFreeListening(true, command, false, false, exit.pending))
        ownership.release(command)
        assertFalse(shouldResumeHandsFreeListening(true, null, false, true, exit.pending))
        assertFalse(shouldResumeHandsFreeListening(true, null, false, false, exit.pending))
        assertTrue(exit.pending)
    }

    @Test fun cleanupResetAllowsOnlyAFreshDetectionToRequestAnotherExit() {
        val exit = HandsFreePocketExitPolicy()
        exit.observe(true)
        exit.reset()
        exit.observe(false)
        assertFalse(exit.pending)
        exit.observe(true)
        assertTrue(exit.pending)
        exit.observe(true)
        assertTrue(exit.pending)
    }

    private fun monitoring() = HandsFreePocketPolicy().apply {
        start(true, true, false, 100L)
    }
}
