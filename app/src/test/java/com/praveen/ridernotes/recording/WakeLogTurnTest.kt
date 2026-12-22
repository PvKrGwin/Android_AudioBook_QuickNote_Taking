package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeLogTurnTest {
    private val first = ControlLease("first", ControlOwner.HANDS_FREE)
    private val next = ControlLease("next", ControlOwner.HANDS_FREE)

    @Test fun noCommandAndLateCallbacksCannotBecomeTheNextEventsTranscript() {
        val turns = WakeLogTurn<WakeTrace>()
        val one = WakeTrace(10L)
        val two = WakeTrace(10_000L)
        assertNull(turns.start(first, one))
        one.transcript("wake_native", "hey notes", "accepted", 10L)
        assertTrue(checkNotNull(turns.take(first)).finish("no_command", null, 5_800L))
        assertNull(turns.start(next, two))
        one.transcript("command_scrib", "pause", "stale", 11_000L)
        assertNull(turns.take(first))
        assertSame(two, turns.event)
        assertEquals(1, one.transcripts.length())
        assertEquals(0, two.transcripts.length())
        assertTrue(checkNotNull(turns.take(next)).finish("command", "Record", 12_000L))
        assertNull(turns.take(next))
        assertEquals("no_command", one.outcome)
        assertEquals("Record", two.command)
    }

    @Test fun backAmountAndMissesShareOneWakeUntilSilentDefaultIsClaimed() {
        val turns = WakeLogTurn<WakeTrace>()
        val turn = HandsFreeCommandTurn()
        val log = WakeTrace(0L)
        checkNotNull(turn.begin(first, 0L))
        turns.start(first, log)
        turn.openAfterWake(first, 1_800L)
        assertTrue(turn.canContinueAfterMiss(first, 2_500L))
        turns.event?.transcript("command_local", "unclear", null, 2_500L)
        turns.event?.transcript("command_scrib", "back", "accepted", 2_700L)
        val prompt = checkNotNull(turn.prepareRewindDuration(first, 2_700L))
        val amount = turn.resume(prompt, 4_000L) as HandsFreeCommandTurn.Resume.Ready
        assertSame(log, turns.event)
        assertEquals(2, log.transcripts.length())
        val result = checkNotNull(turn.takeSilentRewind(first, amount.deadlineMs))
        assertTrue(checkNotNull(turns.take(first)).finish("command", result.toString(), amount.deadlineMs))
        assertNull(turns.take(null))
        assertEquals(10, result.seconds.toInt())
        assertFalse(turn.suspend(first))
    }

    @Test fun replacementOrCaptureShutdownReturnsAnyUnfinishedEventOnce() {
        val turns = WakeLogTurn<Any>()
        val one = Any()
        val two = Any()
        turns.start(first, one)
        assertSame(one, turns.start(next, two))
        assertNull(turns.take(first))
        assertSame(two, turns.take(null))
        assertNull(turns.take(null))
    }

    @Test fun wakeCueProofExcludesDeviceName() {
        val proof = "Wake acknowledgement completed (1600 ms) · attempt 2"
        assertEquals(proof, wakeCueProof("$proof · My headset · Bluetooth communication audio"))
    }

    @Test fun workerClearsSelectedAudioOnDropDeliveryAndFailedCallback() {
        for (scenario in listOf("discard", "deliver", "failure")) {
            val pcm = floatArrayOf(0.5f, -0.5f)
            val sample = WakeEnhancementWorker.AcceptedSample(pcm, "hey notes", "accepted")
            var received = false
            val result = WakeEnhancementWorker.Pending(sample) {
                assertEquals(0.5f, pcm[0], 0f)
                received = true
                if (scenario == "failure") error("failed delivery")
            }
            val failure = runCatching {
                if (scenario == "discard") result.clear() else result.deliver()
            }.exceptionOrNull()
            assertEquals(scenario == "failure", failure is IllegalStateException)
            assertEquals(scenario != "discard", received)
            assertTrue(pcm.all { it == 0f })
        }
    }
}
