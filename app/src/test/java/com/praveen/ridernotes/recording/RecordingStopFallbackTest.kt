package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStopFallbackTest {
    @Test fun requiresFullAddressedStopPhrase() {
        assertTrue(isHandsFreeStopTranscript("Rider Notes, Stop!"))
        assertTrue(isHandsFreeStopTranscript("Rider Notes stop recording"))
        assertFalse(isHandsFreeStopTranscript("Stop"))
        assertFalse(isHandsFreeStopTranscript("Please Rider Notes stop"))
        assertFalse(isHandsFreeStopTranscript("Rider Notes stop and then continue"))
        assertFalse(isHandsFreeStopTranscript("Scrib: decoding…"))
    }
}
