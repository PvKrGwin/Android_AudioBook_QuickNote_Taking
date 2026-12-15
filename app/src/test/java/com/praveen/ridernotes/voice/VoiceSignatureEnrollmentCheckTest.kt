package com.praveen.ridernotes.voice

import org.junit.Assert.*
import org.junit.Test

class VoiceSignatureEnrollmentCheckTest {
    private val play = VoiceSignatureCatalog.find("Play")!!

    @Test fun matchingLocalWordsNeedNoFallback() {
        assertTrue(VoiceSignatureEnrollmentCheck.localMatches(play, "Play."))
        assertTrue(VoiceSignatureEnrollmentCheck.localMatches(play, "clay"))
    }

    @Test fun failedOrIncorrectLocalWordsRequireFallback() {
        assertFalse(VoiceSignatureEnrollmentCheck.localMatches(play, ""))
        assertFalse(VoiceSignatureEnrollmentCheck.localMatches(play, "Pause"))
        assertFalse(VoiceSignatureEnrollmentCheck.localMatches(play, "Resume"))
    }

    @Test fun scribCanRecoverTheExpectedPhraseWithoutRelaxingItsIdentity() {
        val check = VoiceSignatureEnrollmentCheck
        assertEquals(VoiceSignatureEnrollmentCheck.Result.MATCH, check.scribResult(play, "Play."))
        assertEquals(VoiceSignatureEnrollmentCheck.Result.MISMATCH, check.scribResult(play, "Resume"))
        assertEquals(VoiceSignatureEnrollmentCheck.Result.MISMATCH, check.scribResult(play, "Pause"))
        val forty = VoiceSignatureCatalog.find("Forty")!!
        assertEquals(VoiceSignatureEnrollmentCheck.Result.MATCH, check.scribResult(forty, "40."))
        assertEquals(VoiceSignatureEnrollmentCheck.Result.MISMATCH, check.scribResult(forty, "14."))
        val rider = VoiceSignatureCatalog.find("Rider Notes")!!
        assertEquals(VoiceSignatureEnrollmentCheck.Result.MATCH, check.scribResult(rider, "Rider notes"))
        assertEquals(VoiceSignatureEnrollmentCheck.Result.MISMATCH, check.scribResult(rider, "Hey notes"))
    }

    @Test fun progressErrorsAndUnavailableServiceAreNeverAcceptedAsWords() {
        val check = VoiceSignatureEnrollmentCheck
        assertEquals(VoiceSignatureEnrollmentCheck.Result.WAITING, check.scribResult(play, "Scrib: decoding…"))
        listOf("", "(No speech decoded)", "Scrib disconnected", "Scrib binding ended",
            "Scrib service unavailable", "Scrib timed out", "Scrib error: Play",
            "Scrib: model not ready", "Scrib busy with saved notes; try again later",
            "Enable Scrib transcription first", "Cannot connect to Scrib").forEach {
            assertEquals(it, VoiceSignatureEnrollmentCheck.Result.UNAVAILABLE, check.scribResult(play, it))
        }
    }
}
