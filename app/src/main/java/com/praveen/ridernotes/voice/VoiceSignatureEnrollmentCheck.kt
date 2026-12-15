package com.praveen.ridernotes.voice

import com.praveen.ridernotes.recording.isDecodedScribText

/** Legacy spelling comparison for diagnostics and regression tests; not an enrollment-admission gate. */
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
