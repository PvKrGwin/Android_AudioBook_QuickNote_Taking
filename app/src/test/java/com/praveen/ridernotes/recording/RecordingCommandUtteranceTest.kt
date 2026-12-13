package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class RecordingCommandUtteranceTest {
    @Test fun waitsForNumberAndCompleteQuietBoundaryInsteadOfExecutingBackPrefix() {
        val utterance = RecordingCommandUtterance()
        assertNull(utterance.accept(speech = false, count = 16_000))
        assertNull(utterance.accept(speech = true, count = 4_800)) // "back"
        assertNull(utterance.accept(speech = false, count = 4_800)) // short gap
        assertNull(utterance.accept(speech = true, count = 4_800)) // "twenty"
        assertNull(utterance.accept(speech = false, count = 7_999))
        assertEquals(RecordingCommandUtterance.Event.COMPLETE, utterance.accept(false, 1))
    }

    @Test fun longSpeechRejectsWholeUtteranceAndCannotExecuteItsTail() {
        val utterance = RecordingCommandUtterance()
        assertNull(utterance.accept(speech = true, count = 47_999))
        assertEquals(RecordingCommandUtterance.Event.TOO_LONG, utterance.accept(true, 1))
        assertFalse(utterance.acceptsDecoderAudio)
        assertNull(utterance.accept(speech = false, count = 4_000))
        assertNull(utterance.accept(speech = true, count = 4_000)) // tail happens to say "play"
        assertNull(utterance.accept(speech = false, count = 7_999))
        assertEquals(RecordingCommandUtterance.Event.RESET, utterance.accept(false, 1))
        assertTrue(utterance.acceptsDecoderAudio)
        assertNull(utterance.accept(speech = true, count = 4_000))
        assertEquals(RecordingCommandUtterance.Event.COMPLETE, utterance.accept(false, 8_000))
    }

    @Test fun cueOrNewGenerationResetDiscardsPriorPartialCommand() {
        val utterance = RecordingCommandUtterance()
        utterance.accept(speech = true, count = 4_000)
        utterance.reset()
        assertNull(utterance.accept(speech = false, count = 16_000))
        assertNull(utterance.accept(speech = true, count = 4_000))
        assertEquals(RecordingCommandUtterance.Event.COMPLETE, utterance.accept(false, 8_000))
    }
}
