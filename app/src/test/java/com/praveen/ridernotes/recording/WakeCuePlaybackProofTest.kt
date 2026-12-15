package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class WakeCuePlaybackProofTest {
    @Test fun requiresNaturalCompletionWithFullDurationProgressAndOutput() {
        val proof = WakeCuePlaybackProof(2_000, 1_000, 5, true, 3)
        assertFalse(proof.completed(3_000, 3))
        assertTrue(proof.observe(500, 5, 3))
        assertFalse(proof.completed(2_919, 3))
        assertTrue(proof.completed(3_000, 3))
    }

    @Test fun absentOrWrongRouteCannotAuthorizeCommands() {
        val missing = WakeCuePlaybackProof(2_000, 0, null, true, 0)
        assertTrue(missing.observe(1_000, null, 0))
        assertFalse(missing.completed(2_000, 0))
        val wrong = WakeCuePlaybackProof(2_000, 0, 5, true, 0)
        assertFalse(wrong.observe(1_000, 6, 0))
        assertFalse(wrong.completed(2_000, 0))
    }

    @Test fun routeOrMicChangeInvalidatesAttemptEvenIfItReturns() {
        val proof = WakeCuePlaybackProof(2_000, 0, null, true, 3)
        assertTrue(proof.observe(400, 5, 3))
        assertFalse(proof.observe(800, 6, 3))
        assertFalse(proof.observe(1_500, 5, 3))
        assertFalse(proof.completed(2_000, 3))
        val mic = WakeCuePlaybackProof(2_000, 0, 5, true, 3)
        assertTrue(mic.observe(500, 5, 3))
        assertFalse(mic.completed(2_000, 4))
        assertFalse(mic.sameRouteEpoch(4))
    }

    @Test fun shortClipOrNoProgressNeverCountsAsSuccess() {
        val short = WakeCuePlaybackProof(300, 0, 5, true, 0)
        short.observe(250, 5, 0)
        assertFalse(short.completed(2_000, 0))
        val silent = WakeCuePlaybackProof(2_000, 0, 5, true, 0)
        silent.observe(0, 5, 0)
        assertFalse(silent.completed(2_000, 0))
    }

    @Test fun olderAndroidWithoutRouteApiStillRequiresProgressAndCompletionTiming() {
        val proof = WakeCuePlaybackProof(2_000, 0, null, false, 0)
        assertTrue(proof.observe(500, null, 0))
        assertTrue(proof.completed(2_000, 0))
    }
}
