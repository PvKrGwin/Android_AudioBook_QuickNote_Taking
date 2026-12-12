package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStopFallbackTest {
    @Test fun requiresFullAddressedStopPhrase() {
        assertTrue(isHandsFreeStopTranscript("Ganesha Notes, Stop!"))
        assertTrue(isHandsFreeStopTranscript("Ganesha Notes stop recording"))
        assertFalse(isHandsFreeStopTranscript("Stop"))
        assertFalse(isHandsFreeStopTranscript("Rider Notes stop"))
        assertTrue(isHandsFreeStopTranscript("Ganesha nuts stop"))
        assertFalse(isHandsFreeStopTranscript("Please Ganesha Notes stop"))
        assertFalse(isHandsFreeStopTranscript("Ganesha Notes stop and then continue"))
        assertFalse(isHandsFreeStopTranscript("Scrib: decoding…"))
    }
}
