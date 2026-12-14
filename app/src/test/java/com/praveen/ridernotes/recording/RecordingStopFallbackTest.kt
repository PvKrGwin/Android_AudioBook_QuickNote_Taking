package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStopFallbackTest {
    @Test fun requiresFullAddressedStopPhrase() {
        for (name in listOf("Chit-Chat", "chit chat", "CHITCHAT", "Chit‑Chat")) {
            for (note in listOf("notes", "nodes", "nots", "nuts", "note", "nudes")) {
                assertTrue("$name $note stop", isHandsFreeStopTranscript("$name $note, Stop!"))
                assertTrue("$name $note stop recording", isHandsFreeStopTranscript("$name $note stop recording"))
            }
        }
    }

    @Test fun ignoresBareStopsOldNamesAndLongerDictation() {
        listOf(
            "Stop", "stop recording", "End", "end recording", "Chit Chat stop", "Chit Notes stop", "Chat Notes stop",
            "Chit-Chat Notes", "Chit-Chat Notes play", "Chit-Chat Notes record",
            "Ganesha Notes stop", "Ganesha nuts stop", "Rider Notesbook stop", "Hey Jarvis stop",
            "Please Chit-Chat Notes stop", "Chit-Chat Notes stop and then continue",
            "I said Chit-Chat Notes stop", "Chit-Chat Notes stop recording tomorrow",
            "ChitChatNotes stop", "Scrib: decoding…", ""
        ).forEach { phrase -> assertFalse(phrase, isHandsFreeStopTranscript(phrase)) }
    }

    @Test fun addressedEndWorksForEveryCurrentWakeFamily() {
        for (name in listOf("Chit-Chat", "Tik-Tik", "Panda", "Ponda", "Pound", "Hey",
            "Rider", "Writer", "Write at", "Right at", "Right or", "Write or")) {
            for (note in listOf("notes", "nodes", "nuts", "nots", "note", "nudes")) {
                assertTrue("$name $note End", isHandsFreeStopTranscript("$name $note End"))
                assertTrue("$name $note End recording", isHandsFreeStopTranscript("$name $note End recording"))
            }
        }
    }

    @Test fun riderStopVariantsStillRequireFullAddressAndCannotConsumeRecordAliases() {
        for (name in listOf("Rider", "Writer", "Write at", "Right at", "Right or", "Write or")) {
            for (note in listOf("Notes", "Nodes", "Nuts", "Nots", "Note", "Nudes")) {
                assertTrue("$name $note Top", isHandsFreeStopTranscript("$name $note Top"))
                assertTrue("$name $note Stop", isHandsFreeStopTranscript("$name $note Stop"))
                assertFalse("$name $note Take Notes", isHandsFreeStopTranscript("$name $note Take Notes"))
                assertFalse("$name $note Stop and play", isHandsFreeStopTranscript("$name $note Stop and play"))
            }
            assertFalse("$name Stop", isHandsFreeStopTranscript("$name Stop"))
        }
    }

    @Test fun bareCommandMustHaveBeenCapturedInTheSameStillOpenWindow() {
        for (command in listOf("Stop", "Stop recording", "End", "End recording")) {
            assertTrue(command, isHandsFreeStopTranscript(command, 7L, 7L))
            assertFalse(command, isHandsFreeStopTranscript(command, null, 7L))
            assertFalse(command, isHandsFreeStopTranscript(command, 7L, null))
            assertFalse(command, isHandsFreeStopTranscript(command, 7L, 8L))
        }
        for (dictation in listOf("the end", "please stop", "end of note", "stop and continue", "Record", "Pause")) {
            assertFalse(dictation, isHandsFreeStopTranscript(dictation, 7L, 7L))
        }
    }
}

