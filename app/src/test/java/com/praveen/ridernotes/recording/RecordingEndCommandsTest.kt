package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceCommand
import org.junit.Assert.*
import org.junit.Test

class RecordingEndCommandsTest {
    @Test fun postWakeCommandsPreserveIntentAndRewindAmount() {
        val commands = mapOf(
            "Stop" to VoiceCommand.Stop,
            "End recording" to VoiceCommand.Stop,
            "Exit" to VoiceCommand.ExitHandsFree,
            "Pause" to VoiceCommand.Pause,
            "Bus" to VoiceCommand.Pause,
            "Bose" to VoiceCommand.Pause,
            "Boss" to VoiceCommand.Pause,
            "Browse" to VoiceCommand.Pause,
            "Puss" to VoiceCommand.Pause,
            "Play" to VoiceCommand.Play,
            "Resume playback" to VoiceCommand.Play,
            "Back 20" to VoiceCommand.Rewind(20),
            "Back twenty" to VoiceCommand.Rewind(20),
            "Rewind 60 seconds" to VoiceCommand.Rewind(60)
        )
        for ((words, expected) in commands) {
            assertEquals(words, expected, recordingEndCommandFromTranscript(words, 4L, 4L))
            assertNull(words, recordingEndCommandFromTranscript(words))
            assertNull(words, recordingEndCommandFromTranscript(words, null, 4L))
            assertNull(words, recordingEndCommandFromTranscript(words, 4L, null))
            assertNull(words, recordingEndCommandFromTranscript(words, 4L, 5L))
        }
    }

    @Test fun fullAddressCanFinishNoteWithAnyEndingCommand() {
        for (wake in listOf("Chit-Chat", "Tik-Tik", "Panda", "Ponda", "Pound", "Pan", "Hey")) {
            for (note in listOf("Notes", "Nodes", "Nuts", "Nots", "Note")) {
                assertEquals(VoiceCommand.Stop, recordingEndCommandFromTranscript("$wake $note End"))
                assertEquals(VoiceCommand.ExitHandsFree, recordingEndCommandFromTranscript("$wake $note Exit"))
                assertEquals(VoiceCommand.Play, recordingEndCommandFromTranscript("$wake $note Play"))
                assertEquals(VoiceCommand.Pause, recordingEndCommandFromTranscript("$wake $note Puss"))
                assertEquals(VoiceCommand.Rewind(30), recordingEndCommandFromTranscript("$wake $note Back thirty"))
            }
        }
    }

    @Test fun rejectsNewRecordingDictationAndIncompleteOrMalformedAmounts() {
        for (words in listOf(
            "Record", "Record a standalone note", "the end", "please pause", "play this later",
            "back twenty three", "back 20 and play", "rewind -20", "back 25", "back 20 30",
            "Panda Notes record", "Pan Notes record a standalone note", "Panda Notes back tomorrow",
            "stop recording tomorrow", "exit and play", "there is an exit", "Panda exit", "Scrib: decoding…", ""
        )) assertNull(words, recordingEndCommandFromTranscript(words, 4L, 4L))
    }

    @Test fun bareBackRequestsAnAmountWithoutEndingTheRecording() {
        assertFalse(isRecordingEndCommand(VoiceCommand.RequestRewindDuration))
        assertNull(recordingEndCommandFromTranscript("Back", 4L, 4L))
        assertEquals(VoiceCommand.RequestRewindDuration, recordingEndCommandFromTranscript(
            "Back", 4L, 4L, includeDurationRequests = true))
        assertEquals(VoiceCommand.RequestRewindDuration, recordingEndCommandFromTranscript(
            "Panda Back", includeDurationRequests = true))
        assertNull(recordingEndCommandFromTranscript("Back", 4L, 5L, includeDurationRequests = true))
    }

    @Test fun amountFallbackRequiresSameGenerationAndCannotTurnEightIntoPause() {
        for (text in listOf("20", "twenty", "twenty seconds", "Back 20", "Panda Back twenty")) {
            assertEquals(text, VoiceCommand.Rewind(20), recordingEndCommandFromTranscript(
                text, 7L, 7L, awaitingRewindDuration = true))
            assertNull(text, recordingEndCommandFromTranscript(text, 7L, 8L, awaitingRewindDuration = true))
            assertNull(text, recordingEndCommandFromTranscript(text, null, 7L, awaitingRewindDuration = true))
        }
        for (text in listOf("Stop", "End", "Panda Notes Stop")) {
            assertEquals(VoiceCommand.Stop, recordingEndCommandFromTranscript(
                text, 7L, 7L, awaitingRewindDuration = true))
        }
        for (text in listOf("Exit", "Panda Notes Exit", "Tik-Tik Nuts Exit")) {
            assertEquals(text, VoiceCommand.ExitHandsFree, recordingEndCommandFromTranscript(
                text, 7L, 7L, awaitingRewindDuration = true))
            assertNull(text, recordingEndCommandFromTranscript(text, 7L, 8L, awaitingRewindDuration = true))
            assertNull(text, recordingEndCommandFromTranscript(text, null, 7L, awaitingRewindDuration = true))
        }
        for (text in listOf("8", "eight", "wait", "weight", "way", "ate", "Back", "20 and pause", "25")) {
            assertNull(text, recordingEndCommandFromTranscript(text, 7L, 7L, awaitingRewindDuration = true))
        }
    }

    @Test fun standaloneBackEndsWithoutRequestingAnIrrelevantAmount() {
        assertEquals(VoiceCommand.Stop, recordingCommandForMediaContext(
            VoiceCommand.RequestRewindDuration, linkedMedia = false))
        assertEquals(VoiceCommand.RequestRewindDuration, recordingCommandForMediaContext(
            VoiceCommand.RequestRewindDuration, linkedMedia = true))
        for (command in listOf(VoiceCommand.Play, VoiceCommand.Pause, VoiceCommand.Stop, VoiceCommand.ExitHandsFree, VoiceCommand.Rewind(20))) {
            assertEquals(command, recordingCommandForMediaContext(command, linkedMedia = false))
            assertEquals(command, recordingCommandForMediaContext(command, linkedMedia = true))
        }
    }
}
