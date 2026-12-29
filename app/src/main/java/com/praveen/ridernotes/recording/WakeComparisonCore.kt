package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeTrajectory
import com.praveen.ridernotes.voice.WakeTrajectoryDsp
import org.json.JSONObject
import kotlin.math.*

/** Positions are sample offsets from the first real sample of this exact copy.
 * Decoder flush padding never counts as recorded audio. */
internal data class WakeSpan(val name: VoiceWakeAddress, val start: Int, val end: Int,
                             val split: Int = (start + end) / 2, val exactSuffix: Boolean = true) {
    fun shifted(delta: Int) = copy(start = start + delta, end = end + delta, split = split + delta)

    fun sameSound(other: WakeSpan): Boolean {
        val overlap = minOf(end, other.end) - maxOf(start, other.start)
        return name == other.name && overlap > 0 && 2 * overlap >= minOf(end - start, other.end - other.start) &&
            abs(end - other.end) <= 5_120
    }

    companion object {
        fun read(keyword: String?, times: FloatArray, samples: Long): WakeSpan? {
            if (!VoiceWakeAddress.isWakeKeyword(keyword) || times.size < 2 || samples !in 1..Int.MAX_VALUE.toLong())
                return null
            if (times.indices.any { !times[it].isFinite() || times[it] < 0f ||
                    (it > 0 && (times[it] < times[it - 1] || times[it] - times[it - 1] > 1f)) }) return null
            val start = (times.first() * 16_000.0).roundToLong()
            val end = (times.last() * 16_000.0).roundToLong()
            if (end > samples || samples - end > 16_000 || end - start !in 640..48_000) return null
            return WakeSpan(VoiceWakeAddress.fromKeyword(keyword) ?: return null, start.toInt(), end.toInt())
        }
    }
}

internal data class ShadowSpeech(val peak: Float, val passed: Boolean)
internal data class ShadowSpeaker(val passed: Boolean, val detail: String, val verified: Boolean = passed)
internal interface ComparisonModels {
    fun speech(pcm: FloatArray): ShadowSpeech?
    fun keyword(pcm: FloatArray): WakeSpan?
    fun keywordDetail(): String = "model"
    fun checkOpening(name: VoiceWakeAddress, pcm: FloatArray): Boolean? = null
    fun templates(): Map<VoiceWakeAddress, List<WakeTrajectory>>
    fun speaker(address: VoiceWakeAddress, pcm: FloatArray): ShadowSpeaker
}

/** Independent diagnostics. There is deliberately no command, wake or media callback. */
internal object WakeComparisonCore {
    const val LENGTH = 23_680  // 1.48 s
    const val STEP = 11_520    // 720 ms
    const val SHIFT = 1_280    // 80 ms of decoder lead-in
    private const val MIN_ALIGNMENT = .70 // experimental, not an identity threshold
    private const val MIN_MARGIN = .035

    fun offsets(size: Int): List<Int> {
        if (size !in 3_200..80_000) return emptyList()
        val last = maxOf(0, size - LENGTH)
        val starts = (0..last step STEP).toMutableList()
        if (starts.last() != last) starts.add(last)
        return starts
    }

    fun gainDb(pcm: FloatArray): Double = WakeActiveLevel.plan(pcm).gain

    private fun boosted(pcm: FloatArray, db: Double): FloatArray {
        val factor = 10.0.pow(db / 20).toFloat()
        return FloatArray(pcm.size) { pcm[it] * factor }
    }

    private data class Alignment(val name: VoiceWakeAddress, val match: WakeTrajectoryDsp.Match)
    private fun align(pcm: FloatArray, templates: Map<VoiceWakeAddress, List<WakeTrajectory>>,
                      log: JSONObject): Alignment? {
        if (templates.isEmpty()) return null
        val query = WakeTrajectoryDsp.extract(pcm) ?: return null
        val ranked = templates.mapNotNull { (name, refs) ->
            WakeTrajectoryDsp.match(query, pcm.size, refs)?.let { Alignment(name, it) }
        }.sortedByDescending { it.match.score }
        val best = ranked.firstOrNull() ?: return null
        val margin = best.match.score - (ranked.getOrNull(1)?.match?.score ?: 0.0)
        val strong = best.match.score >= MIN_ALIGNMENT && margin >= MIN_MARGIN
        log.put("alignmentPhrase", best.name.displayName).put("alignmentScore", best.match.score)
            .put("alignmentMargin", margin).put("alignmentClear", strong)
            .put("alignmentStartSample", best.match.start).put("alignmentEndSample", best.match.endExclusive)
        return best.takeIf { strong }
    }

    data class Result(val status: String, val span: WakeSpan?, val json: JSONObject) {
        val confirmed get() = status == "confirmed"
        val rank get() = when {
            confirmed -> 5
            status == "speaker_declined" -> 4
            span != null -> 3
            json.has("alignmentScore") -> 2
            json.optBoolean("speech") -> 1
            else -> 0
        }
    }

    fun trial(audio: FloatArray, models: ComparisonModels, filter: Boolean,
              dip: WakeDip? = null, stereo: WakeEnhancementWindow.Clip? = null): Result {
        require(audio.size in 3_200..64_000)
        val log = JSONObject().put("filter", filter)
        fun result(reason: String, span: WakeSpan? = null) =
            Result(reason, span, log.put("decision", reason))
        if (audio.any { !it.isFinite() || abs(it) > 1f }) return result("invalid_audio")
        // The unfiltered, unamplified track is always available to the speaker
        // verifier. Template search precedes BOTH activity detector calls.
        val templates = models.templates()
        val motion = WakeMotion.analyze(audio, templates, log)
        val anchor = motion?.takeIf { it.strong }
        val plan = WakeActiveLevel.plan(audio, anchor?.start ?: 0, anchor?.end ?: audio.size)
        val gain = plan.gain
        log.put("gainPlan", plan.json()).put("preVadGainDb", gain)
        clipPeak20Dbfs(audio)?.let { log.put("rawPeakDbfs", it) }
        val rawVad = models.speech(audio)
        val raised = if (gain > 0) boosted(audio, gain) else null
        val vad = try { raised?.let { models.speech(it) } ?: rawVad } finally { raised?.fill(0f) }
        rawVad?.let { log.put("originalSpeechPeak", it.peak.toDouble()).put("originalSpeech", it.passed) }
        vad?.let { log.put("speechPeak", it.peak.toDouble()).put("speech", it.passed) }
        val clean = WakeSourceCheck.suppress(audio, dip, log)
        var filtered = clean
        var processed = clean
        try {
            val rescued = if (clean !== audio && rawVad?.passed != true && vad?.passed != true)
                models.speech(clean) else null
            rescued?.let { log.put("dipSpeech", it.passed).put("dipSpeechPeak", it.peak.toDouble()) }
            val speech = rawVad?.passed == true || vad?.passed == true || rescued?.passed == true
            log.put("motionRescue", !speech && anchor != null)
            if (!speech && anchor == null) return result(if (vad == null && rawVad == null && rescued == null)
                "vad_unavailable" else "no_speech")

            filtered = if (filter) WakeSpectralFilter.enhance(clean) else clean
            val alignment = align(filtered, templates, log)
            // Filtering can alter headroom. It cannot turn a loud original into
            // an eligible quiet clip. Use one bounded gain, never stack two.
            val safe = minOf(gain, gainDb(filtered))
            val mask = alignment != null && safe > 0.0 &&
                (anchor == null || anchor.name == alignment.name)
            processed = when {
                mask -> WakeTrajectoryDsp.enhance(filtered, requireNotNull(alignment).match, safe)
                safe > 0 -> boosted(filtered, safe)
                else -> filtered
            }
            log.put("personalMask", mask).put("decodeGainDb", safe)
            clipPeak20Dbfs(processed)?.let { log.put("processedPeakDbfs", it) }

            fun decode(input: FloatArray, tag: String): WakeSpan? {
                val span = models.keyword(input)
                log.put(tag + "Check", models.keywordDetail())
                if (span != null) log.put(tag + "Phrase", span.name.displayName)
                return span
            }
            val raw = decode(audio, "raw")
            val enhanced = if (!audio.contentEquals(processed)) decode(processed, "processed") else null
            if (raw != null && enhanced != null && !raw.sameSound(enhanced)) return result("conflicting_keywords")
            // On a miss use a different time origin. Always map token times
            // back to the original audio, and discard tokens placed in padding.
            fun retry(source: FloatArray, first: Int, last: Int, lead: Int, tag: String): WakeSpan? {
                val buffer = FloatArray(last - first + lead)
                source.copyInto(buffer, lead, first, last)
                try {
                    val hit = decode(buffer, tag)?.shifted(first - lead) ?: return null
                    if (hit.start < first || hit.end > last) {
                        log.put(tag + "Check", "outside_real_audio")
                        return null
                    }
                    return hit
                } finally { buffer.fill(0f) }
            }
            var candidate = raw ?: enhanced
            var second: WakeSpan? = null
            var first = 0
            var last = audio.size
            var shiftedFirst = false
            val both = raw != null && enhanced != null
            val input = if (raw == null) processed else audio
            if (candidate == null && anchor != null) {
                val a = maxOf(0, anchor.start - 3200)
                val b = minOf(audio.size, anchor.end + 3200)
                if (b - a in 3200 until audio.size) {
                    log.put("retryStartSample", a).put("retryEndSample", b)
                    candidate = retry(input, a, b, 0, "centered")
                    if (candidate != null) { first = a; last = b }
                }
            }
            if (candidate == null && motion != null && (motion.prefixClear || motion.score >= .60)) {
                candidate = retry(input, 0, audio.size, SHIFT, "shiftedSearch")
                if (candidate != null) {
                    shiftedFirst = true
                    // A second pass must use genuinely different audio or timing.
                    second = if (!processed.contentEquals(audio))
                        retry(audio, 0, audio.size, SHIFT, "shiftedOriginal")
                    else retry(input, 0, audio.size, SHIFT / 2, "halfShift")
                }
            }
            val hit = candidate ?: return result("no_keyword")
            if (hit.start < first || hit.end > last || hit.split <= hit.start || hit.split >= hit.end)
                return result("invalid_timing")
            log.put("openingVerified", true).put("tokenSplitSample", hit.split).put("literalNotes", hit.exactSuffix)
            val matching = motion?.takeIf { hit.sameSound(WakeSpan(it.name, it.start, it.end)) }
            // A clear moving pattern and the direct keyword may agree even
            // when the older static spectrum matcher favours another name.
            if (alignment != null && !hit.sameSound(WakeSpan(alignment.name, alignment.match.start,
                    alignment.match.endExclusive)) && matching?.strong != true)
                return result("alignment_conflict", hit)
            if (anchor != null && matching == null) return result("motion_conflict", hit)
            if (!shiftedFirst) second = retry(input, first, last, SHIFT, "shift")
            val repeat = second
            val repeated = repeat != null && hit.sameSound(repeat)
            log.put("bothPaths", both).put("shiftAgrees", repeated)
            if (repeat != null && repeat.name != hit.name) return result("conflicting_keywords")
            val stable = repeated || both
            if (!stable && matching?.strong != true) return result("unconfirmed", hit)
            log.put("confirmationPath", if (stable) "repeated_keyword" else "motion_and_speaker_required")

            // "Nuts", "nudes", etc. are weak endings. The same grammar on two
            // copies cannot independently authorize an ambiguous sound-alike.
            val exact = hit.exactSuffix || (both && enhanced?.exactSuffix == true) ||
                (repeated && repeat?.exactSuffix == true)
            val prefix = matching?.prefixClear == true
            log.put("prefixCorroborated", prefix).put("hasExactEnding", exact)
            val start = maxOf(0, hit.start - 1_920)
            val end = minOf(audio.size, hit.end + 1_920)
            val split = anchor?.split?.takeIf { it in (start + 1) until end } ?: hit.split
            log.put("sourceSplitSample", split)
            if (!WakeSourceCheck.continuous(audio, start, split, end, stereo, log))
                return result("source_conflict", hit)
            if (!exact && !prefix) {
                // A text check is used solely to test the first word of the
                // localized utterance. This decoder shares the Sherpa weights.
                // Its output cannot supply a missing keyword or a repeat.
                val original = audio.copyOfRange(start, end)
                val named = try { models.checkOpening(hit.name, original) }
                    finally { original.fill(0f) }
                log.put("freeNameCheck", named?.toString() ?: "unavailable")
                if (named != true) return result("weak_opening_for_alias", hit)
            }
            if (!speech && !prefix) return result("motion_unconfirmed", hit)

            val speakerPcm = audio.copyOfRange(start, end)
            val decision = try {
                val levelDb = gainDb(speakerPcm)
                log.put("speakerGainDb", levelDb)
                if (levelDb > 0.0) {
                    val factor = 10.0.pow(levelDb / 20).toFloat()
                    for (i in speakerPcm.indices) speakerPcm[i] *= factor
                }
                models.speaker(hit.name, speakerPcm)
            } finally { speakerPcm.fill(0f) }
            log.put("speakerCheck", decision.detail.take(320)).put("speakerVerified", decision.verified)
            val score = WakeConfidence.score(matching, speech, repeated || both, exact,
                log.optString("sourceContinuity"), decision, log)
            return result(when {
                !decision.passed -> "speaker_declined"
                !stable && !decision.verified -> "speaker_required"
                score < WakeConfidence.MIN_SCORE -> "low_confidence"
                else -> "confirmed"
            }, hit)
        } finally {
            if (processed !== filtered && processed !== clean && processed !== audio) processed.fill(0f)
            if (filtered !== clean && filtered !== audio) filtered.fill(0f)
            if (clean !== audio) clean.fill(0f)
        }
    }
}
