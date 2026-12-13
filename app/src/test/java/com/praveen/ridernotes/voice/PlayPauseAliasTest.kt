package com.praveen.ridernotes.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayPauseAliasTest {
    @Test
    fun closePlayPronunciationsNeedAnAddressOrConfirmedWake() {
        for (alias in listOf("Play", "Clay", "Pray", "Prey")) {
            assertNull(alias, VoiceCommand.parse(alias))
            assertEquals(alias, VoiceCommand.Play, VoiceCommand.parseAfterWake(" $alias! "))
            for (name in listOf("Chit-Chat", "Tik-Tik", "Panda", "Ponda", "Pound", "Pan", "Hey")) {
                for (note in listOf("Notes", "Nodes", "Nuts", "Nots", "Note")) {
                    val phrase = "$name $note $alias"
                    assertEquals(phrase, VoiceCommand.Play, VoiceCommand.parse(phrase))
                    assertEquals(phrase, VoiceCommand.Play, VoiceCommand.parseAfterWake(phrase))
                }
                assertNull("$name $alias", VoiceCommand.parseAfterWake("$name $alias"))
            }
        }
    }

    @Test
    fun waitAndItsRequestedSoundsPauseOnlyAsWholeCommands() {
        for (alias in listOf("Wait", "Weight", "Way", "Eight", "Ate", "8")) {
            assertNull(alias, VoiceCommand.parse(alias))
            assertEquals(alias, VoiceCommand.Pause, VoiceCommand.parseAfterWake(alias))
            for (name in listOf("Chit-Chat", "Tik-Tik", "Panda", "Ponda", "Pound", "Pan", "Hey")) {
                val phrase = "$name Notes $alias"
                assertEquals(phrase, VoiceCommand.Pause, VoiceCommand.parse(phrase))
                assertEquals(phrase, VoiceCommand.Pause, VoiceCommand.parseAfterWake(phrase))
                assertNull("$name $alias", VoiceCommand.parseAfterWake("$name $alias"))
            }
        }
    }

    @Test
    fun aliasMatchingNeverExtractsACommandFromALongerUtterance() {
        for (phrase in listOf(
            "clay pot", "pray for me", "prey animal", "display", "replay", "plate", "plane",
            "wait for me", "weight training", "way back", "eight seconds", "ate lunch",
            "8 seconds", "Panda Notes Clay and pause", "Hey Notes Wait and play",
            "Tik-Tik Notes player", "Please Panda Notes Way"
        )) {
            assertNull(phrase, VoiceCommand.parse(phrase))
            assertNull(phrase, VoiceCommand.parseAfterWake(phrase))
        }
    }

    @Test
    fun waitAliasesAreNeverARewindAmountAndStopKeepsItsContextualIntent() {
        for (phrase in listOf("Wait", "Weight", "Way", "Eight", "Ate", "8", "8 seconds")) {
            assertNull(phrase, VoiceCommand.parseRewindDuration(phrase))
        }
        assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parseRewindDuration("Twenty"))
        assertNull(VoiceCommand.parseAfterWake("Twenty"))
        assertEquals(VoiceCommand.Stop, VoiceCommand.parseAfterWake("Stop"))
        assertEquals(VoiceCommand.Stop, VoiceCommand.parse("Panda Notes Stop"))
    }
}
