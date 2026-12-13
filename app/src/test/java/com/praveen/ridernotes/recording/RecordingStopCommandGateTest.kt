package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.RecordingStopCommandGate.Event
import com.praveen.ridernotes.recording.RecordingStopCommandGate.Keyword
import com.praveen.ridernotes.recording.RecordingStopCommandGate.Phase
import org.junit.Assert.*
import org.junit.Test

class RecordingStopCommandGateTest {
    @Test fun ordinaryDictationCannotStopWithoutWake() {
        val gate = RecordingStopCommandGate()
        assertNull(gate.match(Keyword.BARE_STOP, "STOP", 100L))
        assertNull(gate.match(Keyword.BARE_STOP, "END", 200L))
        assertEquals(Phase.WAITING_WAKE, gate.phase)
        assertEquals(Event.Stop("PANDA NOTES END"),
            gate.match(Keyword.ADDRESSED_STOP, "PANDA NOTES END", 300L))
    }

    @Test fun inlineStopWinsBeforeQueuedWakeCue() {
        val gate = RecordingStopCommandGate()
        assertTrue(gate.match(Keyword.WAKE, "PANDA NOTES", 100L) is Event.WakeDetected)
        assertNull(gate.afterAudio(speech = false, count = 7_360, nowMs = 560L))
        assertEquals(Event.Stop("STOP"), gate.match(Keyword.BARE_STOP, "STOP", 590L))
        assertNull(gate.afterAudio(speech = false, count = 640, nowMs = 600L))
        assertFalse(gate.isCurrentCue(gate.generation))
    }

    @Test fun cueAndAcousticTailCannotTriggerStop() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "HEY NOTES", 100L)
        val cue = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        assertTrue(gate.suppressesCueAudio(700L))
        assertNull(gate.bareCommandGeneration(700L))
        assertNull(gate.match(Keyword.BARE_STOP, "END", 700L))
        assertNull(gate.match(Keyword.ADDRESSED_STOP, "HEY NOTES END", 700L))
        assertTrue(gate.finishCue(cue.generation, nowMs = 900L, tailMs = 80L))
        assertNull(gate.bareCommandGeneration(979L))
        assertEquals(cue.generation, gate.bareCommandGeneration(980L))
        assertNull(gate.match(Keyword.BARE_STOP, "STOP", 979L))
        assertEquals(Event.Stop("END"), gate.match(Keyword.BARE_STOP, "END", 980L))
    }

    @Test fun timeoutReturnsToWakeAndRejectsLateCueCallbacks() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "TIK TIK NOTES", 100L)
        val cue = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        assertTrue(gate.finishCue(cue.generation, 900L, 80L))
        assertNull(gate.expire(15_979L))
        assertTrue(gate.expire(15_980L) is Event.Expired)
        assertFalse(gate.finishCue(cue.generation, 16_000L, 0L))
        assertNull(gate.bareCommandGeneration(16_000L))
        assertNull(gate.match(Keyword.BARE_STOP, "END", 16_000L))
        assertEquals(Phase.WAITING_WAKE, gate.phase)
    }

    @Test fun continuousSpeechCannotLeaveWakePendingForever() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "PONDA NUTS", 100L)
        assertNull(gate.afterAudio(true, 640, 2_099L))
        val cue = gate.afterAudio(true, 640, 2_100L) as Event.CueRequested
        assertNull(gate.expire(7_099L))
        assertTrue(gate.expire(7_100L) is Event.Expired)
        assertFalse(gate.finishCue(cue.generation, 7_101L, 0L))
    }

    @Test fun anotherWakeAndCloseInvalidateEarlierCueGeneration() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "POUND NOTES", 100L)
        val first = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        assertTrue(gate.finishCue(first.generation, 900L, 80L))
        val next = gate.match(Keyword.WAKE, "HEY NOTES", 1_000L) as Event.WakeDetected
        assertTrue(next.generation > first.generation)
        assertFalse(gate.finishCue(first.generation, 1_000L, 0L))
        val second = gate.afterAudio(false, 8_000, 1_500L) as Event.CueRequested
        gate.close()
        assertFalse(gate.finishCue(second.generation, 1_600L, 0L))
        assertNull(gate.match(Keyword.ADDRESSED_STOP, "HEY NOTES STOP", 1_600L))
        assertFalse(gate.acceptsAudio(1_600L))
    }
}
