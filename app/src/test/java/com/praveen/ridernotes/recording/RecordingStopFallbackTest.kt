package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStopFallbackTest {
    @Test fun requiresFullAddressedStopPhrase() {
        for (name in listOf("Chit-Chat", "chit chat", "CHITCHAT", "Chit‑Chat")) {
            for (note in listOf("notes", "nodes", "nots", "nuts", "note")) {
                assertTrue("$name $note stop", isHandsFreeStopTranscript("$name $note, Stop!"))
                assertTrue("$name $note stop recording", isHandsFreeStopTranscript("$name $note stop recording"))
            }
        }
    }

    @Test fun ignoresBareStopsOldNamesAndLongerDictation() {
        listOf(
            "Stop", "stop recording", "Chit Chat stop", "Chit Notes stop", "Chat Notes stop",
            "Chit-Chat Notes", "Chit-Chat Notes play", "Chit-Chat Notes record",
            "Ganesha Notes stop", "Ganesha nuts stop", "Rider Notes stop", "Hey Jarvis stop",
            "Please Chit-Chat Notes stop", "Chit-Chat Notes stop and then continue",
            "I said Chit-Chat Notes stop", "Chit-Chat Notes stop recording tomorrow",
            "ChitChatNotes stop", "Scrib: decoding…", ""
        ).forEach { phrase -> assertFalse(phrase, isHandsFreeStopTranscript(phrase)) }
    }
}

