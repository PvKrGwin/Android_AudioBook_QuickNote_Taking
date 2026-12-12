package com.praveen.ridernotes.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandTest {
    @Test
    fun recognizesCompleteRecordingAndPlaybackCommands() {
        assertEquals(VoiceCommand.RECORD, VoiceCommand.parse("Record a note."))
        assertEquals(VoiceCommand.RECORD_STANDALONE, VoiceCommand.parse("Record a stand-alone note"))
        assertEquals(VoiceCommand.PAUSE, VoiceCommand.parse("Pause playback"))
        assertEquals(VoiceCommand.RESUME, VoiceCommand.parse(" Resume "))
        assertEquals(VoiceCommand.REWIND, VoiceCommand.parse("REWIND 10 SECONDS"))
        assertEquals(VoiceCommand.REWIND, VoiceCommand.parse("Rewind ten seconds"))
    }

    @Test
    fun surroundingSpeechDoesNotStartAnUntimedRecording() {
        assertNull(VoiceCommand.parse("Don't record a note"))
        assertNull(VoiceCommand.parse("I need to record a note tomorrow"))
        assertNull(VoiceCommand.parse("Record a note for two minutes"))
        assertNull(VoiceCommand.parse("Stop Recording Notes"))
        assertNull(VoiceCommand.parse(null))
    }
}
