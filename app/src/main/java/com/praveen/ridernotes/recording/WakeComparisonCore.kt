package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeTrajectory
import com.praveen.ridernotes.voice.WakeTrajectoryDsp
import org.json.JSONObject
import kotlin.math.*

/** Positions are sample offsets from the first real sample of this exact copy.
 * Decoder flush padding never counts as recorded audio. */
internal data class WakeSpan(val name: VoiceWakeAddress, val start: Int, val end: Int) {
    fun shifted(delta: Int) = copy(start = start + delta, end = end + delta)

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
internal data class ShadowSpeaker(val passed: Boolean, val detail: String)
internal interface ComparisonModels {
    fun speech(pcm: FloatArray): ShadowSpeech?
    fun keyword(pcm: FloatArray): WakeSpan?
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

    /** Broad, bounded pre-VAD trial. Preserve the actual level for all gates.
     * Permit quiet, modulated sounds with six active frames even when the
     * production ten-frame test wouldn't launch a retry. */
    fun gainDb(pcm: FloatArray): Double {
        if (pcm.size !in 3_200..64_000 || pcm.any { !it.isFinite() || abs(it) >= .95f }) return 0.0
        val frames = DoubleArray(pcm.size / 320) { j ->
            var sum = .0
            var power = .0
            for (i in j * 320 until (j + 1) * 320) {
                val x = pcm[i].toDouble()
                sum += x
                power += x * x
            }
            10.0 * log10((power / 320 - (sum / 320).pow(2)).coerceAtLeast(1e-12))
        }
        frames.sort()
        val peak = frames.last()
        val floor = frames[frames.lastIndex / 10]
        if (peak < -66 || peak >= -40 || peak - floor < 8 ||
            frames.count { it >= maxOf(-70.0, floor + 6, peak - 18) } < 6) return .0
        return minOf(18.0, -32 - peak, 20 * log10(.95 / pcm.maxOf { abs(it) })).coerceAtLeast(.0)
    }

    private fun boosted(pcm: FloatArray, db: Double): FloatArray {
        val factor = 10.0.pow(db / 20).toFloat()
        return FloatArray(pcm.size) { pcm[it] * factor }
    }

    private data class Alignment(val name: VoiceWakeAddress, val match: WakeTrajectoryDsp.Match)
    private fun align(pcm: FloatArray, models: ComparisonModels, log: JSONObject): Alignment? {
        val templates = models.templates()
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

    fun trial(audio: FloatArray, models: ComparisonModels, filter: Boolean): Result {
        require(audio.size in 3_200..64_000)
        val log = JSONObject()
        fun result(reason: String, span: WakeSpan? = null) =
            Result(reason, span, log.put("decision", reason))
        val gain = gainDb(audio)
        log.put("preVadGainDb", gain).put("filter", filter)
        val rawVad = models.speech(audio)
        val raised = if (gain > 0) boosted(audio, gain) else null
        val vad = try { raised?.let { models.speech(it) } ?: rawVad } finally { raised?.fill(0f) }
        rawVad?.let { log.put("originalSpeechPeak", it.peak.toDouble()).put("originalSpeech", it.passed) }
        vad?.let { log.put("speechPeak", it.peak.toDouble()).put("speech", it.passed) }
        if (vad == null) return result("vad_unavailable")
        if (!vad.passed && rawVad?.passed != true) return result("no_speech")

        val raw = models.keyword(audio)
        val filtered = if (filter) WakeSpectralFilter.enhance(audio) else audio
        val alignment = try { align(filtered, models, log) } catch (error: Exception) {
            if (filtered !== audio) filtered.fill(0f)
            throw error
        }
        val processed = when {
            alignment != null -> WakeTrajectoryDsp.enhance(filtered, alignment.match, maxOf(6.0, gain))
            gain > 0 -> boosted(filtered, gainDb(filtered))
            else -> filtered
        }
        try {
            log.put("personalMask", alignment != null)
            clipPeak20Dbfs(audio)?.let { log.put("rawPeakDbfs", it) }
            clipPeak20Dbfs(processed)?.let { log.put("processedPeakDbfs", it) }
            val enhanced = if (!audio.contentEquals(processed)) models.keyword(processed) else null
            raw?.let { log.put("rawPhrase", it.name.displayName) }
            enhanced?.let { log.put("processedPhrase", it.name.displayName) }
            val hit = raw ?: enhanced ?: return result("no_keyword")
            if (enhanced != null && !hit.sameSound(enhanced)) return result("conflicting_keywords")
            if (hit.start < 0 || hit.end > audio.size || hit.start >= hit.end) return result("invalid_timing")
            if (alignment != null && !hit.sameSound(WakeSpan(alignment.name, alignment.match.start,
                    alignment.match.endExclusive))) return result("alignment_conflict", hit)

            // Require a repeat on a new stream for a sound-alike or single-path hit.
            // A filtered-only spelling can't authorize a wake by itself.
            val both = raw != null && enhanced != null
            val shiftedInput = FloatArray(processed.size + SHIFT)
            (if (raw != null) audio else processed).copyInto(shiftedInput, SHIFT)
            val repeat = try { models.keyword(shiftedInput)?.shifted(-SHIFT) }
                finally { shiftedInput.fill(0f) }
            val repeated = repeat != null && repeat.start >= 0 && repeat.end <= audio.size && hit.sameSound(repeat)
            log.put("bothPaths", both).put("shiftAgrees", repeated)
            if (repeat != null && repeat.name != hit.name) return result("conflicting_keywords")
            if (!repeated && !both) return result("unconfirmed", hit)

            // Verify on the isolated ORIGINAL source. Soft pre-gain can unblock
            // the normal model quality screen, but no mask may imitate the speaker.
            val start = maxOf(0, hit.start - 1_920)
            val end = minOf(audio.size, hit.end + 1_920)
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
            log.put("speakerCheck", decision.detail.take(320))
            return result(if (decision.passed) "confirmed" else "speaker_declined", hit)
        } finally {
            if (processed !== filtered) processed.fill(0f)
            if (filtered !== audio) filtered.fill(0f)
        }
    }
}
