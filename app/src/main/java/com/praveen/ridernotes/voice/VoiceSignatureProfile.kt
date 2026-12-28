package com.praveen.ridernotes.voice

import java.util.Locale
import kotlin.math.sqrt

internal enum class VoiceSignatureRoute(val displayName: String) {
    PHONE("Phone microphone"), HEADSET("Bluetooth earphone microphone")
}

internal data class VoiceSignaturePhrase(val spoken: String, val group: String) {
    val id: String get() = VoiceSignatureCatalog.normalize(spoken)
    val isWake: Boolean get() = VoiceWakeAddress.isWakeKeyword(group)

    fun collectsWakeTiming(route: VoiceSignatureRoute, testing: Boolean): Boolean =
        route == VoiceSignatureRoute.PHONE && !testing && isWake
}

/**
 * Each intended spoken form has its own enrollment row. ASR misrecognitions
 * (e.g. "clay" for Play) remain aliases in the existing command parser, not
 * additional words that the user is asked to pronounce.
 */
internal object VoiceSignatureCatalog {
    private val numbers = linkedMapOf(10 to "ten", 20 to "twenty", 30 to "thirty",
        40 to "forty", 50 to "fifty", 60 to "sixty")
    private val separators = Regex("[\\p{P}\\s]+")
    private val numberPatterns = numbers.map { (n, word) -> Regex("\\b$n\\b") to word }

    fun normalize(text: String): String {
        var normalized = text.lowercase(Locale.ROOT).replace(separators, " ").trim()
        if (normalized.none { it in '0'..'9' }) return normalized
        for ((pattern, word) in numberPatterns) normalized = normalized.replace(pattern, word)
        return normalized
    }

    val phrases: List<VoiceSignaturePhrase> = buildList {
        fun addGroup(group: String, vararg words: String) =
            words.forEach { add(VoiceSignaturePhrase(it, group)) }
        for (address in VoiceWakeAddress.entries) {
            addGroup(address.wakeKeyword, address.displayName)
        }
        addGroup("play", "Play", "Resume", "Resume playback", "Start", "Continue")
        addGroup("pause", "Pause", "Pause playback", "Wait")
        addGroup("record", "Record", "Record a note", "Record note", "Take notes")
        addGroup("standalone", "Record a standalone note", "Record a stand alone note")
        addGroup("stop", "Stop", "End", "Stop recording", "End recording")
        addGroup("exit", "Exit")
        addGroup("volume_up", "Volume up", "Sound up")
        addGroup("volume_down", "Volume down", "Sound down")
        addGroup("rewind_request", "Back", "Rewind")
        for ((n, word) in numbers) {
            addGroup("amount_$n", word.replaceFirstChar { it.uppercase() })
            addGroup("rewind_$n", "Back $word", "Rewind $word", "Back $word seconds", "Rewind $word seconds")
        }
        addGroup("yes", "Yes", "Yes please", "Yes continue", "Yes continue recording")
        addGroup("no", "No", "No thanks", "No thank you")
        for (address in VoiceWakeAddress.entries) {
            val name = address.displayName.removeSuffix(" Notes")
            addGroup("rewind_request", "$name Back")
            // Full shortcut utterances need their own trained references; the
            // generic short-Back grammar may not fill in untrained durations.
            for ((n, word) in numbers) {
                addGroup("rewind_$n", "$name Back $word", "$name Back $word seconds")
            }
            addGroup("stop", "${address.displayName} Stop", "${address.displayName} End")
            addGroup("exit", "${address.displayName} Exit")
        }
    }.distinctBy { it.id }

    private val byId = phrases.associateBy { it.id }
    fun find(text: String): VoiceSignaturePhrase? = byId[normalize(text)]

    fun commandGroup(command: VoiceCommand, amountOnly: Boolean = false): String = when (command) {
        VoiceCommand.Play -> "play"
        VoiceCommand.Pause -> "pause"
        VoiceCommand.Record -> "record"
        VoiceCommand.RecordStandalone -> "standalone"
        VoiceCommand.Stop -> "stop"
        VoiceCommand.ExitHandsFree -> "exit"
        VoiceCommand.VolumeUp -> "volume_up"
        VoiceCommand.VolumeDown -> "volume_down"
        VoiceCommand.RequestRewindDuration -> "rewind_request"
        is VoiceCommand.Rewind -> if (amountOnly) "amount_${command.seconds}" else "rewind_${command.seconds}"
    }

    // Index whole phrases once, keeping the first address if two aliases ever coincide.
    private val wakeGroups = buildMap<String, String> {
        for (address in VoiceWakeAddress.entries) {
            for (name in address.spokenNames) for (suffix in VoiceWakeAddress.noteVariants) {
                val words = normalize("$name $suffix")
                if (words !in this) put(words, address.wakeKeyword)
            }
        }
    }

    fun wakeGroup(text: String): String? = wakeGroups[normalize(text)]

    /** Reject a known different phrase even if it executes the same action. */
    fun transcriptMatches(phrase: VoiceSignaturePhrase, text: String): Boolean {
        val exact = find(text)
        if (exact != null) return exact.id == phrase.id
        val words = normalize(text)
        if (words.isBlank()) return false
        if (phrase.group.endsWith("_wake")) return wakeGroup(words) == phrase.group
        if (phrase.group == "yes" || phrase.group == "no") return false
        val amount = phrase.group.startsWith("amount_")
        val command = if (amount) VoiceCommand.parseRewindDuration(text) else VoiceCommand.parseAfterWake(text)
        return command != null && commandGroup(command, amount) == phrase.group
    }

    /**
     * Exact decoded phrases match only their own references. A parser-supported
     * transcription alias may use the same action group; never another action.
     */
    fun candidates(group: String, text: String): List<VoiceSignaturePhrase> {
        val exact = find(text)
        if (exact != null && exact.group == group) return listOf(exact)
        if (exact != null) return emptyList()
        return phrases.filter { it.group == group }
    }
}

internal const val VOICE_SIGNATURE_SAMPLES = 5
internal const val VOICE_SIGNATURE_DEFAULT_THRESHOLD = 65
internal const val VOICE_SIGNATURE_MIN_THRESHOLD = 40
internal const val VOICE_SIGNATURE_MAX_THRESHOLD = 90

/** Exact returned text, not the expected phrase. Null = unavailable, empty = no speech. */
internal data class VoiceSignatureObservation(
    val local: String? = null,
    val scrib: String? = null,
    val acoustics: VoiceSignatureAcoustics? = null,
    // Private, per-take features. Do not copy these into wake log references.
    val trajectory: WakeTrajectory? = null
) {
    fun text(engine: VoiceSignatureTextEngine): String? = when (engine) {
        VoiceSignatureTextEngine.LOCAL -> local
        VoiceSignatureTextEngine.SCRIB -> scrib
        VoiceSignatureTextEngine.GOOGLE -> null // No Google aliases are collected during enrollment.
    }

    fun validate() {
        require(listOfNotNull(local, scrib).all { it.length <= 2048 }) {
            "Decoder text too long for a short training sample"
        }
        acoustics?.validate()
        trajectory?.validate()
    }
}

internal enum class VoiceSignatureTextEngine { LOCAL, SCRIB, GOOGLE }

/** Separate draft and saved maps. Clearing a draft is never destructive to the live profile. */
internal data class VoiceSignatureProfile(
    val saved: Map<String, List<FloatArray>> = emptyMap(),
    val draft: Map<String, List<FloatArray>> = emptyMap(),
    val savedObservations: Map<String, List<VoiceSignatureObservation>> = emptyMap(),
    val draftObservations: Map<String, List<VoiceSignatureObservation>> = emptyMap()
) {
    fun retry(id: String): VoiceSignatureProfile {
        require(VoiceSignatureCatalog.phrases.any { it.id == id })
        return copy(draft = draft - id, draftObservations = draftObservations - id)
    }

    fun refreshAll(): VoiceSignatureProfile = copy(draft = emptyMap(), draftObservations = emptyMap())

    fun withSample(id: String, embedding: FloatArray,
                   observation: VoiceSignatureObservation = VoiceSignatureObservation()): VoiceSignatureProfile {
        observation.validate()
        val phrase = requireNotNull(VoiceSignatureCatalog.phrases.find { it.id == id })
        require(observation.trajectory == null || phrase.isWake)
        val value = requireNotNull(VoiceSignatureMatch.normalized(embedding)) { "Invalid voice embedding" }
        val previous = draft[id].orEmpty()
        require(previous.size < VOICE_SIGNATURE_SAMPLES) { "Phrase already has five samples; use Retry first" }
        require(previous.all { it.size == value.size }) { "Voice model changed; refresh enrollment" }
        // Avoid accepting one very dissimilar utterance into a phrase. These
        // thresholds are conservative initial engineering values, not FAR data.
        if (previous.isNotEmpty()) {
            val scores = previous.map { VoiceSignatureMatch.cosine(it, value) }.sorted()
            require(scores[scores.size / 2] >= .40) { "Voice sample inconsistent with this phrase; try again" }
        }
        val next = previous + listOf(value)
        if (next.size == VOICE_SIGNATURE_SAMPLES) {
            // Each sample must match the other four, not itself. Do not mark
            // enrollment complete based only on a good self-comparison.
            require(next.indices.all { i ->
                val others = next.filterIndexed { j, _ -> j != i }
                VoiceSignatureMatch.medianScore(next[i], others)?.let { it >= .40 } == true
            }) { "Phrase samples are inconsistent; Retry this word in a quiet place" }
        }
        val priorObservations = draftObservations[id] ?: List(previous.size) { VoiceSignatureObservation() }
        require(priorObservations.size == previous.size)
        return copy(draft = draft + (id to next),
            draftObservations = draftObservations + (id to (priorObservations + observation)))
    }

    fun saveCompleted(): VoiceSignatureProfile {
        val complete = draft.filterValues { it.size == VOICE_SIGNATURE_SAMPLES }
        // Partial retraining cannot erase any earlier saved phrase.
        val replacement = draftObservations.filterKeys { it in complete }
        return copy(saved = saved + complete,
            savedObservations = (savedObservations - complete.keys) + replacement)
    }

    fun hasSavedWake(): Boolean = VoiceSignatureCatalog.phrases.any {
        it.group.endsWith("_wake") && saved[it.id]?.size == VOICE_SIGNATURE_SAMPLES
    }

    /** A legacy take cannot be reconstructed from a whole-phrase spectrum.
     * Mixed drafts stay valid for the original speaker check. */
    fun savedWakeTrajectories(id: String): List<WakeTrajectory> {
        if (saved[id]?.size != VOICE_SIGNATURE_SAMPLES ||
            VoiceSignatureCatalog.find(id)?.isWake != true) return emptyList()
        val samples = savedObservations[id].orEmpty()
        if (samples.size != VOICE_SIGNATURE_SAMPLES) return emptyList()
        return samples.map { it.trajectory ?: return emptyList() }
    }

    fun completedDraftCount(): Int = draft.count { it.value.size == VOICE_SIGNATURE_SAMPLES }
}

internal object VoiceSignatureMatch {
    fun normalized(vector: FloatArray): FloatArray? {
        if (vector.isEmpty() || vector.size > 1024 || vector.any { !it.isFinite() }) return null
        val norm = sqrt(vector.sumOf { it.toDouble() * it })
        if (!norm.isFinite() || norm <= 1e-8) return null
        return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
    }

    fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size) return -1.0
        val x = normalized(a) ?: return -1.0
        val y = normalized(b) ?: return -1.0
        return x.indices.sumOf { x[it].toDouble() * y[it] }.coerceIn(-1.0, 1.0)
    }

    fun medianScore(candidate: FloatArray, references: List<FloatArray>): Double? {
        if (references.isEmpty() || normalized(candidate) == null ||
            references.any { it.size != candidate.size || normalized(it) == null }) return null
        val scores = references.map { cosine(candidate, it) }.sorted()
        return if (scores.size % 2 == 1) scores[scores.size / 2]
            else (scores[scores.size / 2 - 1] + scores[scores.size / 2]) / 2
    }

    data class Decision(val accepted: Boolean, val score: Double?, val phrase: String?, val detail: String,
                        val centroid: Double? = null) {
        fun scores(): String {
            fun format(n: Double) = String.format(Locale.US, "%.3f", n)
            return "median " + (score?.let { format(it) } ?: "unavailable") +
                (centroid?.let { " · centroid " + format(it) } ?: "")
        }
    }

    /** Compare against the normalized mean of all five references. Normalizing
     * each first prevents a louder or differently scaled vector from dominating.
     * Never choose a single best reference or mix words or microphones. */
    private fun centroidScore(candidate: FloatArray, samples: List<FloatArray>): Double? {
        val sum = FloatArray(candidate.size)
        for (reference in samples) {
            val unit = normalized(reference) ?: return null
            if (unit.size != sum.size) return null
            for (i in sum.indices) sum[i] += unit[i]
        }
        return cosine(candidate, normalized(sum) ?: return null)
    }

    fun verify(
        profile: VoiceSignatureProfile,
        group: String,
        transcript: String,
        embedding: FloatArray?,
        thresholdPercent: Int,
        candidateIds: Set<String>? = null,
        knownWakeSpectrum: Double? = null
    ): Decision {
        val candidates = if (candidateIds == null) VoiceSignatureCatalog.candidates(group, transcript)
            else VoiceSignatureCatalog.phrases.filter { it.group == group && it.id in candidateIds }
        if (embedding == null) return Decision(false, null, null, "Insufficient or invalid voice evidence")
        val scores = candidates.mapNotNull { phrase ->
            val samples = profile.saved[phrase.id] ?: return@mapNotNull null
            if (samples.size != VOICE_SIGNATURE_SAMPLES) return@mapNotNull null
            medianScore(embedding, samples)?.let { phrase.spoken to it }
        }
        val best = scores.maxByOrNull { it.second }
            ?: return Decision(false, null, null, "No saved enrollment for this phrase")
        val threshold = thresholdPercent.coerceIn(VOICE_SIGNATURE_MIN_THRESHOLD, VOICE_SIGNATURE_MAX_THRESHOLD) / 100.0
        if (best.second >= threshold) return Decision(true, best.second, best.first, "Personal voice matched")

        // A short word can vary considerably across takes. Only retry a close
        // median for one unambiguous phrase. Learned spellings, shortcuts and
        // arbitrary text cannot opt into this via their similarity alone.
        val phrase = candidates.singleOrNull()
        val knownWake = group.endsWith("_wake") && knownWakeSpectrum != null && knownWakeSpectrum in .92..1.0
        val shortCommand = !group.endsWith("_wake") && phrase != null && ' ' !in phrase.id &&
            VoiceSignatureCatalog.normalize(transcript) == phrase.id
        val centroid = if (phrase != null && (knownWake || shortCommand) &&
            best.second >= maxOf(.40, threshold - .08)) {
            centroidScore(embedding, profile.saved.getValue(phrase.id))
        } else null
        val matched = centroid != null && centroid >= threshold
        return Decision(matched, best.second, best.first,
            if (matched) "Personal voice matched by phrase centroid" else "Personal voice did not match", centroid)
    }
}
