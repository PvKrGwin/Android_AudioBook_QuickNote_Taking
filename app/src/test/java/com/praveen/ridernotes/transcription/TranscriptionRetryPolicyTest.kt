package com.praveen.ridernotes.transcription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptionRetryPolicyTest {
    @Test
    fun transcriptionFailuresUseThreeDelayedRetriesThenStayExhausted() {
        val firstFailure = TranscriptionRetryPolicy.afterFailure(TranscriptionRetryPolicy.State(), 1_000L)
        assertEquals(61_000L, TranscriptionRetryPolicy.dueAt(firstFailure))
        assertEquals(0, firstFailure.attempts)

        val firstRetry = TranscriptionRetryPolicy.afterAttempt(firstFailure)
        val secondFailure = TranscriptionRetryPolicy.afterFailure(firstRetry, 100_000L)
        assertEquals(1, secondFailure.attempts)
        assertEquals(400_000L, TranscriptionRetryPolicy.dueAt(secondFailure))

        val secondRetry = TranscriptionRetryPolicy.afterAttempt(secondFailure)
        val thirdFailure = TranscriptionRetryPolicy.afterFailure(secondRetry, 500_000L)
        assertEquals(2, thirdFailure.attempts)
        assertEquals(2_300_000L, TranscriptionRetryPolicy.dueAt(thirdFailure))

        val thirdRetry = TranscriptionRetryPolicy.afterAttempt(thirdFailure)
        val exhausted = TranscriptionRetryPolicy.afterFailure(thirdRetry, 3_000_000L)
        assertEquals(3, exhausted.attempts)
        assertNull(TranscriptionRetryPolicy.dueAt(exhausted))
        assertEquals(exhausted, TranscriptionRetryPolicy.afterFailure(exhausted, 5_000_000L))
    }

    @Test
    fun refreshAndRestartDoNotPostponeAnExistingRetryOrResetItsBudget() {
        val persisted = TranscriptionRetryPolicy.State(attempts = 1, nextRetryAtMs = 400_000L)
        assertEquals(persisted, TranscriptionRetryPolicy.afterFailure(persisted, 200_000L))
        assertEquals(persisted, TranscriptionRetryPolicy.afterFailure(persisted, 900_000L))
        assertEquals(400_000L, TranscriptionRetryPolicy.dueAt(persisted))

        val interruptedAttempt = TranscriptionRetryPolicy.State(attempts = 2)
        val failedAgain = TranscriptionRetryPolicy.afterFailure(interruptedAttempt, 900_000L)
        assertEquals(2, failedAgain.attempts)
        assertEquals(2_700_000L, TranscriptionRetryPolicy.dueAt(failedAgain))
    }

    @Test
    fun restoreFailuresHaveTheirOwnThreeRetryOpportunities() {
        var state = TranscriptionRetryPolicy.afterRestoreFailure(TranscriptionRetryPolicy.State(), 1_000L)
        assertEquals(0, state.attempts)
        assertEquals(61_000L, TranscriptionRetryPolicy.dueAt(state))

        state = TranscriptionRetryPolicy.afterRestoreFailure(state, 61_000L)
        assertEquals(1, state.attempts)
        assertEquals(361_000L, TranscriptionRetryPolicy.dueAt(state))

        state = TranscriptionRetryPolicy.afterRestoreFailure(state, 361_000L)
        assertEquals(2, state.attempts)
        assertEquals(2_161_000L, TranscriptionRetryPolicy.dueAt(state))

        state = TranscriptionRetryPolicy.afterRestoreFailure(state, 2_161_000L)
        assertEquals(3, state.attempts)
        assertNull(TranscriptionRetryPolicy.dueAt(state))
        assertEquals(state, TranscriptionRetryPolicy.afterRestoreFailure(state, 4_000_000L))
    }

    @Test
    fun explicitResetAllowsNewRetriesAndFreshWorkHasNoDelay() {
        val reset = TranscriptionRetryPolicy.State()
        assertEquals(0L, TranscriptionRetryPolicy.dueAt(reset))
        assertEquals(60_100L, TranscriptionRetryPolicy.dueAt(TranscriptionRetryPolicy.afterFailure(reset, 100L)))
        assertTrue(TranscriptionRetryPolicy.State(attempts = 3).exhausted)
    }
}
