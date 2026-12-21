package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.RecentVoiceSamples
import com.praveen.ridernotes.voice.keywordEvidenceAudio
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingPitchTest {
    private fun tone(hz: Int) = ShortArray(6_400) { i ->
        (8_000 * sin(2 * PI * hz * i / 16_000)).toInt().toShort()
    }

    @Test fun ignoredRecordingCommandLeavesPcmIntactAndNextCommandStartsFresh() {
        val filter = RecordingCommandPitch(HandsFreeVoiceRange.LOWER)
        val guidance = tone(240)
        val saved = guidance.copyOf()
        filter.append(guidance, guidance.size, speech = true)
        filter.append(ShortArray(8_000), 8_000, speech = false)
        assertFalse(filter.acceptsCommand())
        assertArrayEquals(saved, guidance)
        val command = tone(110)
        filter.append(command, command.size, speech = true)
        assertTrue(filter.acceptsCommand())
        // An accepted clip also leaves no voiced evidence for the next one.
        filter.append(guidance, guidance.size, speech = true)
        assertFalse(filter.acceptsCommand())
    }

    @Test fun resettingTheWindowDropsOldEvidenceAndDisabledFilterNeverRejects() {
        val filter = RecordingCommandPitch(HandsFreeVoiceRange.HIGHER)
        val low = tone(110)
        filter.append(low, low.size, speech = true)
        filter.clear()
        assertTrue(filter.acceptsCommand())
        filter.append(low, low.size, speech = true)
        assertFalse(filter.acceptsCommand())
        val off = RecordingCommandPitch(HandsFreeVoiceRange.ANY)
        off.append(low, low.size, speech = true)
        assertTrue(off.acceptsCommand())
        assertNull(off.detail)
    }

    @Test fun missingTokenTimesAllowOnlyRecentPitchEvidenceAndNeverPersonalVoiceEvidence() {
        val history = RecentVoiceSamples(64_000)
        val speech = tone(240)
        history.append(FloatArray(40_000) { -0.5f })
        history.append(FloatArray(20_000) { speech[it % speech.size] / 32768f })
        assertNull(keywordEvidenceAudio(history, floatArrayOf(), earlyWake = false, pitchFallback = false))
        val clip = checkNotNull(keywordEvidenceAudio(history, floatArrayOf(), earlyWake = false, pitchFallback = true))
        assertEquals(20_000, clip.size)
        assertFalse(RecordingCommandPitch(HandsFreeVoiceRange.LOWER).accepts(clip))
        assertTrue(RecordingCommandPitch(HandsFreeVoiceRange.HIGHER).accepts(clip))
    }

    @Test fun pitchPreferenceUsesMatchedAudioWhenTokenTimesAreAvailable() {
        val history = RecentVoiceSamples(64_000)
        history.append(FloatArray(32_000) { (it % 7) / 7f })
        val tokens = floatArrayOf(1.5f, 1.8f)
        val original = checkNotNull(keywordEvidenceAudio(history, tokens, earlyWake = false, pitchFallback = false))
        val filtered = checkNotNull(keywordEvidenceAudio(history, tokens, earlyWake = false, pitchFallback = true))
        assertArrayEquals(original, filtered, 0f)
        assertTrue(filtered.size < 20_000)
    }
}
