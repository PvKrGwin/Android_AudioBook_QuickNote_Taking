package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeSessionLifetimeTest {
    private val startedAt = 42_000L
    private val deadline = startedAt + 2 * 60 * 60 * 1_000L

    @Test fun listeningExpiresAtExactlyTwoHoursFromAcceptedStart() {
        assertEquals(deadline, HandsFreeSessionLifetime.deadline(startedAt))
        assertTrue(HandsFreeSessionLifetime.canListen(startedAt, startedAt, deadline - 1L))
        assertFalse(HandsFreeSessionLifetime.canListen(startedAt, startedAt, deadline))
        assertFalse(HandsFreeSessionLifetime.canListen(startedAt, startedAt, deadline + 1L))
    }

    @Test fun returningFromCommandsOrSuspensionUsesTheOriginalDeadline() {
        val afterOneHour = startedAt + 60 * 60 * 1_000L
        assertEquals(60 * 60 * 1_000L, HandsFreeSessionLifetime.remaining(startedAt, afterOneHour))
        assertEquals(1L, HandsFreeSessionLifetime.remaining(startedAt, deadline - 1L))
        assertEquals(0L, HandsFreeSessionLifetime.remaining(startedAt, deadline + 60_000L))
        assertFalse(HandsFreeSessionLifetime.canListen(startedAt, startedAt, deadline + 60_000L))
    }

    @Test fun anOldTimerCannotMatchANewerSessionEvenAfterItsOwnDeadline() {
        val newerSession = startedAt + 90_000L
        assertFalse(HandsFreeSessionLifetime.matches(startedAt, newerSession))
        assertFalse(HandsFreeSessionLifetime.canListen(startedAt, newerSession, deadline))
        assertTrue(HandsFreeSessionLifetime.canListen(newerSession, newerSession, deadline))
    }

    @Test fun appOpenInvalidationRejectsCommandsBeforeTheServiceEndIntentArrives() {
        assertFalse(HandsFreeSessionLifetime.canListen(startedAt, 0L, startedAt + 1L))
        assertFalse(HandsFreeSessionLifetime.matches(startedAt, 0L))
        assertFalse(HandsFreeSessionLifetime.canListen(0L, 0L, 0L))
    }
}
