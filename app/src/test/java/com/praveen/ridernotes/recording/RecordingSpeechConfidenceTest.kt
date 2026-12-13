package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class RecordingSpeechConfidenceTest {
    @Test fun isolatedNeuralPeaksNeverEstablishSpeech() {
        val confidence = RecordingSpeechConfidence()
        repeat(100) {
            assertEquals(RecordingSpeechActivity.POSSIBLE_SPEECH, confidence.accept(0.99f, 512))
            assertEquals(RecordingSpeechActivity.NO_SPEECH, confidence.accept(0.10f, 512))
        }
    }

    @Test fun speechNeedsDurationAndKeepsShortSyllableGaps() {
        val confidence = RecordingSpeechConfidence()
        repeat(7) {
            assertEquals(RecordingSpeechActivity.POSSIBLE_SPEECH, confidence.accept(0.90f, 512))
        }
        assertEquals(RecordingSpeechActivity.SPEECH, confidence.accept(0.90f, 512))
        // Separate release threshold preserves softer syllables of established speech.
        assertEquals(RecordingSpeechActivity.SPEECH, confidence.accept(0.45f, 512))
        repeat(9) {
            assertEquals(RecordingSpeechActivity.SPEECH, confidence.accept(0.10f, 512))
        }
        assertEquals(RecordingSpeechActivity.NO_SPEECH, confidence.accept(0.10f, 512))
    }

    @Test fun cueBoundaryClearsOldOnsetAndSpeechHistory() {
        val confidence = RecordingSpeechConfidence()
        repeat(7) { confidence.accept(0.90f, 512) }
        confidence.reset()
        assertEquals(RecordingSpeechActivity.POSSIBLE_SPEECH, confidence.accept(0.90f, 512))
        repeat(7) { confidence.accept(0.90f, 512) }
        confidence.reset()
        assertEquals(RecordingSpeechActivity.NO_SPEECH, confidence.accept(0.10f, 512))
    }

    @Test fun invalidModelOutputIsUnavailableRatherThanSilence() {
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, -0.01f, 1.01f)) {
            val confidence = RecordingSpeechConfidence()
            repeat(8) { confidence.accept(0.90f, 512) }
            assertEquals(RecordingSpeechActivity.UNAVAILABLE, confidence.accept(invalid, 512))
            assertEquals(RecordingSpeechActivity.POSSIBLE_SPEECH, confidence.accept(0.90f, 512))
        }
        assertEquals(RecordingSpeechActivity.UNAVAILABLE, RecordingSpeechConfidence().accept(0.5f, 0))
    }
}
