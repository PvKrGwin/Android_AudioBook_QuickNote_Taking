package com.praveen.ridernotes.voice

/**
 * Personalized recognition is a separate vocabulary. Only an enrolled exact
 * phrase or repeated, saved observations from THIS decoder may authorize it.
 * Generic phonetic aliases remain solely in the ordinary command parser.
 */
internal object VoiceSignatureLearnedCommands {
    data class Resolution(
        val command: VoiceCommand?,
        val phraseIds: Set<String>? = null,
        val group: String? = null,
        val conflict: Boolean = false
    )

    data class WakeResolution(
        val group: String? = null,
        val phraseIds: Set<String> = emptySet(),
        val conflict: Boolean = false
    )

    private val signed = Regex("(?:^|\\s)[+\\-−]\\s*\\d")

    private fun key(text: String?): String? {
        val raw = text ?: return null
        if (raw.length > 160 || signed.containsMatchIn(raw)) return null
        return VoiceSignatureCatalog.normalize(raw).takeIf { it.isNotBlank() && it.split(' ').size <= 12 }
    }

    /** Parse ONLY a curated enrollment label, never the incoming decoded alias. */
    private fun commandFor(phrase: VoiceSignaturePhrase, directBack: Boolean, duration: Boolean): VoiceCommand? =
        when {
            directBack -> VoiceCommand.parseShortBack(phrase.spoken)
            !duration && phrase.group.startsWith("amount_") -> null
            duration -> VoiceCommand.parseRewindDuration(phrase.spoken)
            else -> VoiceCommand.parseAfterWake(phrase.spoken)
        }

    private fun matches(profile: VoiceSignatureProfile, engine: VoiceSignatureTextEngine,
                        text: String, phrase: VoiceSignaturePhrase): Boolean {
        if (profile.saved[phrase.id]?.size != VOICE_SIGNATURE_SAMPLES) return false
        // A correctly decoded, enrolled phrase is not a generic phonetic alias.
        if (text == phrase.id) return true
        return profile.savedObservations[phrase.id]?.let { samples ->
            samples.size == VOICE_SIGNATURE_SAMPLES &&
                samples.count { key(it.text(engine)) == text } >= 2
        } == true
    }

    fun resolve(
        profile: VoiceSignatureProfile,
        engine: VoiceSignatureTextEngine,
        words: String,
        directBack: Boolean,
        duration: Boolean
    ): Resolution {
        val text = key(words) ?: return Resolution(null)
        val observed = VoiceSignatureCatalog.phrases.filter { phrase ->
            commandFor(phrase, directBack, duration) != null &&
                matches(profile, engine, text, phrase)
        }
        if (observed.isEmpty()) return Resolution(null)
        val commands = observed.mapNotNull { commandFor(it, directBack, duration) }.distinct()
        val known = VoiceSignatureCatalog.find(words)
        // Do not reinterpret a different literal command or a competing
        // learned meaning. Generic aliases (e.g. "clay") are not canonical
        // labels and cannot veto or authorize a confirmed personal mapping.
        if (commands.size != 1 ||
            (known != null && commandFor(known, directBack, duration) != commands.single())) {
            return Resolution(null, conflict = true)
        }
        val groups = observed.map { it.group }.distinct()
        if (groups.size != 1) return Resolution(null, conflict = true)
        return Resolution(commands.single(), observed.map { it.id }.toSet(), groups.single())
    }

    /** The native keyword detector proposes audio; its guessed label is not authority. */
    fun resolveWake(profile: VoiceSignatureProfile, engine: VoiceSignatureTextEngine,
                    words: String): WakeResolution {
        val text = key(words) ?: return WakeResolution()
        val observed = VoiceSignatureCatalog.phrases.filter {
            it.group.endsWith("_wake") && matches(profile, engine, text, it)
        }
        if (observed.isEmpty()) return WakeResolution()
        val groups = observed.map { it.group }.distinct()
        val known = VoiceSignatureCatalog.find(words)
        if (groups.size != 1 || (known != null && known.group != groups.single()))
            return WakeResolution(conflict = true)
        return WakeResolution(groups.single(), observed.map { it.id }.toSet())
    }
}
