package com.praveen.ridernotes.voice

/** Only confirmed, repeated, saved observations can become personal aliases. */
internal object VoiceSignatureLearnedCommands {
    data class Resolution(
        val command: VoiceCommand?,
        val phraseIds: Set<String>? = null,
        val group: String? = null,
        val conflict: Boolean = false
    )

    private val signed = Regex("(?:^|\\s)[+\\-−]\\s*\\d")

    private fun key(text: String?): String? {
        val raw = text ?: return null
        if (raw.length > 160 || signed.containsMatchIn(raw)) return null
        return VoiceSignatureCatalog.normalize(raw).takeIf { it.isNotBlank() && it.split(' ').size <= 12 }
    }

    private fun parse(text: String, duration: Boolean): VoiceCommand? =
        if (duration) VoiceCommand.parseRewindDuration(text) else VoiceCommand.parseAfterWake(text)

    fun resolve(
        profile: VoiceSignatureProfile,
        engine: VoiceSignatureTextEngine,
        words: String,
        directBack: Boolean,
        duration: Boolean,
        ordinary: VoiceCommand?
    ): Resolution {
        // The addressed inline shortcut and native wake spotter keep their
        // existing narrow grammar. No new ambient activation trigger.
        if (directBack) return Resolution(ordinary)
        val text = key(words) ?: return Resolution(ordinary)
        val observed = VoiceSignatureCatalog.phrases.filter { phrase ->
            (!phrase.group.startsWith("amount_") || duration) &&
            parse(phrase.spoken, duration) != null &&
            profile.saved[phrase.id]?.size == VOICE_SIGNATURE_SAMPLES &&
            profile.savedObservations[phrase.id]?.let { samples ->
                samples.size == VOICE_SIGNATURE_SAMPLES &&
                    samples.count { key(it.text(engine)) == text } >= 2
            } == true
        }
        if (observed.isEmpty()) return Resolution(ordinary)
        val commands = observed.mapNotNull { parse(it.spoken, duration) }.distinct()
        val known = VoiceSignatureCatalog.find(words)
        // Different built-in actions or competing learned meanings are not
        // silently overridden. The caller can try the other decoder or retry.
        if (commands.size != 1 || (ordinary != null && ordinary != commands.single()) ||
            (known != null && parse(known.spoken, duration) != commands.single())) {
            return Resolution(null, conflict = true)
        }
        val groups = observed.map { it.group }.distinct()
        if (groups.size != 1) return Resolution(null, conflict = true)
        return Resolution(commands.single(), observed.map { it.id }.toSet(), groups.single())
    }
}
