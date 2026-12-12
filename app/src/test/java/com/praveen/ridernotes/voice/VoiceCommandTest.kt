package com.praveen.ridernotes.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandTest {
    @Test
    fun recognizesShortCommandsAddressedToGaneshaNotes() {
        assertEquals(VoiceCommand.Record, VoiceCommand.parse("Ganesha Notes, Record."))
        assertEquals(VoiceCommand.RecordStandalone, VoiceCommand.parse("Ganesha Notes, record a stand-alone note"))
        assertEquals(VoiceCommand.Pause, VoiceCommand.parse("Ganesha Notes: Pause"))
        assertEquals(VoiceCommand.Play, VoiceCommand.parse(" GANESHA NOTES PLAY "))
        assertEquals(VoiceCommand.Stop, VoiceCommand.parse("Ganesha Notes stop"))
    }

    @Test
    fun rewindDefaultsToTenAndAcceptsAmountsInTheSameUtterance() {
        assertEquals(VoiceCommand.Rewind(10), VoiceCommand.parse("Ganesha Notes rewind"))
        for (seconds in 10..60 step 10) {
            assertEquals(VoiceCommand.Rewind(seconds), VoiceCommand.parse("Ganesha Notes, rewind ${seconds}sec"))
        }
        assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parse("Ganesha Notes, rewind 20 sec"))
        assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parse("Ganesha Notes, rewind twenty seconds"))
        assertEquals(VoiceCommand.Rewind(60), VoiceCommand.parse("Ganesha Notes rewind 60 seconds"))
        assertNull(VoiceCommand.parse("Ganesha Notes rewind 15 seconds"))
        assertNull(VoiceCommand.parse("Ganesha Notes rewind 70 seconds"))
        assertNull(VoiceCommand.parse("Ganesha Notes rewind 0 seconds"))
        assertNull(VoiceCommand.parse("Ganesha Notes 20 seconds"))
    }

    @Test
    fun recognizesPronunciationVariantsAndCommandsAfterWake() {
        assertEquals(VoiceCommand.Record, VoiceCommand.parse("Ganesha nots record"))
        assertEquals(VoiceCommand.Stop, VoiceCommand.parse("Ganesha nuts stop"))
        assertEquals(VoiceCommand.Play, VoiceCommand.parseAfterWake("Ganesha Notes Play"))
        assertEquals(VoiceCommand.Pause, VoiceCommand.parseAfterWake("Pause"))
        assertNull(VoiceCommand.parse("Rider Notes stop"))
        assertNull(VoiceCommand.parse("Hey Jarvis stop"))
        assertNull(VoiceCommand.parseAfterWake("Ganesha Notes"))
    }

    @Test
    fun commandsRequireTheCompleteGaneshaNotesPrefixAndNoUnrelatedSpeech() {
        listOf(
            "Pause", "Play", "Record", "Stop", "Rewind 20sec",
            "Record a note", "Stop Recording Notes", "Ganesha Notes",
            "Ganesha Notes don't record", "I need Ganesha Notes to record tomorrow",
            "Ganesha Notes record a note for two minutes", "Ganesha Notes please play"
        ).forEach { phrase -> assertNull(phrase, VoiceCommand.parse(phrase)) }
        assertNull(VoiceCommand.parse(null))
    }
}
