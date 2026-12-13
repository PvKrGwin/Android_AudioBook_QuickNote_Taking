package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStopFallbackGateTest {
    @Test fun nativeDetectorGetsFullGraceAfterTheVadBoundary() {
        val gate = RecordingStopFallbackGate<String>()
        assertTrue(gate.offer("bounded utterance", nowMs = 1000L))
        assertNull(gate.takeReady(nowMs = 1000L, primaryAvailable = true))
        assertNull(gate.takeReady(nowMs = 1599L, primaryAvailable = true))
        assertEquals("bounded utterance", gate.takeReady(nowMs = 1600L, primaryAvailable = true))
        assertNull(gate.takeReady(nowMs = 2000L, primaryAvailable = true))
    }

    @Test fun resumedSpeechDiscardsOldCandidateAndNextUtteranceGetsItsOwnGrace() {
        val gate = RecordingStopFallbackGate<String>()
        assertTrue(gate.offer("first utterance", nowMs = 1000L))
        gate.onSpeechResumed()
        assertNull(gate.takeReady(nowMs = 1600L, primaryAvailable = true))
        assertTrue(gate.offer("second utterance", nowMs = 2000L))
        assertNull(gate.takeReady(nowMs = 2599L, primaryAvailable = true))
        assertEquals("second utterance", gate.takeReady(nowMs = 2600L, primaryAvailable = true))
    }

    @Test fun unavailableNativeDetectorDoesNotDelayFallback() {
        val gate = RecordingStopFallbackGate<String>()
        assertTrue(gate.offer("utterance", nowMs = 1000L))
        assertEquals("utterance", gate.takeReady(nowMs = 1000L, primaryAvailable = false))
    }

    @Test fun nativeFailureDuringGraceReleasesTheSameCandidateImmediately() {
        val gate = RecordingStopFallbackGate<String>()
        assertTrue(gate.offer("utterance", nowMs = 1000L))
        assertNull(gate.takeReady(nowMs = 1200L, primaryAvailable = true))
        assertEquals("utterance", gate.takeReady(nowMs = 1200L, primaryAvailable = false))
    }

    @Test fun onlyOneCandidateCanBeQueuedOrSubmittedAtATime() {
        val gate = RecordingStopFallbackGate<String>()
        assertTrue(gate.offer("first", nowMs = 1000L))
        assertFalse(gate.offer("replacement", nowMs = 1100L))
        assertEquals("first", gate.takeReady(nowMs = 1600L, primaryAvailable = true))
        assertNull(gate.takeReady(nowMs = 5000L, primaryAvailable = false))
        assertFalse(gate.offer("while busy", nowMs = 5000L))
        gate.onProbeFinished()
        assertTrue(gate.offer("after completion", nowMs = 5000L))
        assertEquals("after completion", gate.takeReady(nowMs = 5000L, primaryAvailable = false))
    }

    @Test fun cooldownStartsAtActualSubmissionAndRejectedCandidatesAreNotRetained() {
        val gate = RecordingStopFallbackGate<String>()
        assertTrue(gate.offer("first", nowMs = 1000L))
        assertEquals("first", gate.takeReady(nowMs = 1600L, primaryAvailable = true))
        gate.onProbeFinished()
        assertFalse(gate.offer("too soon", nowMs = 4599L))
        assertNull(gate.takeReady(nowMs = 8000L, primaryAvailable = false))
        assertTrue(gate.offer("next", nowMs = 8000L))
        assertEquals("next", gate.takeReady(nowMs = 8000L, primaryAvailable = false))
    }

    @Test fun nativeSuccessOrRecordingCloseDiscardsTheQueuedCandidate() {
        val gate = RecordingStopFallbackGate<String>()
        assertTrue(gate.offer("queued", nowMs = 1000L))
        gate.close()
        assertNull(gate.takeReady(nowMs = 5000L, primaryAvailable = true))
        assertNull(gate.takeReady(nowMs = 5000L, primaryAvailable = false))
        assertFalse(gate.offer("after close", nowMs = 5000L))
    }

    @Test fun lateCompletionAfterCloseCannotReopenTheGate() {
        val gate = RecordingStopFallbackGate<String>()
        assertTrue(gate.offer("in flight", nowMs = 1000L))
        assertEquals("in flight", gate.takeReady(nowMs = 1000L, primaryAvailable = false))
        gate.close()
        gate.onProbeFinished()
        gate.onSpeechResumed()
        assertFalse(gate.offer("late", nowMs = 5000L))
        assertNull(gate.takeReady(nowMs = 5000L, primaryAvailable = false))
    }

    @Test fun timeoutResetDiscardsQueuedOrInFlightAudioAndItsCooldown() {
        for (inFlight in listOf(false, true)) {
            val gate = RecordingStopFallbackGate<String>()
            assertTrue(gate.offer("expired words", nowMs = 10_000L))
            if (inFlight) assertEquals("expired words", gate.takeReady(10_600L, primaryAvailable = true))
            gate.reset()
            assertNull(gate.takeReady(11_000L, primaryAvailable = false))
            // The new PCM history has a fresh origin; no previous cooldown or
            // in-flight marker may swallow the next accepted wake's command.
            assertTrue(gate.offer("new words", nowMs = 100L))
            assertEquals("new words", gate.takeReady(700L, primaryAvailable = true))
        }
    }

    @Test fun timeoutResetCannotReopenAClosedRecorder() {
        val gate = RecordingStopFallbackGate<String>()
        gate.close()
        gate.reset()
        assertFalse(gate.offer("late words", nowMs = 100L))
    }
}
