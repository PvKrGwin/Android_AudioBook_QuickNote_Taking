package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.VoiceWakeAddress
import org.json.JSONObject
import java.util.Locale
import kotlin.math.*

/** A single RMS-based digital gain for a disposable copy. Measure the active
 * part in linear power. Peaks elsewhere (including a partial frame) still
 * constrain gain so that a following syllable cannot clip. */
internal object WakeActiveLevel {
    private const val FRAME = 320
    private const val TARGET = -36.0
    data class Plan(val gain: Double, val reason: String, val active: Int = 0,
                    val mean: Double? = null, val floor: Double? = null, val peak: Double? = null) {
        fun json() = JSONObject().put("gainDb", gain).put("reason", reason)
            .put("activeMs", active * 20).put("targetDbfs", TARGET)
            .put("activeRmsDbfs", mean).put("floorDbfs", floor).put("peak20Dbfs", peak)
    }

    fun plan(pcm: FloatArray, start: Int = 0, end: Int = pcm.size): Plan {
        if (pcm.size !in 3_200..64_000 || start !in pcm.indices || end !in start+1..pcm.size ||
            pcm.any { !it.isFinite() }) return Plan(.0, "invalid_audio")
        val highest = pcm.maxOf { abs(it) }
        if (highest >= .95f) return Plan(.0, "no_headroom")
        val power = DoubleArray(pcm.size / FRAME) { j ->
            var sum = .0
            var squares = .0
            for (i in j * FRAME until (j + 1) * FRAME) {
                val v = pcm[i].toDouble()
                sum += v
                squares += v * v
            }
            (squares / FRAME - (sum / FRAME).pow(2)).coerceAtLeast(1e-12)
        }
        val ordered = power.sortedArray()
        val floor = 10 * log10(ordered[ordered.lastIndex / 10])
        val peak = 10 * log10(ordered.last())
        val gate = 10.0.pow(maxOf(-70.0, floor + 6, peak - 18) / 10)
        var count = 0
        var energy = .0
        for (i in power.indices) {
            if (i * FRAME + FRAME / 2 in start until end && power[i] >= gate) {
                count++
                energy += power[i]
            }
        }
        val mean = if (count == 0) null else 10 * log10(energy / count)
        val skip = when {
            peak >= -40 -> "already_loud"
            peak < -66 -> "below_floor"
            peak - floor < 8 -> "low_contrast"
            count < 6 -> "too_short"
            else -> null
        }
        if (skip != null || mean == null) return Plan(.0, skip ?: "inactive", count, mean, floor, peak)
        val headroom = 20 * log10(.95 / highest)
        val gain = minOf(TARGET - mean, -30 - peak, 18.0, headroom).coerceAtLeast(.0)
        return Plan(gain, when (gain) {
            headroom -> "headroom_limited"
            18.0 -> "gain_cap"
            -30 - peak -> "peak_limited"
            else -> "active_rms"
        }, count, mean, floor, peak)
    }
}

/** The wake label alone cannot prove that the name was present. Check the
 * actual timed pieces, including multiword names, on the same decoder stream.
 * Never use a learned single-word alias or the fallback display string here. */
internal object WakeOpening {
    fun corroborates(name: VoiceWakeAddress, words: String): Boolean {
        val text = words.lowercase(Locale.ROOT).trim().trimEnd('.', '?', '!')
        // One known name, optionally followed by just a short Notes variant.
        return name.spokenNames.any { prefix -> text == prefix ||
            (text.startsWith(prefix + " ") &&
                text.removePrefix(prefix + " ") in VoiceWakeAddress.noteVariants + "no") }
    }

    fun validate(span: WakeSpan, words: TimedWakeWords?): WakeSpan? {
        val parts = words?.words ?: return null
        if (parts.size !in 2..3 || parts.any { it.from < 0 || it.from >= it.until || it.until > words.samples } ||
            parts.zipWithNext().any { (a, b) -> a.until > b.from }) return null
        val prefix = parts.dropLast(1).joinToString(" ") { it.text.lowercase(Locale.ROOT) }
        val suffix = parts.last().text.lowercase(Locale.ROOT)
        if (prefix !in span.name.spokenNames || suffix !in VoiceWakeAddress.noteVariants) return null
        val cut = (parts[parts.lastIndex - 1].until + parts.last().from) / 2
        if (cut <= span.start || cut >= span.end || span.start !in parts.first().from until parts.first().until ||
            span.end !in parts.last().from until parts.last().until) return null
        return span.copy(split = cut, exactSuffix = suffix == "notes" || suffix == "note")
    }
}

/** All gates are per source and per interval. Re-decoding the same network
 * is one stability test, never a set of independent model votes. */
internal object WakeConfidence {
    const val MIN_SCORE = .70
    fun score(motion: WakeMotion.Result?, speech: Boolean, repeated: Boolean,
              exact: Boolean, source: String, speaker: ShadowSpeaker, log: JSONObject): Double {
        val name = if (motion?.prefixClear == true) .35 * motion.prefix else .22
        val notes = if (exact) .08 else .035
        val pattern = if (motion?.strong == true) .12 * motion.score else .0
        val stability = if (repeated) .22 else .0
        val continuity = when (source) {
            "same_direction" -> .08
            "mono_consistent" -> .04
            else -> .0
        }
        val identity = if (speaker.verified) .10 else .0
        val voice = if (speech) .08 else .0
        // Without enrollment the usual lexical tests remain useful for
        // diagnosis, but there can be no positive speaker or motion evidence.
        val possible = .35 + .08 + .22 + .08 +
            (if (motion != null) .12 else .0) +
            (if (speaker.verified) .10 else .0) +
            (if (source == "same_direction") .08 else if (source == "mono_consistent") .04 else .0)
        val value = ((name + notes + pattern + stability + continuity + identity + voice) / possible).coerceIn(.0, 1.0)
        log.put("evidence", JSONObject().put("opening", name).put("suffix", notes).put("motion", pattern)
            .put("repeat", stability).put("source", continuity).put("identity", identity)
            .put("speech", voice).put("maximum", possible))
            .put("score", value).put("scoreFloor", MIN_SCORE)
        return value
    }
}
