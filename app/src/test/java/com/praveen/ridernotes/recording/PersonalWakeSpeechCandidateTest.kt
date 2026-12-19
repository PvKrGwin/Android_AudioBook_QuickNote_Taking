package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class PersonalWakeSpeechCandidateTest {
    private val frame = ShortArray(640) { 25 }
    private val speech = RecordingSpeechActivity.SPEECH
    private val silence = RecordingSpeechActivity.NO_SPEECH

    @Test fun mismatchedSpeakerCannotBorrowTheWholeConversationOnRetry() {
        val gate = PersonalWakeSpeechCandidate()
        repeat(12) {
            gate.accept(frame, frame.size, speech, it * 40L, "hey_wake", rejectedSpeaker = it == 8)
        }
        assertNull(gate.finish(800))
        assertNull(gate.endpointWakeGroup)
        repeat(12) { gate.accept(frame, frame.size, speech, 900 + it * 40L, "hey_wake") }
        assertNotNull(gate.finish(1_600))
        assertEquals("hey_wake", gate.endpointWakeGroup)
    }

    private fun PersonalWakeSpeechCandidate.finish(now: Long, lastGroup: String? = null): FloatArray? {
        repeat(4) { assertNull(accept(frame, frame.size, silence, now)) }
        return accept(frame, frame.size, silence, now, nativeWakeGroup = lastGroup)
    }

    @Test fun nativeWakeIsBoundToOneCompleteUtteranceIncludingItsLastQuietFrame() {
        val gate = PersonalWakeSpeechCandidate()
        repeat(10) { gate.accept(frame, frame.size, silence, 0) }
        repeat(12) {
            gate.accept(frame, frame.size, speech, 500, if (it == 8) "hey_wake" else null)
            assertNull(gate.endpointWakeGroup)
        }
        assertEquals(22 * frame.size, gate.finish(1000)!!.size)
        assertEquals("hey_wake", gate.endpointWakeGroup)
        gate.accept(frame, frame.size, silence, 1100, "hey_wake")
        assertNull(gate.endpointWakeGroup)
        repeat(10) { gate.accept(frame, frame.size, speech, 1600) }
        assertNotNull(gate.finish(2000, "panda_wake"))
        assertEquals("panda_wake", gate.endpointWakeGroup)
        gate.reset()
        assertNull(gate.endpointWakeGroup)
    }

    @Test fun repeatedSameGroupIsUniqueButDifferentGroupsRejectTheClip() {
        val gate = PersonalWakeSpeechCandidate()
        repeat(8) { gate.accept(frame, frame.size, speech, 500, "hey_wake") }
        assertNull(gate.finish(1000, "panda_wake"))
        assertNull(gate.endpointWakeGroup)
        repeat(8) { gate.accept(frame, frame.size, speech, 1500, "hey_wake") }
        assertNotNull(gate.finish(2000, "hey_wake"))
        assertEquals("hey_wake", gate.endpointWakeGroup)
    }

    @Test fun onlyNativeAssistedClipsGetTheShorterCooldown() {
        val gate = PersonalWakeSpeechCandidate()
        fun phrase(now: Long, group: String?): FloatArray? {
            repeat(8) { gate.accept(frame, frame.size, speech, now, group) }
            return gate.finish(now)
        }
        assertNotNull(phrase(1000, null))
        assertNull(phrase(1999, "hey_wake"))
        assertNull(gate.endpointWakeGroup)
        assertNotNull(phrase(2000, "hey_wake"))
        assertEquals("hey_wake", gate.endpointWakeGroup)
        assertNull(phrase(4999, null))
        assertNull(gate.endpointWakeGroup)
        assertNotNull(phrase(5000, null))
        assertNull(gate.endpointWakeGroup)
    }

    @Test fun discardedSpeechCannotLabelTheNextUtterance() {
        fun checkDiscard(discard: (PersonalWakeSpeechCandidate) -> Unit) {
            val gate = PersonalWakeSpeechCandidate()
            gate.accept(frame, frame.size, RecordingSpeechActivity.POSSIBLE_SPEECH, 1000, "hey_wake")
            discard(gate)
            assertNull(gate.endpointWakeGroup)
            repeat(10) { gate.accept(frame, frame.size, speech, 1500) }
            assertNotNull(gate.finish(2000))
            assertNull(gate.endpointWakeGroup)
        }
        checkDiscard { assertNull(it.finish(1200)) }
        checkDiscard { it.reset() }
        checkDiscard { it.accept(frame, 0, speech, 1200) }
        checkDiscard { it.accept(frame, frame.size, RecordingSpeechActivity.UNAVAILABLE, 1200) }
        checkDiscard { gate ->
            repeat(100) { gate.accept(frame, frame.size, speech, 1200, "hey_wake") }
            assertNull(gate.finish(1300))
        }
    }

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
