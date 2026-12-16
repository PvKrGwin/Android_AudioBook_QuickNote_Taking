package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class PersonalWakeSpeechCandidateTest {
    private val frame = ShortArray(640) { 25 }
    @Test fun candidateNeedsSustainedSpeechAndEndpointAndRateLimit() {
        val gate = PersonalWakeSpeechCandidate()
        repeat(6) { assertNull(gate.accept(frame, frame.size, RecordingSpeechActivity.POSSIBLE_SPEECH, 1000)) }
        repeat(15) { assertNull(gate.accept(frame, frame.size, RecordingSpeechActivity.SPEECH, 1000)) }
        repeat(4) { assertNull(gate.accept(frame, frame.size, RecordingSpeechActivity.NO_SPEECH, 1000)) }
        val candidate = gate.accept(frame, frame.size, RecordingSpeechActivity.NO_SPEECH, 1000)
        assertNotNull(candidate)
        assertTrue(candidate!!.size in 3200..60000)
        gate.reset()
        repeat(20) { gate.accept(frame, frame.size, RecordingSpeechActivity.SPEECH, 2000) }
        repeat(5) { assertNull(gate.accept(frame, frame.size, RecordingSpeechActivity.NO_SPEECH, 2000)) }
    }

    @Test fun continuousConversationAndPossibleSpeechAloneDoNotTrigger() {
        val gate = PersonalWakeSpeechCandidate()
        repeat(100) { assertNull(gate.accept(frame, frame.size, RecordingSpeechActivity.SPEECH, 1000)) }
        repeat(6) { assertNull(gate.accept(frame, frame.size, RecordingSpeechActivity.NO_SPEECH, 1000)) }
        repeat(6) { assertNull(gate.accept(frame, frame.size, RecordingSpeechActivity.POSSIBLE_SPEECH, 6000)) }
        repeat(6) { assertNull(gate.accept(frame, frame.size, RecordingSpeechActivity.NO_SPEECH, 6000)) }
    }
}
