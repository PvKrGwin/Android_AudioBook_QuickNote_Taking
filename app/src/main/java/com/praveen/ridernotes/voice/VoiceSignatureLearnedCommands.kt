package com.praveen.ridernotes.voice

/**
 * Strict learned vocabulary plus an additive hybrid entry point. Defaults retain
 * priority; a learned alias must never silently remap a known default command.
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
        if (hasInsertedWord(text)) return WakeResolution(conflict = true)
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

    /** Defaults first, then confirmed engine-specific aliases. Empty IDs mean
     * no applicable enrollment: use the ordinary command without a voice gate. */
    fun resolveHybrid(profile: VoiceSignatureProfile?, engine: VoiceSignatureTextEngine,
                      words: String, directBack: Boolean, duration: Boolean): Resolution {
        val normal = when {
            directBack -> VoiceCommand.parseShortBack(words)
            duration -> VoiceCommand.parseRewindDuration(words)
            else -> VoiceCommand.parseAfterWake(words)
        }
        if (normal != null) {
            val group = VoiceSignatureCatalog.commandGroup(normal, duration)
            val exact = VoiceSignatureCatalog.find(words)
            val ids = if (exact != null && exact.group == group && commandFor(exact, directBack, duration) == normal) {
                setOf(exact.id).filter { profile?.saved?.get(it)?.size == VOICE_SIGNATURE_SAMPLES }.toSet()
            } else {
                VoiceSignatureCatalog.phrases.filter {
                    it.group == group && commandFor(it, directBack, duration) == normal &&
                        profile?.saved?.get(it.id)?.size == VOICE_SIGNATURE_SAMPLES
                }.map { it.id }.toSet()
            }
            return Resolution(normal, ids, group)
        }
        return profile?.let { resolve(it, engine, words, directBack, duration) } ?: Resolution(null)
    }

    data class WakeCandidate(val group: String, val phraseIds: Set<String>, val novel: Boolean)

    fun savedWakeIds(profile: VoiceSignatureProfile?, group: String): Set<String> =
        VoiceSignatureCatalog.phrases.filter {
            it.group == group && profile?.saved?.get(it.id)?.size == VOICE_SIGNATURE_SAMPLES
        }.map { it.id }.toSet()

    fun hasSavedWake(profile: VoiceSignatureProfile?): Boolean =
        VoiceWakeAddress.entries.any { savedWakeIds(profile, it.wakeKeyword).isNotEmpty() }

    /** A complete, literal name only. The extra transcript path must not
     * turn any alias, suffix, or sound-alike in conversation into a wake. */
    fun literalWake(words: String): VoiceWakeAddress? {
        val text = key(words) ?: return null
        return VoiceWakeAddress.entries.singleOrNull { key(it.displayName) == text }
    }

    // "Hey no notes" is only two edits from "Hey notes". Never erase extra
    // words by spelling similarity or a decoder-specific alias.
    private fun hasInsertedWord(text: String): Boolean {
        val tokens = text.split(' ')
        return tokens.size > 2 && tokens.last() in VoiceWakeAddress.noteVariants &&
            VoiceSignatureCatalog.wakeGroup(text) == null &&
            VoiceWakeAddress.entries.any { address -> address.spokenNames.any { name ->
                text.startsWith("$name ") && tokens.size > name.count { it == ' ' } + 2
            } }
    }

    /** Only bounded whole-phrase alternatives may reach speaker/spectral checks.
     * An arbitrary utterance from the same speaker must never be a wake word. */
    fun fallbackWake(profile: VoiceSignatureProfile, engine: VoiceSignatureTextEngine,
                     words: String): WakeCandidate? {
        val text = key(words) ?: return null
        if (text.split(' ').size !in 1..4) return null
        VoiceSignatureCatalog.wakeGroup(text)?.let { group ->
            val ids = savedWakeIds(profile, group)
            return if (ids.isEmpty()) null else WakeCandidate(group, ids, false)
        }
        val tokens = text.split(' ')
        val learned = resolveWake(profile, engine, text)
        if (learned.conflict) return null
        if (learned.group != null && learned.phraseIds.isNotEmpty())
            return WakeCandidate(learned.group, learned.phraseIds, true)
        // Conservative spelling proximity, not an acoustic model. Compare
        // the whole decoded phrase, not isolated words or arbitrary substrings.
        val compact = text.replace(" ", "")
        if (compact.length !in 6..24) return null
        val ranked = VoiceWakeAddress.entries.mapNotNull { address ->
            val ids = savedWakeIds(profile, address.wakeKeyword)
            if (ids.isEmpty()) return@mapNotNull null
            val distance = address.spokenNames.filter { name ->
                tokens.size <= name.count { it == ' ' } + 2
            }.minOfOrNull { name ->
                VoiceWakeAddress.noteVariants.minOf { suffix ->
                    editDistance(compact, "$name $suffix".replace(" ", ""))
                }
            } ?: return@mapNotNull null
            Triple(address.wakeKeyword, ids, distance)
        }.sortedBy { it.third }
        val best = ranked.firstOrNull() ?: return null
        if (best.third > 2 || ranked.getOrNull(1)?.third == best.third) return null
        return WakeCandidate(best.first, best.second, true)
    }

    private fun editDistance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val row = IntArray(b.length + 1)
            row[0] = i + 1
            for (j in b.indices) row[j + 1] = minOf(row[j] + 1, previous[j + 1] + 1,
                previous[j] + if (a[i] == b[j]) 0 else 1)
            previous = row
        }
        return previous[b.length]
    }
}
