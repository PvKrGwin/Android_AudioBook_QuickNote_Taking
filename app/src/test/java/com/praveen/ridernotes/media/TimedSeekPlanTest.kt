package com.praveen.ridernotes.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimedSeekPlanTest {
    private fun snapshot(
        position: Long = 100_000L,
        updatedAt: Long = 1_000L,
        speed: Float = 0f,
        state: TimedSeekState = TimedSeekState.PAUSED
    ) = TimedSeekSnapshot(position, updatedAt, speed, state)

    private fun attempt(starting: TimedSeekSnapshot = snapshot(), seconds: Int = 40): TimedSeekAttempt {
        val plan = TimedSeekPlan.create(seconds, starting, 10_000L)!!
        return plan.beginAttempt(starting, 12_000L)!!.also { it.dispatchOnce {} }
    }

    @Test
    fun fortySecondsKeepsItsAbsoluteTargetAcrossTheAcknowledgement() {
        val plan = TimedSeekPlan.create(40, snapshot(), 10_000L)!!
        val laterPosition = snapshot(position = 104_000L, updatedAt = 14_000L)
        val request = plan.beginAttempt(laterPosition, 14_000L)!!
        val writes = mutableListOf<Long>()
        request.dispatchOnce { writes += it }
        assertEquals(60_000L, plan.targetPositionMs)
        assertEquals(listOf(60_000L), writes)
        assertEquals(100_000L, plan.startingReportedPositionMs)
        assertEquals(100_000L, plan.startingEstimatedPositionMs)
    }

    @Test
    fun pausedPositionNeverAccruesElapsedPlaybackButPlayingPositionDoes() {
        val paused = snapshot(position = 80_000L, speed = 1f)
        val playing = paused.copy(state = TimedSeekState.PLAYING, speed = 2f)
        assertEquals(40_000L, TimedSeekPlan.create(40, paused, 11_000L)!!.targetPositionMs)
        assertEquals(60_000L, TimedSeekPlan.create(40, playing, 11_000L)!!.targetPositionMs)
    }

    @Test
    fun unknownInvalidOrTransitionalPositionsCannotBecomeTimedRequests() {
        for (invalid in listOf(
            snapshot(position = -1L),
            snapshot(updatedAt = 11_000L),
            snapshot(speed = Float.NaN),
            snapshot(speed = Float.POSITIVE_INFINITY),
            snapshot(speed = -1f),
            snapshot(updatedAt = 0L, speed = 1f, state = TimedSeekState.PLAYING),
            snapshot(state = TimedSeekState.BUFFERING),
            snapshot(state = TimedSeekState.REWINDING)
        )) assertNull(TimedSeekPlan.create(40, invalid, 10_000L))
        assertNull(TimedSeekPlan.create(20, snapshot(), -1L))
        assertNull(TimedSeekPlan.create(15, snapshot(), 10_000L))
        assertNotNull(TimedSeekPlan.create(40, snapshot(updatedAt = 0L), 10_000L))
    }

    @Test
    fun beginningOfMediaClampsToZeroButStaleNearbyPositionDoesNotConfirmIt() {
        val starting = snapshot(position = 500L)
        val request = attempt(starting)
        assertEquals(0L, request.plan.targetPositionMs)
        assertTrue(request.plan.clampedToStart)
        assertEquals(TimedSeekOutcome.WAITING, request.confirm(starting, 12_100L).outcome)
        assertEquals(
            TimedSeekOutcome.WAITING,
            request.confirm(starting.copy(updatedAtMs = 12_100L), 12_100L).outcome
        )
        assertEquals(TimedSeekOutcome.NOT_CONFIRMED, request.confirm(starting, 14_000L).outcome)
        assertEquals(
            TimedSeekOutcome.CONFIRMED,
            request.confirm(snapshot(position = 0L, updatedAt = 12_100L), 12_100L).outcome
        )
    }

    @Test
    fun aDefaultTwentySecondJumpDoesNotConfirmARequestedFortySeconds() {
        val request = attempt()
        val wrongJump = snapshot(position = 80_000L, updatedAt = 12_100L)
        assertEquals(TimedSeekOutcome.WAITING, request.confirm(wrongJump, 12_100L).outcome)
        assertEquals(TimedSeekOutcome.NOT_CONFIRMED, request.confirm(wrongJump, 14_000L).outcome)
        assertEquals(
            TimedSeekOutcome.CONFIRMED,
            request.confirm(snapshot(position = 60_000L, updatedAt = 12_100L), 12_200L).outcome
        )
    }

    @Test
    fun confirmationRequiresNewTimestampOrChangedPositionWithinTheDispatchMillisecond() {
        val request = attempt()
        assertEquals(
            TimedSeekOutcome.WAITING,
            request.confirm(snapshot(position = 60_000L, updatedAt = 11_999L), 12_100L).outcome
        )
        assertEquals(
            TimedSeekOutcome.WAITING,
            request.confirm(snapshot(position = 60_000L, updatedAt = 0L), 12_100L).outcome
        )
        assertEquals(
            TimedSeekOutcome.WAITING,
            request.confirm(snapshot(position = 60_000L, updatedAt = 13_000L), 12_100L).outcome
        )
        val sameMillisecond = snapshot(updatedAt = 12_000L)
        val plan = TimedSeekPlan.create(40, sameMillisecond, 12_000L)!!
        val immediate = plan.beginAttempt(sameMillisecond, 12_000L)!!.also { it.dispatchOnce {} }
        assertEquals(
            TimedSeekOutcome.CONFIRMED,
            immediate.confirm(sameMillisecond.copy(positionMs = 60_000L), 12_000L).outcome
        )
    }

    @Test
    fun allowsBoundedRealPlaybackProgressAfterSeekAndRejectsLateOrExcessiveMovement() {
        val request = attempt()
        val playing = snapshot(61_500L, 13_000L, 1.5f, TimedSeekState.PLAYING)
        assertEquals(TimedSeekOutcome.CONFIRMED, request.confirm(playing, 13_100L).outcome)
        assertEquals(
            TimedSeekOutcome.WAITING,
            request.confirm(playing.copy(positionMs = 80_000L, speed = 100f), 13_100L).outcome
        )
        assertEquals(
            TimedSeekOutcome.NOT_CONFIRMED,
            request.confirm(playing.copy(positionMs = 60_000L, updatedAtMs = 14_001L), 14_001L).outcome
        )
    }

    @Test
    fun onePreparedRequestCanDispatchOnlyOneSeekEvenIfTheTransportThrows() {
        val plan = TimedSeekPlan.create(40, snapshot(), 10_000L)!!
        val request = plan.beginAttempt(snapshot(), 12_000L)!!
        var sends = 0
        runCatching { request.dispatchOnce { sends++; throw IllegalStateException("player disconnected") } }
        assertFalse(request.dispatchOnce { sends++ })
        assertNull(plan.beginAttempt(snapshot(), 12_500L))
        assertEquals(1, sends)
    }
}
