package com.praveen.ridernotes.voice

import org.junit.Assert.*
import org.junit.Test

class VoiceSignatureKeywordAudioTest {
    @Test fun liveKeywordRejectsOldInRingSpeechAfterNativeClockReset() {
        val history = RecentVoiceSamples(64_000)
        history.append(FloatArray(48_000) { .2f })
        assertNull(liveKeywordAudio(history, floatArrayOf(.2f, .8f), false))
        assertNull(liveKeywordAudio(history, floatArrayOf(2.4f, Float.NaN), true))
        assertNull(liveKeywordAudio(history, floatArrayOf(2.4f, 3.2f), true))
        assertNotNull(liveKeywordAudio(history, floatArrayOf(2.2f, 2.75f), false))
    }

    @Test fun earlyVoiceCheckStopsAtTheTokenMarginEvenAsDialogueContinues() {
        val history = RecentVoiceSamples(64_000)
        history.append(FloatArray(24_000) { if (it in 6080 until 17_920) .15f else -.9f })
        val frozen = liveKeywordAudio(history, floatArrayOf(.5f, 1f), true)!!
        history.append(FloatArray(32_000) { -.9f })
        assertEquals(11_840, frozen.size)
        assertTrue(frozen.all { it == .15f })
    }

    @Test fun exactBoundedKeywordSliceExcludesUnrelatedHistory() {
        val history = RecentVoiceSamples(64_000)
        history.append(FloatArray(48_000) { it.toFloat() / 64_000f })
        val audio = voiceSignatureKeywordAudio(history, floatArrayOf(1f, 1.5f))!!
        assertEquals(16_000, audio.size)
        assertEquals(12_800f / 64_000f, audio.first(), .00001f)
    }

    @Test fun staleMissingFutureOrReversedTimestampsAreRejected() {
        val history = RecentVoiceSamples(64_000)
        history.append(FloatArray(96_000))
        assertNull(voiceSignatureKeywordAudio(history, floatArrayOf(.2f, .8f)))
        assertNull(voiceSignatureKeywordAudio(history, floatArrayOf()))
        assertNull(voiceSignatureKeywordAudio(history, floatArrayOf(Float.NaN)))
        assertNull(voiceSignatureKeywordAudio(history, floatArrayOf(5f, 4f)))
        assertNull(voiceSignatureKeywordAudio(history, floatArrayOf(5f, 7f)))
    }
}
