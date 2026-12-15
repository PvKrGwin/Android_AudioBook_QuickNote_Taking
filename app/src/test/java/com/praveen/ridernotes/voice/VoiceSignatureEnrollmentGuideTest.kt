package com.praveen.ridernotes.voice

import org.junit.Assert.*
import org.junit.Test

class VoiceSignatureEnrollmentGuideTest {
    @Test fun nextWordSkipsCompletedDraftAndWraps() {
        val words = VoiceSignatureCatalog.phrases
        val complete = List(VOICE_SIGNATURE_SAMPLES) { floatArrayOf(1f, 0f) }
        val profile = VoiceSignatureProfile(draft = mapOf(words[1].id to complete))
        assertEquals(words[2], VoiceSignatureEnrollmentGuide.nextIncomplete(words[0].id, profile))
        assertEquals(words[0], VoiceSignatureEnrollmentGuide.nextIncomplete(words.last().id, profile))
    }

    @Test fun allCompletedDraftsHaveNoNextWord() {
        val words = VoiceSignatureCatalog.phrases
        val profile = VoiceSignatureProfile(draft = words.associate {
            it.id to List(VOICE_SIGNATURE_SAMPLES) { floatArrayOf(1f, 0f) }
        })
        assertNull(VoiceSignatureEnrollmentGuide.nextIncomplete(words.first().id, profile))
    }

    @Test fun guideSuppliesFiveDifferentNaturalVoiceHints() {
        assertEquals(VOICE_SIGNATURE_SAMPLES,
            (0 until VOICE_SIGNATURE_SAMPLES).map { VoiceSignatureEnrollmentGuide.hint(it) }.distinct().size)
    }
}
