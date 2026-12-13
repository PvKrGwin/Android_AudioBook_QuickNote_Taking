package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandCaptureDiagnosticsTest {
    @Test fun decodedWordsRemainVisibleEvenWhenTheyAreNotAValidCommand() {
        assertTrue(isDecodedScribText("Record"))
        assertTrue(isDecodedScribText("Panda Notes Back twenty"))
        assertTrue(isDecodedScribText("words that were not a command"))
        assertTrue(isDecodedScribText("Scrib is what I heard"))
    }

    @Test fun fallbackStatusCannotReplaceTheLastRecognizedWords() {
        for (text in listOf("", " ", "(No speech decoded)", "Scrib: decoding…", "Scrib timed out",
            "Scrib busy with saved notes; try again later", "Scrib error: model unavailable",
            "Enable Scrib transcription first", "Cannot connect to Scrib")) {
            assertFalse(text, isDecodedScribText(text))
        }
    }
}
