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
            "Sound up" to VoiceCommand.VolumeUp,
            "Volume up" to VoiceCommand.VolumeUp,
            "Sound down" to VoiceCommand.VolumeDown,
            "Volume down" to VoiceCommand.VolumeDown,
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
                assertEquals(VoiceCommand.VolumeUp, recordingEndCommandFromTranscript("$wake $note Sound up"))
                assertEquals(VoiceCommand.VolumeUp, recordingEndCommandFromTranscript("$wake $note Volume up"))
                assertEquals(VoiceCommand.VolumeDown, recordingEndCommandFromTranscript("$wake $note Sound down"))
                assertEquals(VoiceCommand.VolumeDown, recordingEndCommandFromTranscript("$wake $note Volume down"))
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
            "up", "down", "volume", "sound", "volume up ten", "sound down and play",
            "I said volume up", "Panda volume down", "Panda Notes sound up please",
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

    @Test fun bagAndPackKeepTheRequestedAmountAndRecordingWakeBoundary() {
        for (alias in listOf("Bag", "Pack")) {
            assertEquals(VoiceCommand.Rewind(40), recordingEndCommandFromTranscript("$alias forty", 7L, 7L))
            assertEquals(VoiceCommand.Rewind(40), recordingEndCommandFromTranscript("$alias forest seconds", 7L, 7L))
            assertNull(recordingEndCommandFromTranscript("$alias forty"))
            assertNull(recordingEndCommandFromTranscript("$alias forty", null, 7L))
            assertNull(recordingEndCommandFromTranscript("$alias forty", 7L, 8L))
            assertNull(recordingEndCommandFromTranscript(alias, 7L, 7L))
            assertEquals(VoiceCommand.RequestRewindDuration,
                recordingEndCommandFromTranscript(alias, 7L, 7L, includeDurationRequests = true))
            assertNull(recordingEndCommandFromTranscript(alias, 7L, 8L, includeDurationRequests = true))
            for (wake in listOf("Chit-Chat", "Tik-Tik", "Panda", "Ponda", "Pound", "Pan", "Hey")) {
                for (address in listOf(wake, "$wake Notes", "$wake Nodes", "$wake Nuts")) {
                    assertEquals(VoiceCommand.RequestRewindDuration,
                        recordingEndCommandFromTranscript("$address $alias", includeDurationRequests = true))
                    assertEquals(VoiceCommand.Rewind(40), recordingEndCommandFromTranscript("$address $alias 40"))
                    assertEquals(VoiceCommand.Rewind(40), recordingEndCommandFromTranscript(
                        "$address $alias forty", 7L, 7L, awaitingRewindDuration = true))
                    assertNull(recordingEndCommandFromTranscript(
                        "$address $alias forty", 7L, 8L, awaitingRewindDuration = true))
                }
            }
            assertEquals(VoiceCommand.Rewind(40), recordingEndCommandFromTranscript(
                "$alias 40 seconds", 7L, 7L, awaitingRewindDuration = true))
            assertNull(recordingEndCommandFromTranscript(alias, 7L, 7L, awaitingRewindDuration = true))
            assertNull(recordingEndCommandFromTranscript("$alias 40", 7L, 8L, awaitingRewindDuration = true))
            assertNull(recordingEndCommandFromTranscript("$alias 40", null, 7L, awaitingRewindDuration = true))
        }
        for (text in listOf("bag of nuts", "pack forty things", "backpack 40", "package 40", "Panda Notes bag 25")) {
            assertNull(text, recordingEndCommandFromTranscript(text, 7L, 7L, includeDurationRequests = true))
            assertNull(text, recordingEndCommandFromTranscript(text, 7L, 7L, awaitingRewindDuration = true))
        }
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
        for (command in listOf(VoiceCommand.Play, VoiceCommand.Pause, VoiceCommand.Stop,
            VoiceCommand.VolumeUp, VoiceCommand.VolumeDown, VoiceCommand.ExitHandsFree, VoiceCommand.Rewind(20))) {
            assertEquals(command, recordingCommandForMediaContext(command, linkedMedia = false))
            assertEquals(command, recordingCommandForMediaContext(command, linkedMedia = true))
        }
    }

    @Test fun volumeCommandsCannotAnswerAPendingBackAmount() {
        for (words in listOf("Sound up", "Volume up", "Sound down", "Volume down")) {
            for (text in listOf(words, "Panda Notes $words", "Tik-Tik Nuts $words")) {
                assertNull(text, recordingEndCommandFromTranscript(text, 7L, 7L, awaitingRewindDuration = true))
                assertNull(text, recordingEndCommandFromTranscript(text, 7L, 8L, awaitingRewindDuration = true))
                assertNull(text, recordingEndCommandFromTranscript(text, null, 7L, awaitingRewindDuration = true))
            }
        }
    }

    @Test fun spokenAmountAliasesStillRequireTheCurrentRecordingCommandGeneration() {
        for ((amount, seconds) in mapOf("twenny" to 20, "plenty" to 20, "twin tea" to 20,
            "thir tee" to 30, "thirsty" to 30, "dirty" to 30, "for tea" to 40,
            "forest" to 40, "forrest" to 40, "fitty" to 50, "six tea" to 60)) {
            val expected = VoiceCommand.Rewind(seconds)
            assertEquals(expected, recordingEndCommandFromTranscript("Back $amount", 7L, 7L))
            assertNull(recordingEndCommandFromTranscript("Back $amount"))
            assertNull(recordingEndCommandFromTranscript("Back $amount", 7L, 8L))
            assertEquals(expected, recordingEndCommandFromTranscript(amount, 7L, 7L, awaitingRewindDuration = true))
            assertNull(recordingEndCommandFromTranscript(amount, 7L, 8L, awaitingRewindDuration = true))
            assertNull(recordingEndCommandFromTranscript(amount, null, 7L, awaitingRewindDuration = true))
            assertNull(recordingEndCommandFromTranscript(amount, 7L, 7L))
            for (wake in listOf("Chit-Chat Notes", "Tik-Tik Nuts", "Panda Nodes", "Hey Notes")) {
                assertEquals(expected, recordingEndCommandFromTranscript("$wake Back $amount"))
                assertNull(recordingEndCommandFromTranscript("$wake Back $amount", 7L, 8L, awaitingRewindDuration = true))
            }
        }
        for (text in listOf("13", "four teen", "fifteen", "six teen", "for tea and play", "six tee tomorrow",
            "the forest", "very thirsty", "plenty of time", "dirty road", "forest road")) {
            assertNull(text, recordingEndCommandFromTranscript(text, 7L, 7L, awaitingRewindDuration = true))
            assertNull(text, recordingEndCommandFromTranscript("Back $text", 7L, 7L))
        }
    }

    @Test fun exitAliasesKeepExitIntentAndCannotUseAnOldRecordingWindow() {
        for (alias in listOf("ex it", "eggs it", "egg sit", "eggsit", "exsit", "exist")) {
            assertEquals(alias, VoiceCommand.ExitHandsFree, recordingEndCommandFromTranscript(alias, 7L, 7L))
            assertEquals(alias, VoiceCommand.ExitHandsFree, recordingEndCommandFromTranscript(alias, 7L, 7L, awaitingRewindDuration = true))
            assertNull(alias, recordingEndCommandFromTranscript(alias))
            assertNull(alias, recordingEndCommandFromTranscript(alias, 7L, 8L))
            assertNull(alias, recordingEndCommandFromTranscript(alias, 7L, 8L, awaitingRewindDuration = true))
            assertNull(alias, recordingEndCommandFromTranscript(alias, null, 7L, awaitingRewindDuration = true))
            for (wake in listOf("Chit-Chat Notes", "Tik-Tik Nuts", "Panda Nodes", "Hey Notes")) {
                assertEquals(VoiceCommand.ExitHandsFree, recordingEndCommandFromTranscript("$wake $alias"))
                assertNull(recordingEndCommandFromTranscript("$wake $alias", 7L, 8L, awaitingRewindDuration = true))
            }
        }
        for (text in listOf("exists", "I exist", "eggs it and play", "Panda Notes exist now")) {
            assertNull(text, recordingEndCommandFromTranscript(text, 7L, 7L))
            assertNull(text, recordingEndCommandFromTranscript(text, 7L, 7L, awaitingRewindDuration = true))
        }
    }
}
