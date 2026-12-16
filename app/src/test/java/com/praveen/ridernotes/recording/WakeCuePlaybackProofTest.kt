package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class WakeCuePlaybackProofTest {
    @Test fun requiresNaturalCompletionWithFullDurationProgressAndOutput() {
        assertEquals(1_500L, HANDS_FREE_WAKE_CUE_DURATION_MS)
        val proof = WakeCuePlaybackProof(1_500, 1_000, 5, true, 3)
        assertFalse(proof.completed(2_500, 3))
        assertTrue(proof.observe(500, 5, 3))
        assertFalse(proof.completed(2_419, 3))
        assertTrue(proof.completed(2_500, 3))
    }

    @Test fun retryAlertRequiresItsOwnFullDurationAndRouteEvidence() {
        val retry = WakeCuePlaybackProof(600, 1_000, 5, true, 3, expectedDurationMs = 600)
        assertFalse(retry.completed(1_600, 3)) // no observed progress
        assertTrue(retry.observe(300, 5, 3))
        assertFalse(retry.completed(1_519, 3)) // premature completion
        assertTrue(retry.completed(1_600, 3))
        assertFalse(retry.completed(1_600, 4)) // mic route changed

        val wrongClip = WakeCuePlaybackProof(300, 0, 5, true, 0, expectedDurationMs = 600)
        wrongClip.observe(250, 5, 0)
        assertFalse(wrongClip.completed(600, 0))

        val wrongRoute = WakeCuePlaybackProof(600, 0, 5, true, 0, expectedDurationMs = 600)
        assertFalse(wrongRoute.observe(300, 6, 0))
        assertFalse(wrongRoute.completed(600, 0))
    }

    @Test fun absentOrWrongRouteCannotAuthorizeCommands() {
        val missing = WakeCuePlaybackProof(1_500, 0, null, true, 0)
        assertTrue(missing.observe(1_000, null, 0))
        assertFalse(missing.completed(1_500, 0))
        val wrong = WakeCuePlaybackProof(1_500, 0, 5, true, 0)
        assertFalse(wrong.observe(1_000, 6, 0))
        assertFalse(wrong.completed(1_500, 0))
    }

    @Test fun routeOrMicChangeInvalidatesAttemptEvenIfItReturns() {
        val proof = WakeCuePlaybackProof(1_500, 0, null, true, 3)
        assertTrue(proof.observe(400, 5, 3))
        assertFalse(proof.observe(800, 6, 3))
        assertFalse(proof.observe(1_300, 5, 3))
        assertFalse(proof.completed(1_500, 3))
        val mic = WakeCuePlaybackProof(1_500, 0, 5, true, 3)
        assertTrue(mic.observe(500, 5, 3))
        assertFalse(mic.completed(1_500, 4))
        assertFalse(mic.sameRouteEpoch(4))
    }

    @Test fun incorrectDurationOrNoProgressNeverCountsAsSuccess() {
        val short = WakeCuePlaybackProof(300, 0, 5, true, 0)
        short.observe(250, 5, 0)
        assertFalse(short.completed(1_500, 0))
        val oldClip = WakeCuePlaybackProof(2_000, 0, 5, true, 0)
        oldClip.observe(1_000, 5, 0)
        assertFalse(oldClip.completed(2_000, 0))
        val silent = WakeCuePlaybackProof(1_500, 0, 5, true, 0)
        silent.observe(0, 5, 0)
        assertFalse(silent.completed(1_500, 0))
    }

    @Test fun olderAndroidWithoutRouteApiStillRequiresProgressAndCompletionTiming() {
        val proof = WakeCuePlaybackProof(1_500, 0, null, false, 0)
        assertTrue(proof.observe(500, null, 0))
        assertTrue(proof.completed(1_500, 0))
    }
}
