package com.praveen.ridernotes.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandTest {
    @Test
    fun recognizesAllCommandsAddressedToChitChatNotes() {
        val commands = listOf(
            "record" to VoiceCommand.Record,
            "record a standalone note" to VoiceCommand.RecordStandalone,
            "pause" to VoiceCommand.Pause,
            "play" to VoiceCommand.Play,
            "stop" to VoiceCommand.Stop,
            "rewind" to VoiceCommand.Rewind(10),
            "back" to VoiceCommand.Rewind(10)
        )
        for (prefix in listOf("Chit-Chat Notes", "chit chat notes", "CHITCHAT NOTES", "Chit-Chat Nodes", "chit chat nuts")) {
            for ((words, command) in commands) {
                assertEquals("$prefix $words", command, VoiceCommand.parse(" $prefix, $words! "))
            }
        }
        assertEquals(VoiceCommand.Record, VoiceCommand.parse("Chit-Chat Notes record a note"))
        assertEquals(VoiceCommand.Record, VoiceCommand.parse("Chit-Chat Notes record note"))
        assertEquals(VoiceCommand.RecordStandalone, VoiceCommand.parse("Chit-Chat Notes record a stand-alone note"))
        assertEquals(VoiceCommand.Pause, VoiceCommand.parse("Chit-Chat Notes pause playback"))
        assertEquals(VoiceCommand.Play, VoiceCommand.parse("Chit-Chat Notes resume"))
        assertEquals(VoiceCommand.Play, VoiceCommand.parse("Chit-Chat Notes resume playback"))
        assertEquals(VoiceCommand.Stop, VoiceCommand.parse("Chit-Chat Notes stop recording"))
    }

    @Test
    fun rewindDefaultsToTenAndAcceptsAmountsInTheSameUtterance() {
        assertEquals(VoiceCommand.Rewind(10), VoiceCommand.parse("Chit-Chat Notes rewind"))
        for (seconds in 10..60 step 10) {
            assertEquals(VoiceCommand.Rewind(seconds), VoiceCommand.parse("Chit-Chat Notes, rewind ${seconds}sec"))
        }
        assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parse("Chit-Chat Notes, rewind 20 sec"))
        assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parse("Chit Chat Notes, rewind twenty seconds"))
        assertEquals(VoiceCommand.Rewind(60), VoiceCommand.parse("Chitchat Notes rewind 60 seconds"))
        assertNull(VoiceCommand.parse("Chit-Chat Notes rewind 15 seconds"))
        assertNull(VoiceCommand.parse("Chit-Chat Notes rewind 70 seconds"))
        assertNull(VoiceCommand.parse("Chit-Chat Notes rewind 0 seconds"))
        assertNull(VoiceCommand.parse("Chit-Chat Notes 20 seconds"))
    }

    @Test
    fun recognizesJoinedSpacedHyphenatedAndNotePronunciationVariants() {
        for (name in listOf("Chit-Chat", "chit chat", "ChitChat", "CHIT‑CHAT")) {
            for (note in listOf("notes", "nodes", "nots", "nuts", "note")) {
                assertEquals(VoiceCommand.Record, VoiceCommand.parse("$name $note record"))
                assertEquals(VoiceCommand.Stop, VoiceCommand.parse("$name $note stop"))
            }
        }
    }

    @Test
    fun shortChitChatBackDefaultsToTenAndAcceptsEverySupportedAmount() {
        val amounts = listOf(
            10 to "ten", 20 to "twenty", 30 to "thirty",
            40 to "forty", 50 to "fifty", 60 to "sixty"
        )
        for (prefix in listOf("Chit-Chat", "chit chat", "CHITCHAT", "Chit‑Chat")) {
            assertEquals(VoiceCommand.Rewind(10), VoiceCommand.parse("$prefix Back"))
            assertEquals(VoiceCommand.Rewind(10), VoiceCommand.parseShortBack("$prefix Back"))
            for ((seconds, word) in amounts) {
                for (amount in listOf(seconds.toString(), word)) {
                    for (unit in listOf("", " seconds", " second", " sec", "s")) {
                        val phrase = " $prefix, Back $amount$unit! "
                        assertEquals(phrase, VoiceCommand.Rewind(seconds), VoiceCommand.parse(phrase))
                        assertEquals(phrase, VoiceCommand.Rewind(seconds), VoiceCommand.parseShortBack(phrase))
                        assertEquals(phrase, VoiceCommand.Rewind(seconds), VoiceCommand.parseAfterWake(phrase))
                    }
                }
            }
        }
    }

    @Test
    fun bareBackRequiresWakeAndFullAddressBackAndRewindStayCompatible() {
        for (command in listOf("Back", "Back 20", "Back twenty", "Back twenty seconds")) {
            val expected = VoiceCommand.Rewind(if (command == "Back") 10 else 20)
            assertNull(command, VoiceCommand.parse(command))
            assertNull(command, VoiceCommand.parseShortBack(command))
            assertEquals(command, expected, VoiceCommand.parseAfterWake(command))
            for (prefix in listOf("Chit-Chat Notes", "ChitChat Nodes", "Chit Chat Nuts")) {
                val phrase = "$prefix $command"
                assertEquals(phrase, expected, VoiceCommand.parse(phrase))
                assertEquals(phrase, expected, VoiceCommand.parseAfterWake(phrase))
                assertNull(phrase, VoiceCommand.parseShortBack(phrase))
            }
        }
        for (seconds in 10..60 step 10) {
            assertEquals(VoiceCommand.Rewind(seconds), VoiceCommand.parse("Chit-Chat Notes Rewind $seconds"))
            assertEquals(VoiceCommand.Rewind(seconds), VoiceCommand.parseAfterWake("Rewind $seconds"))
        }
    }

    @Test
    fun shortAddressDoesNotAuthorizeOtherCommands() {
        for (prefix in listOf("Chit-Chat", "ChitChat", "chit chat")) {
            for (command in listOf("", "Record", "Record a standalone note", "Pause", "Play", "Stop", "Stop recording", "Rewind", "Rewind 20")) {
                val phrase = "$prefix $command"
                assertNull(phrase, VoiceCommand.parse(phrase))
                assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
                assertNull(phrase, VoiceCommand.parseShortBack(phrase))
            }
        }
    }

    @Test
    fun malformedBackAmountsNeverFallBackToTenSeconds() {
        val malformed = listOf(
            "0", "15", "70", "120", "twenty five", "twenty-one", "twenty ten",
            "one hundred ten", "twenty point five", "20.5", "20 30", "-20", "+20", "−20",
            "minus twenty", "seconds", "20 minutes", "20 second seconds",
            "twenty seconds please", "20 and then stop", "twenty and continue"
        )
        for (amount in malformed) {
            val bare = "Back $amount"
            assertNull(bare, VoiceCommand.parseAfterWake(bare))
            for (prefix in listOf("Chit-Chat", "ChitChat", "Chit-Chat Notes")) {
                val phrase = "$prefix $bare"
                assertNull(phrase, VoiceCommand.parse(phrase))
                assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
                assertNull(phrase, VoiceCommand.parseShortBack(phrase))
            }
        }
    }

    @Test
    fun backShortcutRequiresItsWholeUtteranceAndWordBoundaries() {
        listOf(
            "Please Chit-Chat Back 20", "I said Chit-Chat Back", "Chit-Chat Back and stop",
            "Chit-Chat Back 20 then play", "Chit-Chat Background 20", "Chit-Chat Backward 20",
            "ChitChatBack 20", "Chit-Chat Back20", "Chit Back 20", "Chat Back 20",
            "Ganesha Back 20", "Rider Notes Back 20", "Hey Jarvis Back 20", "Notes Back 20",
            "Back 20 please", "go Back 20", "", "unrelated speech"
        ).forEach { phrase ->
            assertNull(phrase, VoiceCommand.parse(phrase))
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
            assertNull(phrase, VoiceCommand.parseShortBack(phrase))
        }
        assertNull(VoiceCommand.parseShortBack(null))
    }

    @Test
    fun acceptsBareOrAddressedCommandsOnlyInsideTheWakeWindow() {
        val commands = listOf(
            "Record" to VoiceCommand.Record,
            "Record a standalone note" to VoiceCommand.RecordStandalone,
            "Pause" to VoiceCommand.Pause,
            "Play" to VoiceCommand.Play,
            "Stop" to VoiceCommand.Stop,
            "Rewind 20 seconds" to VoiceCommand.Rewind(20),
            "Back 20" to VoiceCommand.Rewind(20)
        )
        for ((words, command) in commands) {
            assertNull(words, VoiceCommand.parse(words))
            assertEquals(command, VoiceCommand.parseAfterWake(words))
            for (prefix in listOf("Chit-Chat Notes", "chit chat notes", "chitchat notes")) {
                assertEquals(command, VoiceCommand.parseAfterWake("$prefix, $words"))
            }
        }
        listOf("Chit-Chat Notes", "Chit Chat Notes", "Chitchat Notes", "", "unrelated speech")
            .forEach { phrase -> assertNull(phrase, VoiceCommand.parseAfterWake(phrase)) }
        assertNull(VoiceCommand.parseAfterWake(null))
    }

    @Test
    fun rejectsPreviousWakeNamesInBothParsingModes() {
        for (prefix in listOf("Ganesha Notes", "Ganesh Nots", "Ganesha Nuts", "Rider Notes", "Hey Jarvis")) {
            for (command in listOf("record", "pause", "play", "stop", "rewind 20 seconds")) {
                val phrase = "$prefix $command"
                assertNull(phrase, VoiceCommand.parse(phrase))
                assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
            }
        }
    }

    @Test
    fun commandsRequireTheCompleteChitChatNotesPrefixAndNoUnrelatedSpeech() {
        listOf(
            "Pause", "Play", "Record", "Stop", "Rewind 20sec",
            "Record a note", "Stop Recording Notes", "Chit-Chat Notes",
            "Chit Chat stop", "Chit Notes stop", "Chat Notes stop", "Notes stop",
            "Chit Chat Notesbook stop", "ChitChatNotes stop",
            "Chit-Chat Notes don't record", "I need Chit-Chat Notes to record tomorrow",
            "Chit-Chat Notes record a note for two minutes", "Chit-Chat Notes please play",
            "Chit-Chat Notes stop and then continue", "Please Chit-Chat Notes stop"
        ).forEach { phrase -> assertNull(phrase, VoiceCommand.parse(phrase)) }
        assertNull(VoiceCommand.parse(null))
    }
}

