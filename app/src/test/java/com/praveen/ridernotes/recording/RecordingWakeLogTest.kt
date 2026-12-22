package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.RecordingStopCommandGate.Keyword
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingWakeLogTest {
    @Test fun scribMissRequiresTheSameArmedCommandWindowAndExcludesContinuation() {
        val gate = RecordingStopCommandGate()
        fun accepts(at: Long, generation: Long = gate.generation) =
            RecordingWakeLog.acceptsScribMiss(gate, generation, at)
        assertFalse(accepts(100L))
        checkNotNull(gate.match(Keyword.WAKE, "Hey Notes", 200L))
        val first = gate.generation
        assertFalse(accepts(201L))
        checkNotNull(gate.afterAudio(false, 8_000, 700L))
        assertFalse(accepts(701L))
        assertTrue(gate.finishCue(first, 1_000L, 80L))
        assertFalse(accepts(1_079L))
        assertTrue(accepts(1_080L))
        assertFalse(accepts(5_080L))
        checkNotNull(gate.requestRewindDuration("Back", 1_200L))
        assertTrue(gate.finishCue(gate.generation, 1_700L, 80L))
        assertFalse(accepts(1_800L, first))
        assertTrue(accepts(1_800L))
        val continuation = RecordingStopCommandGate()
        checkNotNull(continuation.requestContinuation(10_000L, 100L))
        assertTrue(continuation.finishContinuationCue(continuation.generation, 1_000L, 80L))
        assertFalse(RecordingWakeLog.acceptsScribMiss(continuation, continuation.generation, 1_100L))
    }

    @Test fun labelsNeverContainFreeFormScribWords() {
        assertEquals("Hey Notes", RecordingWakeLog.addressedPhrase("Scrib: Hey Notes stop"))
        assertEquals("Rider Notes", RecordingWakeLog.addressedPhrase("WRITE AT NOTES, please STOP"))
        assertEquals("Addressed recording command", RecordingWakeLog.addressedPhrase("private dictation"))
    }

    @Test fun levelHistoryKeepsOnlyTheCurrentEventAndNeedsHalfASecondOfBackground() {
        val levels = RecordingWakeLevels()
        repeat(12) { levels.observe(0.001, 640) }
        repeat(50) { levels.observe(0.1, 640) }
        assertNull(levels.floorDbfs())
        assertNull(levels.noiseWindowMs)
        levels.reset()
        repeat(13) {
            levels.observe(0.001, 160)
            levels.observe(0.001, 480)
        }
        repeat(50) { levels.observe(0.1, 640) }
        assertEquals(520, checkNotNull(levels.noiseWindowMs))
        assertEquals(-60.0, checkNotNull(levels.floorDbfs()), 0.0001)
        assertEquals(-20.0, checkNotNull(levels.peakDbfs()), 0.0001)
        levels.reset()
        assertNull(levels.floorDbfs())
        assertNull(levels.peakDbfs())
        assertEquals(0, levels.windowMs)
    }

    @Test fun ambientEstimateExcludesRecentSpeechAndDropsOldLevelsAfterWraparound() {
        val levels = RecordingWakeLevels()
        repeat(101) { levels.observe(0.0, 640) }
        repeat(37) { levels.observe(0.01, 640) }
        repeat(50) { levels.observe(0.001, 640) }
        assertEquals(3_480, levels.windowMs)
        assertEquals(1_480, checkNotNull(levels.noiseWindowMs))
        assertEquals(-40.0, checkNotNull(levels.floorDbfs()), 0.0001)
    }
}
