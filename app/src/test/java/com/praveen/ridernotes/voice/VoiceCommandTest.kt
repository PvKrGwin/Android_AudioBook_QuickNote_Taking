package com.praveen.ridernotes.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandTest {
    @Test
    fun recognizesShortCommandsAddressedToRiderNotes() {
        assertEquals(VoiceCommand.Record, VoiceCommand.parse("Rider Notes, Record."))
        assertEquals(VoiceCommand.RecordStandalone, VoiceCommand.parse("Rider Notes, record a stand-alone note"))
        assertEquals(VoiceCommand.Pause, VoiceCommand.parse("Rider Notes: Pause"))
        assertEquals(VoiceCommand.Play, VoiceCommand.parse(" RIDER NOTES PLAY "))
        assertEquals(VoiceCommand.Stop, VoiceCommand.parse("Rider Notes stop"))
    }

    @Test
    fun rewindDefaultsToTenAndAcceptsAmountsInTheSameUtterance() {
        assertEquals(VoiceCommand.Rewind(10), VoiceCommand.parse("Rider Notes rewind"))
        for (seconds in 10..60 step 10) {
            assertEquals(VoiceCommand.Rewind(seconds), VoiceCommand.parse("Rider Notes, rewind ${seconds}sec"))
        }
        assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parse("Rider Notes, rewind 20 sec"))
        assertEquals(VoiceCommand.Rewind(20), VoiceCommand.parse("Rider Notes, rewind twenty seconds"))
        assertEquals(VoiceCommand.Rewind(60), VoiceCommand.parse("Rider Notes rewind 60 seconds"))
        assertNull(VoiceCommand.parse("Rider Notes rewind 15 seconds"))
        assertNull(VoiceCommand.parse("Rider Notes rewind 70 seconds"))
        assertNull(VoiceCommand.parse("Rider Notes rewind 0 seconds"))
        assertNull(VoiceCommand.parse("Rider Notes 20 seconds"))
    }

    @Test
    fun commandsRequireTheCompleteRiderNotesPrefixAndNoUnrelatedSpeech() {
        listOf(
            "Pause", "Play", "Record", "Stop", "Rewind 20sec",
            "Record a note", "Stop Recording Notes", "Rider Notes",
            "Rider Notes don't record", "I need Rider Notes to record tomorrow",
            "Rider Notes record a note for two minutes", "Rider Notes please play"
        ).forEach { phrase -> assertNull(phrase, VoiceCommand.parse(phrase)) }
        assertNull(VoiceCommand.parse(null))
    }
}
