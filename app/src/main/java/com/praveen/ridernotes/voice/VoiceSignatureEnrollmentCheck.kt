package com.praveen.ridernotes.voice

import com.praveen.ridernotes.recording.isDecodedScribText

/** A decoder can confirm the requested words, but cannot waive acoustic checks. */
internal object VoiceSignatureEnrollmentCheck {
    enum class Result { WAITING, MATCH, MISMATCH, UNAVAILABLE }

    fun localMatches(phrase: VoiceSignaturePhrase, words: String): Boolean =
        VoiceSignatureCatalog.transcriptMatches(phrase, words)

    fun scribResult(phrase: VoiceSignaturePhrase, words: String): Result = when {
        words == "Scrib: decoding…" -> Result.WAITING
        !isDecodedScribText(words) -> Result.UNAVAILABLE
        VoiceSignatureCatalog.transcriptMatches(phrase, words) -> Result.MATCH
        else -> Result.MISMATCH
    }
}
