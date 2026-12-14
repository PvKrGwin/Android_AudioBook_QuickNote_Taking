package com.praveen.ridernotes.voice

import com.praveen.ridernotes.recording.RecordingContinuationReply
import com.praveen.ridernotes.recording.parseRecordingContinuationReply
import com.praveen.ridernotes.recording.recordingEndCommandFromTranscript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandTest {
    @Test
    fun everyWakeFamilySupportsTheSameAddressedCommandsAndNotesTolerances() {
        val commands = listOf(
            "record" to VoiceCommand.Record,
            "record a standalone note" to VoiceCommand.RecordStandalone,
            "pause" to VoiceCommand.Pause, "play" to VoiceCommand.Play,
            "sound up" to VoiceCommand.VolumeUp, "volume up" to VoiceCommand.VolumeUp,
            "sound down" to VoiceCommand.VolumeDown, "volume down" to VoiceCommand.VolumeDown,
            "stop" to VoiceCommand.Stop, "stop recording" to VoiceCommand.Stop,
            "top" to VoiceCommand.Stop, "top recording" to VoiceCommand.Stop,
            "end" to VoiceCommand.Stop, "end recording" to VoiceCommand.Stop,
            "exit" to VoiceCommand.ExitHandsFree,
            "bag" to VoiceCommand.RequestRewindDuration, "pack" to VoiceCommand.RequestRewindDuration,
            "bag forty" to VoiceCommand.Rewind(40), "pack thirsty" to VoiceCommand.Rewind(30),
            "back 20" to VoiceCommand.Rewind(20), "rewind forty seconds" to VoiceCommand.Rewind(40)
        )
        for (name in listOf("Chit-Chat", "ChitChat", "Tik-Tik", "TikTik", "Panda", "Ponda", "Pound", "Pan", "Hey",
            "Rider", "Writer", "Write at", "Right at", "Right or", "Write or", "Raider", "Ridar", "Radar", "Wider")) {
            for (note in listOf("Notes", "Nodes", "Nuts", "Nots", "Note", "Nudes")) {
                for ((words, command) in commands) {
                    val phrase = "$name $note, $words!"
                    assertEquals(phrase, command, VoiceCommand.parse(phrase))
                    assertEquals(phrase, command, VoiceCommand.parseAfterWake(phrase))
                }
            }
        }
    }

    @Test
    fun recordAlternativesSupportEveryRequestedVerbAndNotesVariantAfterWake() {
        val verbs = listOf("Take", "Talk", "Cake", "Bake", "Make", "Wake", "Lake", "Rate")
        val notes = listOf("Notes", "Nodes", "Nuts", "Nots", "Note", "Nudes")
        for (verb in verbs) for (note in notes) {
            val words = "$verb $note"
            assertNull(words, VoiceCommand.parse(words))
            assertNull(words, VoiceCommand.parseShortBack(words))
            assertEquals(words, VoiceCommand.Record, VoiceCommand.parseAfterWake(" ${words.uppercase()}! "))
            assertNull(words, VoiceCommand.parseRewindDuration(words))
            // These aliases start the existing Record action; they never finish
            // or recursively start a note inside an active recording command window.
            assertNull(words, recordingEndCommandFromTranscript(words, 4L, 4L))
            assertNull(words, recordingEndCommandFromTranscript(words, 4L, 4L, awaitingRewindDuration = true))
            assertEquals(words, RecordingContinuationReply.UNCLEAR, parseRecordingContinuationReply(words))
            for (family in VoiceWakeAddress.entries) for (name in family.spokenNames) for (wakeNote in notes) {
                val addressed = "$name $wakeNote, $words!"
                assertEquals(addressed, VoiceCommand.Record, VoiceCommand.parse(addressed))
                assertEquals(addressed, VoiceCommand.Record, VoiceCommand.parseAfterWake(addressed))
                assertNull(addressed, VoiceCommand.parseRewindDuration(addressed))
                assertNull(addressed, recordingEndCommandFromTranscript(addressed, 4L, 4L))
                assertEquals(addressed, RecordingContinuationReply.UNCLEAR,
                    parseRecordingContinuationReply(addressed))
            }
        }
        for (verb in verbs) {
            assertNull(verb, VoiceCommand.parseAfterWake(verb))
            assertNull(verb, VoiceCommand.parse("Rider Notes $verb"))
        }
    }

    @Test
    fun riderShortFormsRemainBackOnlyAndNewRecordAliasesRequireWholeWords() {
        for (name in listOf("Rider", "Writer", "Write at", "Right at", "Right or", "Write or",
            "Raider", "Ridar", "Radar", "Wider")) {
            for (verb in listOf("Back", "Bag", "Pack")) {
                assertEquals(VoiceCommand.RequestRewindDuration, VoiceCommand.parseShortBack("$name $verb"))
                assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parse("$name $verb twenty"))
                assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parse("$name Nudes $verb twenty"))
            }
            for (command in listOf("Record", "Take Notes", "Wake Nudes", "Play", "Start", "Stop", "Top", "Exit")) {
                assertNull("$name $command", VoiceCommand.parseAfterWake("$name $command"))
            }
            assertNull(name, VoiceCommand.parseAfterWake("$name Nudes"))
        }
        for (words in listOf("take", "talk", "cake", "bake", "make", "wake", "lake", "rate",
            "taking notes", "talking notes", "cake notesbook", "bake noted", "make notebooks",
            "wake up", "lake note book", "rate notes ten", "take a note", "take standalone notes",
            "take notes and play", "talk nodes please", "do not make notes", "don't wake nudes",
            "I said take notes", "notes take", "takenotes", "make nudes tomorrow")) {
            assertNull(words, VoiceCommand.parseAfterWake(words))
            assertNull(words, VoiceCommand.parse("Rider Nudes $words"))
            assertNull(words, VoiceCommand.parseRewindDuration(words))
        }
        for (phrase in listOf("Riderly Notes Take Notes", "WriterNotes Record", "Write Notes Record",
            "Right Notes Record", "Write at Notesbook Record", "Please Rider Notes Take Notes",
            "I said Right or Nudes Record", "Rider NudesRecord", "Take Notes Rider Notes",
            "Raiders Notes Record", "WiderNotes Top", "Radar Notesbook Exit", "Please Ridar Notes Play")) {
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
            assertNull(phrase, VoiceCommand.parse(phrase))
        }
        assertEquals(VoiceCommand.Record, VoiceCommand.parseAfterWake("Record"))
        assertEquals(VoiceCommand.RecordStandalone, VoiceCommand.parseAfterWake("Record a standalone note"))
    }

    @Test
    fun volumeCommandsRequireAnAddressOrConfirmedWakeAndTheCompletePhrase() {
        val commands = mapOf(
            "Sound up" to VoiceCommand.VolumeUp,
            "Volume up" to VoiceCommand.VolumeUp,
            "Sound down" to VoiceCommand.VolumeDown,
            "Volume down" to VoiceCommand.VolumeDown
        )
        for ((words, expected) in commands) {
            assertNull(words, VoiceCommand.parse(words))
            assertNull(words, VoiceCommand.parseShortBack(words))
            assertEquals(words, expected, VoiceCommand.parseAfterWake(" $words! "))
            for (name in listOf("Chit-Chat", "ChitChat", "Tik-Tik", "TickTic", "Tic Tick", "Panda", "Ponda", "Pound", "Pan", "Hey")) {
                assertNull("$name $words", VoiceCommand.parseAfterWake("$name $words"))
                for (note in listOf("Notes", "Nodes", "Nuts", "Nots", "Note")) {
                    val phrase = "$name $note, $words!"
                    assertEquals(phrase, expected, VoiceCommand.parse(phrase))
                    assertEquals(phrase, expected, VoiceCommand.parseAfterWake(phrase))
                    assertNull(phrase, VoiceCommand.parseShortBack(phrase))
                }
            }
        }
    }

    @Test
    fun joinedPluralAndSongVolumeWordsPreserveDirectionAndWakeBoundaries() {
        val commands = mapOf(
            "soundup" to VoiceCommand.VolumeUp,
            "volumeup" to VoiceCommand.VolumeUp,
            "sounds up" to VoiceCommand.VolumeUp,
            "volumes up" to VoiceCommand.VolumeUp,
            "song up" to VoiceCommand.VolumeUp,
            "songs up" to VoiceCommand.VolumeUp,
            "sounddown" to VoiceCommand.VolumeDown,
            "volumedown" to VoiceCommand.VolumeDown,
            "sounds down" to VoiceCommand.VolumeDown,
            "volumes down" to VoiceCommand.VolumeDown,
            "song down" to VoiceCommand.VolumeDown,
            "songs down" to VoiceCommand.VolumeDown
        )
        for ((words, expected) in commands) {
            assertNull(words, VoiceCommand.parse(words))
            assertNull(words, VoiceCommand.parseShortBack(words))
            assertEquals(words, expected, VoiceCommand.parseAfterWake("  ${words.uppercase()}! "))
            assertNull(words, VoiceCommand.parseRewindDuration(words))
            for (name in listOf("Chit-Chat", "Tik-Tik", "Panda", "Ponda", "Pan", "Hey")) {
                assertNull("$name $words", VoiceCommand.parseAfterWake("$name $words"))
                for (note in listOf("Notes", "Nodes", "Nuts", "Nots", "Note")) {
                    val addressed = "$name $note, $words!"
                    assertEquals(addressed, expected, VoiceCommand.parse(addressed))
                    assertEquals(addressed, expected, VoiceCommand.parseAfterWake(addressed))
                    assertNull(addressed, VoiceCommand.parseShortBack(addressed))
                    assertNull(addressed, VoiceCommand.parseRewindDuration(addressed))
                }
            }
            for (extra in listOf("please $words", "do not $words", "don't $words", "$words please", "$words and play",
                "$words ten", "back $words", "I said $words")) {
                assertNull(extra, VoiceCommand.parseAfterWake(extra))
                assertNull(extra, VoiceCommand.parse("Panda Notes $extra"))
                assertNull(extra, VoiceCommand.parseRewindDuration(extra))
            }
        }
    }

    @Test
    fun volumeToleranceNeverGuessesDirectionsOrDistantWords() {
        for (phrase in listOf("sounds", "volumes", "song", "songs", "soundupdown", "volumedownup",
            "sounds upper", "volumes downstairs", "sound app", "volume dawn",
            "sand up", "some down", "volume town", "sound up down", "volume down up")) {
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
            assertNull(phrase, VoiceCommand.parse("Panda Notes $phrase"))
            assertNull(phrase, VoiceCommand.parseRewindDuration(phrase))
        }
    }

    @Test
    fun observedDownTranscriptsAreAcceptedOnlyWithinACompleteVolumePhrase() {
        for (down in listOf("don", "done", "den")) {
            assertNull(down, VoiceCommand.parseAfterWake(down))
            assertNull(down, VoiceCommand.parse("Panda Notes $down"))
            assertNull(down, VoiceCommand.parseRewindDuration(down))
            assertNull(down, VoiceCommand.parseAfterWake("Back $down"))
            for (noun in listOf("sound", "volume", "sounds", "volumes", "song", "songs")) {
                val words = "$noun $down"
                assertNull(words, VoiceCommand.parse(words))
                assertEquals(words, VoiceCommand.VolumeDown, VoiceCommand.parseAfterWake(" ${words.uppercase()}! "))
                assertNull(words, VoiceCommand.parseShortBack(words))
                assertNull(words, VoiceCommand.parseRewindDuration(words))
                assertEquals(words, VoiceCommand.VolumeDown,
                    recordingEndCommandFromTranscript(words, 4L, 4L))
                assertNull(words, recordingEndCommandFromTranscript(words, null, 4L))
                assertNull(words, recordingEndCommandFromTranscript(words, 4L, 5L))
                for (wake in listOf("Chit-Chat Nodes", "Tik-Tik Nuts", "Panda Notes", "Hey Notes")) {
                    val addressed = "$wake, $words!"
                    assertEquals(addressed, VoiceCommand.VolumeDown, VoiceCommand.parse(addressed))
                    assertEquals(addressed, VoiceCommand.VolumeDown, VoiceCommand.parseAfterWake(addressed))
                    assertNull(addressed, VoiceCommand.parseRewindDuration(addressed))
                    assertNull(addressed, VoiceCommand.parse("$wake Back $words"))
                }
                assertNull(words, VoiceCommand.parseAfterWake("Panda $words"))
                for (extra in listOf("do not $words", "don't $words", "$words and play",
                    "$words up", "$words down", "$words ten", "I said $words")) {
                    assertNull(extra, VoiceCommand.parseAfterWake(extra))
                    assertNull(extra, VoiceCommand.parse("Panda Notes $extra"))
                    assertNull(extra, VoiceCommand.parseRewindDuration(extra))
                }
            }
        }
        assertEquals(VoiceCommand.VolumeUp, VoiceCommand.parseAfterWake("Sound up"))
        assertEquals(VoiceCommand.VolumeUp, VoiceCommand.parse("Panda Notes Volume up"))
    }

    @Test
    fun incompleteOrUnsolicitedVolumeSpeechCannotTriggerACommand() {
        for (phrase in listOf(
            "up", "down", "sound", "volume", "increase", "decrease", "louder", "quieter",
            "turn volume up", "sound upper", "volume downstairs", "volume up ten",
            "volume down please", "please sound up", "sound down and play",
            "I said volume up", "Panda volume up", "Panda Notes turn volume up",
            "Panda Notes volume up and record", "Ganesha Notes sound down"
        )) {
            assertNull(phrase, VoiceCommand.parse(phrase))
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
            assertNull(phrase, VoiceCommand.parseRewindDuration(phrase))
        }
    }

    @Test
    fun pendingBackAmountNeverEscapesIntoVolumeControl() {
        for (command in listOf("Sound up", "Volume up", "Sound down", "Volume down")) {
            assertNull(command, VoiceCommand.parseRewindDuration(command))
            assertNull("Back $command", VoiceCommand.parseAfterWake("Back $command"))
            for (wake in listOf("Chit-Chat Nodes", "Tik-Tik Nuts", "Panda Notes", "Hey Notes")) {
                assertNull("$wake $command", VoiceCommand.parseRewindDuration("$wake $command"))
                assertNull("$wake Back $command", VoiceCommand.parse("$wake Back $command"))
            }
        }
        assertEquals(VoiceCommand.Rewind(30), VoiceCommand.parseRewindDuration("thirsty"))
        assertEquals(VoiceCommand.Rewind(40), VoiceCommand.parseRewindDuration("forest"))
        assertEquals(VoiceCommand.ExitHandsFree, VoiceCommand.parseRewindDuration("eggs it"))
    }

    @Test
    fun exitNeedsAnAddressOrConfirmedWakeAndNeverMatchesDictationFragments() {
        assertNull(VoiceCommand.parse("Exit"))
        assertEquals(VoiceCommand.ExitHandsFree, VoiceCommand.parseAfterWake(" EXIT! "))
        for (phrase in listOf(
            "exit recording", "exit now", "exit and play", "exited", "exciting",
            "there is an exit", "please exit", "Panda exit", "Panda Notes exiting",
            "Panda Notes exit and record", "I said Panda Notes exit", "Ganesha Notes exit"
        )) {
            assertNull(phrase, VoiceCommand.parse(phrase))
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
            assertNull(phrase, VoiceCommand.parseRewindDuration(phrase))
        }
    }

    @Test
    fun exitRemainsAvailableWhileWaitingForABackAmount() {
        for (phrase in listOf("Exit", "Chit-Chat Nodes Exit", "Tik-Tik Nuts Exit", "Panda Notes Exit", "Hey Notes Exit")) {
            assertEquals(phrase, VoiceCommand.ExitHandsFree, VoiceCommand.parseRewindDuration(phrase))
        }
        for (phrase in listOf("20 exit", "exit 20", "Back exit", "eight", "wait", "Play", "Pause", "Record")) {
            assertNull(phrase, VoiceCommand.parseRewindDuration(phrase))
        }
        assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parseRewindDuration("Twenty"))
        assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parseRewindDuration("Panda Back 20"))
    }

    @Test
    fun amountPronunciationAliasesRequireBackRewindOrAPendingNumberWindow() {
        val amounts = mapOf(
            20 to listOf("twenny", "twentie", "twen tee", "twen tea", "plenty", "twin tea", "twin tee"),
            30 to listOf("thirtee", "thurty", "thir tee", "thir tea", "thirsty", "dirty"),
            40 to listOf("fourty", "fortie", "four tea", "four tee", "for tea", "for tee", "forest", "forrest"),
            50 to listOf("fitty", "fiftie", "fiftee", "fif tea", "fif tee"),
            60 to listOf("sixtie", "sixtee", "six tea", "six tee")
        )
        val names = listOf("Chit-Chat", "ChitChat", "Tik-Tik", "TickTic", "Tic Tick", "Panda", "Ponda", "Pound", "Pan", "Hey")
        for ((seconds, aliases) in amounts) for (alias in aliases) {
            val expected = VoiceCommand.Rewind(seconds)
            for (unit in listOf("", " seconds", " second", " sec", "s")) {
                val amount = "$alias$unit"
                assertNull(amount, VoiceCommand.parse(amount))
                assertNull(amount, VoiceCommand.parseAfterWake(amount))
                assertEquals(amount, expected, VoiceCommand.parseRewindDuration(amount))
                for (verb in listOf("Back", "Bag", "Pack", "Rewind")) {
                    assertEquals("$verb $amount", expected, VoiceCommand.parseAfterWake("$verb $amount"))
                    assertEquals("$verb $amount", expected, VoiceCommand.parseRewindDuration("$verb $amount"))
                }
                for (name in names) {
                    assertEquals("$name Back $amount", expected, VoiceCommand.parse("$name Back $amount"))
                    for (note in listOf("Notes", "Nodes", "Nuts", "Nots", "Note")) {
                        assertEquals("$name $note Back $amount", expected, VoiceCommand.parse("$name $note Back $amount"))
                        assertEquals("$name $note Rewind $amount", expected, VoiceCommand.parse("$name $note Rewind $amount"))
                        assertNull("$name $note $amount", VoiceCommand.parse("$name $note $amount"))
                    }
                }
            }
        }
    }

    @Test
    fun amountAliasesNeverTurnTeenNumbersExtraWordsOrSignedAmountsIntoTens() {
        for (amount in listOf(
            "13", "thirteen", "thir teen", "14", "fourteen", "four teen", "for teen",
            "15", "fifteen", "fif teen", "16", "sixteen", "six teen",
            "thir tin", "fif tin", "six tin", "-20", "+30", "−40",
            "twenny five", "thir tea five", "four tea and play", "for tea tomorrow",
            "fif tea minutes", "six tea seconds please", "twenty 30", "six tee seconds seconds",
            "very thirsty", "the forest", "forest trail", "thirsty for tea",
            "plenty of time", "dirty road", "forest road", "forrest road"
        )) {
            assertNull(amount, VoiceCommand.parseRewindDuration(amount))
            for (verb in listOf("Back", "Bag", "Pack", "Rewind")) {
                assertNull("$verb $amount", VoiceCommand.parseAfterWake("$verb $amount"))
                assertNull("Panda Notes $verb $amount", VoiceCommand.parse("Panda Notes $verb $amount"))
            }
            assertNull("Panda Back $amount", VoiceCommand.parseShortBack("Panda Back $amount"))
        }
        for (seconds in 10..60 step 10) {
            assertEquals(VoiceCommand.Rewind(seconds), VoiceCommand.parseRewindDuration("$seconds"))
            assertEquals(VoiceCommand.Rewind(seconds), VoiceCommand.parseAfterWake("Back $seconds"))
        }
    }

    @Test
    fun exitPronunciationAliasesStayExactAndRequireWakeAuthorization() {
        val aliases = listOf("Ex it", "Eggs it", "Egg sit", "Eggsit", "Exsit", "Exist")
        for (alias in aliases) {
            assertNull(alias, VoiceCommand.parse(alias))
            assertNull(alias, VoiceCommand.parseShortBack(alias))
            assertEquals(alias, VoiceCommand.ExitHandsFree, VoiceCommand.parseAfterWake(alias))
            assertEquals(alias, VoiceCommand.ExitHandsFree, VoiceCommand.parseRewindDuration(alias))
            for (name in listOf("Chit-Chat", "ChitChat", "Tik-Tik", "TickTic", "Panda", "Ponda", "Pound", "Pan", "Hey")) {
                assertNull("$name $alias", VoiceCommand.parseAfterWake("$name $alias"))
                for (note in listOf("Notes", "Nodes", "Nuts", "Nots", "Note")) {
                    val phrase = "$name $note $alias"
                    assertEquals(phrase, VoiceCommand.ExitHandsFree, VoiceCommand.parse(phrase))
                    assertEquals(phrase, VoiceCommand.ExitHandsFree, VoiceCommand.parseRewindDuration(phrase))
                }
            }
        }
        for (phrase in listOf(
            "exists", "existing", "existence", "exited", "eggs", "it exists", "I exist",
            "eggs it tomorrow", "egg sit down", "ex it and play", "exist now",
            "Panda Notes eggs", "Panda Notes exist and record", "Ganesha Notes ex it"
        )) {
            assertNull(phrase, VoiceCommand.parse(phrase))
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
            assertNull(phrase, VoiceCommand.parseRewindDuration(phrase))
        }
    }

    @Test
    fun pausePronunciationAliasesRequireAWakeAndTheirWholeUtterance() {
        for (alias in listOf("Pause", "Bus", "Bose", "Boss", "Browse", "Puss")) {
            assertNull(alias, VoiceCommand.parse(alias))
            assertEquals(alias, VoiceCommand.Pause, VoiceCommand.parseAfterWake(" $alias! "))
            for (name in listOf("Chit-Chat", "Tik-Tik", "Panda", "Ponda", "Pound", "Pan", "Hey")) {
                for (note in listOf("Notes", "Nodes", "Nuts", "Nots", "Note")) {
                    val addressed = "$name $note $alias"
                    assertEquals(addressed, VoiceCommand.Pause, VoiceCommand.parse(addressed))
                    assertEquals(addressed, VoiceCommand.Pause, VoiceCommand.parseAfterWake(addressed))
                    assertNull("$addressed and play", VoiceCommand.parseAfterWake("$addressed and play"))
                }
                assertNull("$name $alias", VoiceCommand.parseAfterWake("$name $alias"))
            }
        }
        for (phrase in listOf("bus stop", "my boss", "browse the notes", "Panda Notes bus stop", "Panda Notes bossy")) {
            assertNull(phrase, VoiceCommand.parse(phrase))
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
        }
    }

    @Test
    fun endNeedsAFullAddressOrAnAlreadyConfirmedWake() {
        for (command in listOf("End", "End recording")) {
            assertNull(command, VoiceCommand.parse(command))
            assertEquals(command, VoiceCommand.Stop, VoiceCommand.parseAfterWake(command))
            for (name in listOf("Chit-Chat", "Tik-Tik", "Panda", "Ponda", "Pound", "Pan", "Hey")) {
                assertNull("$name $command", VoiceCommand.parseAfterWake("$name $command"))
                assertEquals(VoiceCommand.Stop, VoiceCommand.parse("$name Notes $command"))
            }
        }
        for (phrase in listOf("week end", "the end", "end and continue", "Panda Notes ending", "Hey Notes End and record")) {
            assertNull(phrase, VoiceCommand.parse(phrase))
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
        }
    }

    @Test
    fun playAndTopAliasesKeepIntentWithNotesOrNodesAndCurrentRecordingWindows() {
        val commands = mapOf(
            "Start" to VoiceCommand.Play,
            "Star" to VoiceCommand.Play,
            "Resume" to VoiceCommand.Play,
            "Presume" to VoiceCommand.Play,
            "Continue" to VoiceCommand.Play,
            "Top" to VoiceCommand.Stop,
            "Top recording" to VoiceCommand.Stop
        )
        for ((words, expected) in commands) {
            assertNull(words, VoiceCommand.parse(words))
            assertNull(words, VoiceCommand.parseShortBack(words))
            assertEquals(words, expected, VoiceCommand.parseAfterWake(" ${words.uppercase()}! "))
            assertNull(words, VoiceCommand.parseRewindDuration(words))
            assertEquals(words, expected, recordingEndCommandFromTranscript(words, 4L, 4L))
            assertNull(words, recordingEndCommandFromTranscript(words, null, 4L))
            assertNull(words, recordingEndCommandFromTranscript(words, 4L, 5L))
            // A recording's pending amount already permits Stop. Top keeps that
            // same cancellation meaning; Play aliases cannot escape the stage.
            assertEquals(words, expected.takeIf { it == VoiceCommand.Stop },
                recordingEndCommandFromTranscript(words, 4L, 4L, awaitingRewindDuration = true))
            for (name in listOf("Chit-Chat", "Tik-Tik", "Panda", "Ponda", "Pan", "Hey")) {
                assertNull("$name $words", VoiceCommand.parseAfterWake("$name $words"))
                for (note in listOf("Notes", "Nodes")) {
                    val addressed = "$name $note, $words!"
                    assertEquals(addressed, expected, VoiceCommand.parse(addressed))
                    assertEquals(addressed, expected, VoiceCommand.parseAfterWake(addressed))
                    assertEquals(addressed, expected, recordingEndCommandFromTranscript(addressed))
                    assertNull(addressed, VoiceCommand.parseShortBack(addressed))
                    assertNull(addressed, VoiceCommand.parseRewindDuration(addressed))
                }
            }
            for (extra in listOf("do not $words", "don't $words", "$words and pause", "$words tomorrow",
                "$words ten", "Back $words", "I said $words")) {
                assertNull(extra, VoiceCommand.parseAfterWake(extra))
                assertNull(extra, VoiceCommand.parse("Panda Nodes $extra"))
                assertNull(extra, VoiceCommand.parseRewindDuration(extra))
            }
        }
    }

    @Test
    fun playAndTopAliasesNeverMatchFragmentsOrStartARecording() {
        for (phrase in listOf("starter", "started", "restart", "starlight", "stars", "presumed",
            "continued", "continuing", "topping", "topper", "top up", "top twenty",
            "start recording", "start a note", "star note", "resume recording", "continue recording")) {
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
            assertNull(phrase, VoiceCommand.parse("Panda Nodes $phrase"))
            assertNull(phrase, VoiceCommand.parseRewindDuration(phrase))
            assertNull(phrase, recordingEndCommandFromTranscript(phrase, 4L, 4L))
        }
        assertEquals(VoiceCommand.Play, VoiceCommand.parseAfterWake("Resume playback"))
        assertEquals(VoiceCommand.Record, VoiceCommand.parseAfterWake("Record"))
        assertEquals(VoiceCommand.Stop, VoiceCommand.parseAfterWake("Stop"))
    }

    @Test
    fun tikTickAndTicSpellingsCanMixButNeverBecomeTikTok() {
        for (first in listOf("Tik", "Tick", "Tic")) for (second in listOf("Tik", "Tick", "Tic")) {
            for (name in listOf("$first $second", "$first-$second", "$first$second")) {
                for (note in listOf("notes", "nodes", "nuts", "nots", "note")) {
                    assertEquals("$name $note Stop", VoiceCommand.Stop, VoiceCommand.parse("$name $note Stop"))
                    assertEquals("$name $note Exit", VoiceCommand.ExitHandsFree, VoiceCommand.parse("$name $note Exit"))
                }
                for (verb in listOf("Back", "Bag", "Pack")) {
                    assertEquals(VoiceCommand.RequestRewindDuration, VoiceCommand.parseShortBack("$name $verb"))
                    assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parseShortBack("$name $verb twenty"))
                }
            }
        }
        for (name in listOf("Tik-Tok", "Tick Tock", "TikTok", "Tik", "Tick", "Tic", "Tic Tac")) {
            assertNull(name, VoiceCommand.parse("$name Notes Stop"))
            assertNull(name, VoiceCommand.parseAfterWake("$name Notes Record"))
            assertNull(name, VoiceCommand.parseShortBack("$name Back 20"))
        }
    }

    @Test
    fun allShortBackFamiliesRequireCompleteValidDurationsAndNeverAuthorizeBareStop() {
        for (name in listOf("Chit-Chat", "Tik-Tik", "TickTic", "Panda", "Ponda", "Pound", "Pan", "Hey")) {
            for (verb in listOf("Back", "Bag", "Pack")) {
                assertEquals(VoiceCommand.RequestRewindDuration, VoiceCommand.parseShortBack("$name $verb"))
                assertNull("$name $verb", VoiceCommand.parseRewindDuration("$name $verb"))
                for (seconds in 10..60 step 10) {
                    assertEquals(VoiceCommand.Rewind(seconds), VoiceCommand.parse("$name $verb $seconds"))
                }
                for ((amount, seconds) in mapOf("forty" to 40, "thirsty" to 30, "forest" to 40)) {
                    val phrase = "$name $verb $amount seconds"
                    assertEquals(phrase, VoiceCommand.Rewind(seconds), VoiceCommand.parseShortBack(phrase))
                    assertEquals(phrase, VoiceCommand.Rewind(seconds), VoiceCommand.parseRewindDuration(phrase))
                }
                for (suffix in listOf("15", "70", "-20", "+20", "twenty five", "20 and stop", "20 minutes", "seconds")) {
                    assertNull("$name $verb $suffix", VoiceCommand.parseShortBack("$name $verb $suffix"))
                    assertNull("$name Notes $verb $suffix", VoiceCommand.parse("$name Notes $verb $suffix"))
                }
            }
            for (command in listOf("Stop", "End", "Exit", "Record", "Play", "Pause", "Rewind 20")) {
                assertNull("$name $command", VoiceCommand.parse("$name $command"))
            }
            assertNull(VoiceCommand.parse("Please $name Notes Stop"))
            assertNull(VoiceCommand.parse("$name Notes Stop and continue"))
        }
        assertNull(VoiceCommand.parse("Stop"))
        assertEquals(VoiceCommand.Stop, VoiceCommand.parseAfterWake("Stop"))
    }

    @Test
    fun recognizesAllCommandsAddressedToChitChatNotes() {
        val commands = listOf(
            "record" to VoiceCommand.Record,
            "record a standalone note" to VoiceCommand.RecordStandalone,
            "pause" to VoiceCommand.Pause,
            "play" to VoiceCommand.Play,
            "stop" to VoiceCommand.Stop,
            "exit" to VoiceCommand.ExitHandsFree,
            "rewind" to VoiceCommand.RequestRewindDuration,
            "back" to VoiceCommand.RequestRewindDuration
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
    fun rewindRequestsAnAmountAndAcceptsAmountsInTheSameUtterance() {
        assertEquals(VoiceCommand.RequestRewindDuration, VoiceCommand.parse("Chit-Chat Notes rewind"))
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
    fun shortChitChatBackRequestsAnAmountAndAcceptsEverySupportedAmount() {
        val amounts = listOf(
            10 to "ten", 20 to "twenty", 30 to "thirty",
            40 to "forty", 50 to "fifty", 60 to "sixty"
        )
        for (prefix in listOf("Chit-Chat", "chit chat", "CHITCHAT", "Chit‑Chat")) {
            assertEquals(VoiceCommand.RequestRewindDuration, VoiceCommand.parse("$prefix Back"))
            assertEquals(VoiceCommand.RequestRewindDuration, VoiceCommand.parseShortBack("$prefix Back"))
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
    fun bareBackAliasesRequireWakeAndFullAddressBackAndRewindStayCompatible() {
        for (verb in listOf("Back", "Bag", "Pack")) for (suffix in listOf("", " 20", " twenty", " twenty seconds")) {
            val command = "$verb$suffix"
            val expected = if (suffix.isEmpty()) VoiceCommand.RequestRewindDuration else VoiceCommand.Rewind(20)
            assertNull(command, VoiceCommand.parse(command))
            assertNull(command, VoiceCommand.parseShortBack(command))
            assertEquals(command, expected, VoiceCommand.parseAfterWake(command))
            if (suffix.isEmpty()) assertNull(command, VoiceCommand.parseRewindDuration(command))
            else assertEquals(command, expected, VoiceCommand.parseRewindDuration(command))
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
            for (command in listOf("", "Record", "Record a standalone note", "Pause", "Play", "Stop", "Stop recording", "Exit", "Rewind", "Rewind 20")) {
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
        for (verb in listOf("Back", "Bag", "Pack")) for (amount in malformed) {
            val bare = "$verb $amount"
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
            "Ganesha Back 20", "Rider Notesbook Back 20", "Hey Jarvis Back 20", "Notes Back 20",
            "Back 20 please", "go Back 20", "", "unrelated speech"
        ).forEach { phrase ->
            assertNull(phrase, VoiceCommand.parse(phrase))
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
            assertNull(phrase, VoiceCommand.parseShortBack(phrase))
        }
        assertNull(VoiceCommand.parseShortBack(null))
    }

    @Test
    fun bagAndPackNeverMatchDictationFragmentsOtherWordsOrCombinedCommands() {
        for (words in listOf(
            "baggy 40", "baggage 40", "bagpipe 40", "bags 40", "package 40", "packed 40",
            "packing 40", "backpack 40", "bag40", "pack40", "bag of nuts", "pack my bag",
            "please bag 40", "pack forest road", "bag plenty of time", "pack dirty road",
            "bag 40 and pause", "pack thirsty then play", "bag volume up", "pack exit"
        )) for (prefix in listOf("", "Panda ", "Panda Notes ", "Pan Nuts ", "Tik-Tik ", "Hey Nodes ")) {
            val phrase = "$prefix$words"
            assertNull(phrase, VoiceCommand.parse(phrase))
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
            assertNull(phrase, VoiceCommand.parseShortBack(phrase))
            assertNull(phrase, VoiceCommand.parseRewindDuration(phrase))
        }
    }

    @Test
    fun acceptsBareOrAddressedCommandsOnlyInsideTheWakeWindow() {
        val commands = listOf(
            "Record" to VoiceCommand.Record,
            "Record a standalone note" to VoiceCommand.RecordStandalone,
            "Pause" to VoiceCommand.Pause,
            "Play" to VoiceCommand.Play,
            "Stop" to VoiceCommand.Stop,
            "Exit" to VoiceCommand.ExitHandsFree,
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
        for (prefix in listOf("Ganesha Notes", "Ganesh Nots", "Ganesha Nuts", "Rider Notesbook", "Hey Jarvis")) {
            for (command in listOf("record", "pause", "play", "stop", "exit", "rewind 20 seconds")) {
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

