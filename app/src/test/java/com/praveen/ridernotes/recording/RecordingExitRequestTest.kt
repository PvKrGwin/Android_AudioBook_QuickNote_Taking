package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceCommand
import org.junit.Assert.*
import org.junit.Test

class RecordingExitRequestTest {
    private val lease = ControlLease("recording", ControlOwner.HANDS_FREE)
    private val replacement = ControlLease("next-recording", ControlOwner.HANDS_FREE)

    @Test fun admittedExitSurvivesAQueuedDeadlineClearingTheStopCommand() {
        val requests = RecordingExitRequest()
        requests.bind(lease)
        assertTrue(requests.request(lease)) // PCM accepts Exit before posting to main.
        // A recording timer starts stop/save first and clears its fallback command.
        assertEquals(VoiceCommand.ExitHandsFree, requests.commandFor(lease, fallback = null))
        assertEquals(VoiceCommand.ExitHandsFree, requests.commandFor(lease, VoiceCommand.Stop))
        assertEquals(VoiceCommand.ExitHandsFree, requests.commandFor(lease, VoiceCommand.Play))
    }

    @Test fun continuationExitUsesTheSameRecordingLatchThroughCompletion() {
        val requests = RecordingExitRequest()
        requests.bind(lease)
        val gate = RecordingStopCommandGate()
        val question = gate.requestContinuation(360_000L, 330_000L)!!
        assertTrue(gate.finishContinuationCue(question.generation, 336_000L, 80L))
        val answer = gate.acceptContinuationReply(RecordingContinuationReply.EXIT,
            "exit", question.generation, 350_000L)!!
        assertEquals(RecordingContinuationReply.EXIT, answer.reply)
        assertTrue(requests.request(lease))
        // Completion can ask more than once without consuming the accepted Exit.
        assertEquals(VoiceCommand.ExitHandsFree, requests.commandFor(lease, null))
        assertEquals(VoiceCommand.ExitHandsFree, requests.commandFor(lease, null))
    }

    @Test fun repeatedBindingOrRequestCannotEraseAnAcceptedExit() {
        val requests = RecordingExitRequest()
        requests.bind(lease)
        assertTrue(requests.request(lease))
        requests.bind(lease)
        assertTrue(requests.request(lease))
        assertEquals(VoiceCommand.ExitHandsFree, requests.commandFor(lease, null))
    }

    @Test fun replacementRecordingRejectsOldRequestsAndOldCleanup() {
        val requests = RecordingExitRequest()
        requests.bind(lease)
        assertTrue(requests.request(lease))
        requests.bind(replacement)
        assertFalse(requests.request(lease))
        assertFalse(requests.clear(lease))
        assertNull(requests.commandFor(replacement, null))
        assertEquals(VoiceCommand.Play, requests.commandFor(lease, VoiceCommand.Play))
        assertTrue(requests.request(replacement))
        assertFalse(requests.clear(lease))
        assertEquals(VoiceCommand.ExitHandsFree, requests.commandFor(replacement, null))
    }

    @Test fun clearingTheExactRecordingMakesLateCallbacksHarmless() {
        val requests = RecordingExitRequest()
        assertFalse(requests.request(lease))
        assertFalse(requests.clear(lease))
        requests.bind(lease)
        assertTrue(requests.request(lease))
        assertTrue(requests.clear(lease))
        assertFalse(requests.clear(lease))
        assertFalse(requests.request(lease))
        assertNull(requests.commandFor(lease, null))
        assertEquals(VoiceCommand.Rewind(20), requests.commandFor(lease, VoiceCommand.Rewind(20)))
    }

    @Test fun onlyTheBoundHandsFreeRecordingCanRequestExit() {
        val requests = RecordingExitRequest()
        for (owner in ControlOwner.entries.filter { it != ControlOwner.HANDS_FREE }) {
            val foreign = ControlLease("recording", owner)
            requests.bind(foreign)
            assertFalse(requests.request(foreign))
            assertFalse(requests.request(lease))
            assertEquals(VoiceCommand.Stop, requests.commandFor(foreign, VoiceCommand.Stop))
        }
        requests.bind(lease)
        assertTrue(requests.request(lease))
        assertNull(requests.commandFor(replacement, null))
    }
}
