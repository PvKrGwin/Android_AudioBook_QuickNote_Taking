package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.HeadsetSignalProbePolicy.Action
import com.praveen.ridernotes.recording.HeadsetSignalProbePolicy.Outcome
import com.praveen.ridernotes.recording.HeadsetSignalProbePolicy.Sample
import org.junit.Assert.*
import org.junit.Test

class HeadsetSignalProbePolicyTest {
    private fun acceptedRead(policy: HeadsetSignalProbePolicy, at: Long) {
        assertEquals(Action.REQUEST, policy.next(at))
        assertTrue(policy.requested(at, accepted = true))
        assertTrue(policy.requestPending)
    }

    @Test fun registrationRetriesAreSpacedAndAcceptanceStartsOnePendingRead() {
        val policy = HeadsetSignalProbePolicy(10_000)
        assertEquals(Action.REQUEST, policy.next(10_000))
        assertTrue(policy.requested(10_000, accepted = false))
        assertFalse(policy.hasAcceptedRequest)
        assertFalse(policy.requestPending)
        assertEquals(Action.WAIT, policy.next(10_499))

        acceptedRead(policy, 10_500)
        assertTrue(policy.hasAcceptedRequest)
        assertTrue(policy.onResult(10_550, rawRssi = 0, status = 0))
        assertEquals(Action.WAIT, policy.next(11_499))
        assertEquals(Action.REQUEST, policy.next(11_500))
    }

    @Test fun noRegistrationWithinThreeSecondsEndsTheSession() {
        val policy = HeadsetSignalProbePolicy(0)
        for (at in 0L..2_500L step 500L) {
            assertEquals(Action.REQUEST, policy.next(at))
            assertTrue(policy.requested(at, accepted = false))
        }
        assertEquals(Action.WAIT, policy.next(2_999))
        assertEquals(Action.FINISHED, policy.next(3_000))
        assertEquals(Outcome.REGISTRATION_UNAVAILABLE, policy.outcome)
        assertFalse(policy.requested(3_000, accepted = true))
        assertFalse(policy.onResult(3_001, rawRssi = -50, status = 0))
        assertTrue(policy.samples.isEmpty())
        policy.stop()
        assertEquals(Outcome.REGISTRATION_UNAVAILABLE, policy.outcome)
    }

    @Test fun anAcceptedRequestCannotOverlapAndMustReceiveACallback() {
        val policy = HeadsetSignalProbePolicy(0)
        acceptedRead(policy, 0)
        assertEquals(Action.WAIT, policy.next(500))
        assertFalse(policy.requested(500, accepted = true))
        assertEquals(Action.WAIT, policy.next(2_999))
        assertEquals(Action.FINISHED, policy.next(3_000))
        assertEquals(Outcome.RESPONSE_TIMEOUT, policy.outcome)
        assertFalse(policy.requestPending)
        assertFalse(policy.onResult(3_001, rawRssi = -50, status = 0))
        assertTrue(policy.samples.isEmpty())
    }

    @Test fun rawZeroSentinelAndFailureStatusAreRetainedWithoutStrengthClassification() {
        val policy = HeadsetSignalProbePolicy(500)
        acceptedRead(policy, 500)
        assertTrue(policy.onResult(510, rawRssi = 0, status = 0))
        acceptedRead(policy, 1_500)
        assertTrue(policy.onResult(1_510, rawRssi = 127, status = 0))
        acceptedRead(policy, 2_500)
        assertTrue(policy.onResult(2_510, rawRssi = -128, status = 133))
        assertEquals(listOf(Sample(10, 0, 0), Sample(1_010, 127, 0), Sample(2_010, -128, 133)),
            policy.samples)
        assertNull(policy.outcome)
    }

    @Test fun unsolicitedAndImmediateDuplicateCallbacksDoNotCreateEvidence() {
        val policy = HeadsetSignalProbePolicy(0)
        assertFalse(policy.onResult(0, rawRssi = -97, status = 0))
        acceptedRead(policy, 0)
        assertTrue(policy.onResult(30, rawRssi = -53, status = 0))
        assertFalse(policy.onResult(30, rawRssi = -54, status = 0))
        // A duplicate with an older timestamp is ignored before it can affect the clock.
        assertFalse(policy.onResult(10, rawRssi = -55, status = 0))
        assertEquals(listOf(Sample(30, -53, 0)), policy.samples)
        assertEquals(Action.REQUEST, policy.next(1_000))
    }

    @Test fun callbackAtResponseTimeoutIsRejectedEvenWithoutAPrecedingTimerTick() {
        val policy = HeadsetSignalProbePolicy(0)
        acceptedRead(policy, 0)
        assertFalse(policy.onResult(3_000, rawRssi = -50, status = 0))
        assertEquals(Outcome.RESPONSE_TIMEOUT, policy.outcome)
        assertTrue(policy.samples.isEmpty())
        assertEquals(Action.FINISHED, policy.next(3_001))
    }

    @Test fun callbackJustBeforeTimeoutCanReleaseTheNextRead() {
        val policy = HeadsetSignalProbePolicy(0)
        acceptedRead(policy, 0)
        assertTrue(policy.onResult(2_999, rawRssi = -50, status = 0))
        acceptedRead(policy, 2_999)
        // Registration timeout no longer applies after a request has been accepted.
        assertEquals(Action.WAIT, policy.next(3_000))
        assertTrue(policy.onResult(3_001, rawRssi = -51, status = 0))
    }

    @Test fun rejectedRequestAfterRegistrationStillUsesBackoff() {
        val policy = HeadsetSignalProbePolicy(0)
        acceptedRead(policy, 0)
        assertTrue(policy.onResult(20, rawRssi = 0, status = 0))
        assertTrue(policy.requested(1_000, accepted = false))
        assertEquals(Action.WAIT, policy.next(1_499))
        acceptedRead(policy, 1_500)
        assertTrue(policy.onResult(1_510, rawRssi = 0, status = 0))
        assertEquals(Action.WAIT, policy.next(2_499))
        assertEquals(Action.REQUEST, policy.next(2_500))
    }

    @Test fun hardDeadlineStopsEvenWithAPendingRequest() {
        val policy = HeadsetSignalProbePolicy(0)
        acceptedRead(policy, 0)
        assertTrue(policy.onResult(20, rawRssi = -53, status = 0))
        acceptedRead(policy, 14_000)
        assertEquals(Action.WAIT, policy.next(14_999))
        assertEquals(Action.FINISHED, policy.next(15_000))
        assertEquals(Outcome.DEADLINE, policy.outcome)
        assertFalse(policy.requestPending)
        assertFalse(policy.onResult(15_000, rawRssi = -97, status = 0))
        assertEquals(listOf(Sample(20, -53, 0)), policy.samples)
    }

    @Test fun hardDeadlineAlsoAppliesWhenOnlyACallbackArrives() {
        val policy = HeadsetSignalProbePolicy(0)
        acceptedRead(policy, 0)
        assertTrue(policy.onResult(20, rawRssi = 0, status = 0))
        acceptedRead(policy, 14_000)
        assertFalse(policy.onResult(15_000, rawRssi = -50, status = 0))
        assertEquals(Outcome.DEADLINE, policy.outcome)
        assertEquals(1, policy.samples.size)
    }

    @Test fun timeAndRequestSpacingBoundTheReportToFifteenResponses() {
        val policy = HeadsetSignalProbePolicy(0)
        for (index in 0 until 15) {
            val at = index * 1_000L
            acceptedRead(policy, at)
            assertTrue(policy.onResult(at + 1, rawRssi = index - 70, status = 0))
            assertEquals(Action.WAIT, policy.next(at + 999))
        }
        assertEquals(15, policy.samples.size)
        assertEquals(Action.FINISHED, policy.next(15_000))
        assertFalse(policy.requested(15_000, accepted = true))
        assertFalse(policy.onResult(15_001, rawRssi = -53, status = 0))
        assertEquals(15, policy.samples.size)
    }

    @Test fun cancellationIsTerminalAndKeepsAlreadyCapturedEvidence() {
        val policy = HeadsetSignalProbePolicy(0)
        acceptedRead(policy, 0)
        assertTrue(policy.onResult(20, rawRssi = 0, status = 0))
        val before = policy.samples
        acceptedRead(policy, 1_000)
        policy.stop()
        assertEquals(Outcome.CANCELLED, policy.outcome)
        assertFalse(policy.requestPending)
        assertFalse(policy.onResult(1_020, rawRssi = -53, status = 0))
        assertEquals(Action.FINISHED, policy.next(15_000))
        assertEquals(Outcome.CANCELLED, policy.outcome)
        assertEquals(before, policy.samples)
    }

    @Test fun aBackwardsClockEndsTheSessionWithoutAcceptingMoreSamples() {
        val policy = HeadsetSignalProbePolicy(100)
        acceptedRead(policy, 100)
        assertEquals(Action.WAIT, policy.next(200))
        assertFalse(policy.onResult(199, rawRssi = 0, status = 0))
        assertEquals(Outcome.CLOCK_INVALID, policy.outcome)
        assertEquals(Action.FINISHED, policy.next(201))
        assertTrue(policy.samples.isEmpty())
    }

    @Test fun timestampsNearLongLimitDoNotOverflowTheBudget() {
        val startedAt = Long.MAX_VALUE - 16_000
        val policy = HeadsetSignalProbePolicy(startedAt)
        acceptedRead(policy, startedAt)
        assertTrue(policy.onResult(startedAt + 1, rawRssi = 0, status = 0))
        assertEquals(Action.FINISHED, policy.next(startedAt + 15_000))
        assertEquals(Outcome.DEADLINE, policy.outcome)
        assertEquals(listOf(Sample(1, 0, 0)), policy.samples)
    }

    @Test fun negativeInitialClockCannotStartAnExperiment() {
        val policy = HeadsetSignalProbePolicy(-1)
        assertEquals(Action.FINISHED, policy.next(0))
        assertEquals(Outcome.CLOCK_INVALID, policy.outcome)
        assertFalse(policy.requested(0, accepted = true))
        assertTrue(policy.samples.isEmpty())
    }
}
