package com.praveen.ridernotes.voice

import org.junit.Assert.*
import org.junit.Test

class VoiceSignatureProfileTest {
    private val voice = floatArrayOf(1f, 0f, 0f)
    private val other = floatArrayOf(0f, 1f, 0f)
    private val play = VoiceSignatureCatalog.find("Play")!!
    private val pause = VoiceSignatureCatalog.find("Pause")!!

    private fun completed(phrase: VoiceSignaturePhrase = play): VoiceSignatureProfile {
        var profile = VoiceSignatureProfile()
        repeat(5) { profile = profile.withSample(phrase.id, voice) }
        return profile.saveCompleted()
    }

    @Test fun listKeepsAllWakeWordsAndEveryCommandAndDuration() {
        assertEquals(5, VoiceSignatureCatalog.phrases.count { it.group.endsWith("_wake") })
        listOf("Hey Notes", "Rider Notes", "Panda Notes", "Tik-Tik Notes", "Chit-Chat Notes",
            "Play", "Pause", "Resume", "End", "Stop", "Wait", "Take notes", "Exit",
            "Volume up", "Volume down", "Sound up", "Sound down", "Record a standalone note",
            "Back", "Rewind", "Ten", "Twenty", "Thirty", "Forty", "Fifty", "Sixty", "Yes", "No")
            .forEach { assertNotNull(it, VoiceSignatureCatalog.find(it)) }
        assertEquals("rewind_40", VoiceSignatureCatalog.find("Back 40 seconds")?.group)
        assertEquals(VoiceSignatureCatalog.phrases.size,
            VoiceSignatureCatalog.phrases.map { it.id }.distinct().size)
    }

    @Test fun refreshAllAndWordRetryNeverDeleteSavedTemplates() {
        var profile = completed()
        repeat(5) { profile = profile.withSample(pause.id, voice) }
        profile = profile.saveCompleted()
        val resetWord = profile.retry(play.id)
        assertEquals(0, resetWord.draft[play.id].orEmpty().size)
        assertEquals(5, resetWord.draft[pause.id]?.size)
        assertEquals(5, resetWord.saved[play.id]?.size)
        val refresh = resetWord.refreshAll()
        assertTrue(refresh.draft.isEmpty())
        assertEquals(2, refresh.saved.size)
        assertEquals(2, refresh.saveCompleted().saved.size)
    }

    @Test fun incompleteOrInvalidSamplesDoNotReplaceSavedProfile() {
        val profile = completed().retry(play.id).withSample(play.id, voice)
        val saved = profile.saveCompleted()
        assertEquals(5, saved.saved[play.id]?.size)
        assertEquals(1, saved.draft[play.id]?.size)
        assertTrue(runCatching { profile.withSample(play.id, other) }.isFailure)
        assertTrue(runCatching { profile.withSample(play.id, floatArrayOf(Float.NaN)) }.isFailure)
        assertTrue(runCatching { profile.withSample(play.id, FloatArray(3)) }.isFailure)
    }

    @Test fun scoreRejectsOtherVoiceMissingOrUntrainedPhrase() {
        val profile = completed()
        assertTrue(VoiceSignatureMatch.verify(profile, "play", "play", voice, 65).accepted)
        assertFalse(VoiceSignatureMatch.verify(profile, "play", "play", other, 65).accepted)
        assertFalse(VoiceSignatureMatch.verify(profile, "pause", "pause", voice, 65).accepted)
        assertFalse(VoiceSignatureMatch.verify(profile, "play", "resume", voice, 65).accepted)
        assertFalse(VoiceSignatureMatch.verify(profile, "play", "play", null, 65).accepted)
        assertTrue(VoiceSignatureMatch.verify(profile, "play", "clay", voice, 65).accepted)
    }

    @Test fun phraseEnrollmentChecksTextAndNumericAliases() {
        assertTrue(VoiceSignatureCatalog.transcriptMatches(play, "clay"))
        assertFalse(VoiceSignatureCatalog.transcriptMatches(play, "resume"))
        assertFalse(VoiceSignatureCatalog.transcriptMatches(play, "pause"))
        val amount = VoiceSignatureCatalog.find("Forty")!!
        assertTrue(VoiceSignatureCatalog.transcriptMatches(amount, "40"))
        assertFalse(VoiceSignatureCatalog.transcriptMatches(amount, "fourteen"))
        assertTrue(VoiceSignatureCatalog.transcriptMatches(VoiceSignatureCatalog.find("Rider Notes")!!, "radar nuts"))
    }

    @Test fun codecRetainsDraftAndSavedWithoutRawAudioAndRejectsBadData() {
        val profile = completed().retry(play.id).withSample(play.id, voice)
        val encoded = VoiceSignatureProfileCodec.encode(profile)
        val restored = VoiceSignatureProfileCodec.decode(encoded)
        assertEquals(5, restored.saved[play.id]?.size)
        assertEquals(1, restored.draft[play.id]?.size)
        assertArrayEquals(voice, restored.saved[play.id]!!.first(), 0.0001f)
        assertTrue(runCatching { VoiceSignatureProfileCodec.decode(encoded.copyOf(8)) }.isFailure)
        assertTrue(runCatching { VoiceSignatureProfileCodec.decode(encoded + byteArrayOf(1)) }.isFailure)
    }

    @Test fun invalidOrVeryShortAudioCannotEnroll() {
        assertNull(VoiceSignatureAudio.trimmed(FloatArray(16_000)))
        assertNull(VoiceSignatureAudio.trimmed(FloatArray(100) { .1f }))
        assertNull(VoiceSignatureAudio.trimmed(FloatArray(16_000) { 1f }))
        val pcm = FloatArray(16_000) { i -> if (i in 3200..12799) .1f else 0f }
        assertNotNull(VoiceSignatureAudio.trimmed(pcm))
    }
}
