package com.praveen.ridernotes.voice

/** UI guidance only: never creates or accepts a voice sample. */
internal object VoiceSignatureEnrollmentGuide {
    private val hints = listOf(
        "Say the word in your usual, clear speaking voice.",
        "Say it again a little slower, keeping your normal accent.",
        "Use a slightly quicker, natural pronunciation.",
        "Speak clearly and comfortably, a little more firmly.",
        "Use your everyday intonation for the final sample."
    )

    fun hint(accepted: Int): String = hints[accepted.coerceIn(0, hints.lastIndex)]

    /** Continue in catalog order, skipping completed drafts and wrapping once. */
    fun nextIncomplete(currentId: String, profile: VoiceSignatureProfile?): VoiceSignaturePhrase? {
        val phrases = VoiceSignatureCatalog.phrases
        val currentIndex = phrases.indexOfFirst { it.id == currentId }
        for (step in 1 until phrases.size) {
            val index = (currentIndex + step).mod(phrases.size)
            val phrase = phrases[index]
            if (profile?.draft?.get(phrase.id).orEmpty().size < VOICE_SIGNATURE_SAMPLES) return phrase
        }
        return null
    }
}
