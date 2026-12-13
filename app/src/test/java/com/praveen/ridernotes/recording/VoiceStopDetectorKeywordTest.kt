package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.RecordingStopCommandGate.Keyword
import com.praveen.ridernotes.voice.VoiceWakeAddress
import org.junit.Assert.*
import org.junit.Test

class VoiceStopDetectorKeywordTest {
    @Test fun nativeLabelsKeepWakeStopAndExitSeparate() {
        for (address in VoiceWakeAddress.entries) {
            assertEquals(Keyword.WAKE, recordingKeyword(address.wakeKeyword))
            assertEquals(Keyword.ADDRESSED_STOP, recordingKeyword(address.stopKeyword))
            assertEquals(Keyword.ADDRESSED_EXIT, recordingKeyword(address.exitKeyword))
        }
        assertEquals(Keyword.BARE_STOP, recordingKeyword(VoiceWakeAddress.RECORDING_STOP_COMMAND_KEYWORD))
        assertEquals(Keyword.BARE_EXIT, recordingKeyword(VoiceWakeAddress.RECORDING_EXIT_COMMAND_KEYWORD))
        assertEquals(Keyword.BARE_EXIT, recordingKeyword(" RECORDING_EXIT_COMMAND "))
    }

    @Test fun unknownAndUnrelatedLabelsCannotFallThroughToBareStop() {
        for (label in listOf(null, "", "unknown", "exit", "stop", "panda_back", "recording_exit_command_extra")) {
            assertNull(label, recordingKeyword(label))
        }
    }
}
