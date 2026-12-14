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
        for (label in listOf(null, "", "unknown", "exit", "stop", "top", "panda_back", "recording_exit_command_extra")) {
            assertNull(label, recordingKeyword(label))
        }
    }

    @Test fun nativeTopUsesTheExistingArmedStopGate() {
        val bareStop = recordingKeyword(VoiceWakeAddress.RECORDING_STOP_COMMAND_KEYWORD)!!
        for (words in listOf("TOP", "TOP RECORDING")) {
            val gate = RecordingStopCommandGate()
            assertNull(gate.match(bareStop, words, 100L))
            assertEquals(RecordingStopCommandGate.Phase.WAITING_WAKE, gate.phase)

            gate.match(Keyword.WAKE, "PANDA NODES", 200L)
            val cue = gate.afterAudio(false, 8_000, 700L) as RecordingStopCommandGate.Event.CueRequested
            assertNull(gate.match(bareStop, words, 800L))
            assertTrue(gate.finishCue(cue.generation, 1_000L, 80L))
            assertNull(gate.match(bareStop, words, 1_079L))
            assertEquals(RecordingStopCommandGate.Event.Stop(words), gate.match(bareStop, words, 1_080L))
            assertNull(gate.match(bareStop, words, 1_081L))
        }
    }

    @Test fun addressedTopWithNodesKeepsTheSameStopIntentAcrossWakeFamilies() {
        for (address in VoiceWakeAddress.entries) {
            val words = "${address.spokenNames.first()} nodes top"
            val gate = RecordingStopCommandGate()
            val addressedStop = recordingKeyword(address.stopKeyword)!!
            assertEquals(RecordingStopCommandGate.Event.Stop(words), gate.match(addressedStop, words, 100L))
            assertEquals(RecordingStopCommandGate.Phase.STOPPED, gate.phase)
            assertNull(gate.match(addressedStop, words, 101L))
        }
    }
}
