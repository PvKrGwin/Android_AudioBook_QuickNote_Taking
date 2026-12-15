package com.praveen.ridernotes.voice

import org.junit.Assert.*
import org.junit.Test

class VoiceSignatureKeywordAudioTest {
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
