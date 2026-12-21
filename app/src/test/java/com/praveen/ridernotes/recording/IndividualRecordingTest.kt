package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.WakeListeningPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class IndividualRecordingTest {
    private val first = ControlLease("individual", ControlOwner.HANDS_FREE)
    private val next = ControlLease("next", ControlOwner.HANDS_FREE)
    private val limit = HandsFreeRecordingLimit()
    private val silence = HandsFreeRecordingInactivity()
    private val quiet = RecordingSpeechActivity.NO_SPEECH

    @Test fun bothOptionsDefaultOffAndUnknownStoredRangesPassThrough() {
        val defaults = WakeListeningPreferences.Options()
        assertFalse(defaults.individualOnly)
        assertEquals(HandsFreeVoiceRange.ANY, defaults.effectiveVoiceRange)
        for (value in listOf(null, "", "unknown")) {
            assertEquals(HandsFreeVoiceRange.ANY, WakeListeningPreferences.storedVoiceRange(value))
        }
        for (range in HandsFreeVoiceRange.entries) {
            assertEquals(range, WakeListeningPreferences.storedVoiceRange(range.name))
        }
    }

    @Test fun personalVoiceBypassesPitchWithoutForgettingTheChoiceOrChangingNoteMode() {
        for (range in listOf(HandsFreeVoiceRange.LOWER, HandsFreeVoiceRange.HIGHER)) {
            val options = WakeListeningPreferences.Options(voiceRange = range, individualOnly = true)
            assertEquals(range, options.effectiveVoiceRange)
            val trained = options.copy(personalVoiceEnabled = true, savedWakesOnly = true)
            assertEquals(HandsFreeVoiceRange.ANY, trained.effectiveVoiceRange)
            assertTrue(trained.individualOnly)
            assertTrue(trained.requiresEnrolledWake)
            val untrained = trained.copy(personalVoiceEnabled = false)
            assertEquals(range, untrained.effectiveVoiceRange)
            assertFalse(untrained.requiresEnrolledWake)
            assertEquals(range, untrained.copy(individualOnly = false).effectiveVoiceRange)
        }
    }

    @Test fun fortySecondsFromMicStartIsFixedEvenOnRepeatedStartOrContinuation() {
        val deadline = checkNotNull(limit.onMicrophoneStarted(first, true, 2_800L, individualOnly = true))
        assertTrue(deadline.individualOnly)
        assertEquals(42_800L, deadline.expiresAtElapsedMs)
        assertSame(deadline, limit.onMicrophoneStarted(first, true, 10_000L))
        assertFalse(limit.claimWarning(deadline, 12_800L))
        assertNull(limit.continueAfterYes(deadline, first, 38_000L))
        assertEquals(1L, limit.remaining(deadline, first, true, false, 42_799L))
        assertFalse(limit.claimExpired(deadline, first, true, false, 42_799L))
        assertTrue(limit.claimExpired(deadline, first, true, false, 42_800L))
        assertFalse(limit.claimExpired(deadline, first, true, false, 42_801L))
    }

    @Test fun noSpeechOrFiveSecondsAfterLastWordSavesOnlyOnce() {
        silence.onMicrophoneStarted(first, 3_000L, individualOnly = true)
        silence.onMicrophoneStarted(first, 7_000L)
        assertFalse(silence.accept(first, 7_999L, quiet, true))
        assertTrue(silence.accept(first, 8_000L, quiet, true))
        assertFalse(silence.accept(first, 8_500L, quiet, true))

        silence.onMicrophoneStarted(next, 10_000L, individualOnly = true)
        assertFalse(silence.accept(next, 14_900L, RecordingSpeechActivity.SPEECH, true))
        assertFalse(silence.accept(next, 19_899L, quiet, true))
        assertTrue(silence.accept(next, 19_900L, quiet, true))
    }

    @Test fun silenceDuringACueCannotEndDictationOrExtendTheHardCap() {
        val deadline = checkNotNull(limit.onMicrophoneStarted(first, true, 0L, individualOnly = true))
        silence.onMicrophoneStarted(first, 0L, individualOnly = true)
        assertFalse(silence.accept(first, 5_000L, quiet, false))
        assertFalse(silence.accept(first, 36_000L, quiet, true))
        assertFalse(silence.accept(first, 40_000L, quiet, true))
        assertTrue(limit.claimExpired(deadline, first, true, false, 40_000L))
    }

    @Test fun failedSpeechDetectionStillLeavesTheFortySecondStop() {
        val deadline = checkNotNull(limit.onMicrophoneStarted(first, true, 0L, individualOnly = true))
        silence.onMicrophoneStarted(first, 0L, individualOnly = true)
        assertFalse(silence.accept(first, 100L, RecordingSpeechActivity.UNAVAILABLE, true))
        assertFalse(silence.accept(first, 15_000L, quiet, true))
        assertTrue(limit.claimExpired(deadline, first, true, false, 40_000L))
    }

    @Test fun nextRegularNoteRejectsStaleCallbacksAndUsesNormalTimeouts() {
        val old = checkNotNull(limit.onMicrophoneStarted(first, true, 0L, individualOnly = true))
        silence.onMicrophoneStarted(first, 0L, individualOnly = true)
        limit.cancel()
        silence.cancel()
        val regular = checkNotNull(limit.onMicrophoneStarted(next, true, 30_000L))
        silence.onMicrophoneStarted(next, 30_000L)
        assertFalse(regular.individualOnly)
        assertFalse(limit.claimExpired(old, first, true, false, 40_000L))
        assertFalse(limit.claimExpired(old, next, true, false, 40_000L))
        assertNull(limit.remaining(old, first, true, false, 40_000L))
        assertFalse(silence.accept(first, 40_000L, quiet, true))
        assertFalse(silence.accept(next, 44_999L, quiet, true))
        assertTrue(silence.accept(next, 45_000L, quiet, true))
        assertEquals(390_000L, regular.expiresAtElapsedMs)
        assertTrue(limit.claimWarning(regular, 360_000L))
    }

    @Test fun recorderTrimsTheLastReadAndNeverWritesBeyondFortySeconds() {
        val budget = IndividualNoteSamples()
        assertEquals(0, budget.take(0))
        repeat(999) { assertEquals(640, budget.take(640)) }
        assertEquals(383, budget.take(383))
        assertEquals(257, budget.take(640))
        assertEquals(0, budget.take(640))
        assertEquals(0, budget.take(Int.MAX_VALUE))
        assertEquals(640_000, IndividualNoteSamples().take(Int.MAX_VALUE))
    }
}
