package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeTrajectory
import com.praveen.ridernotes.voice.WakeTrajectoryDsp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Phone comparison only. Match on unamplified audio before the speech decision.
 * The encrypted V1 observations already contain the required 16 ms frames.
 * A match proposes one interval on one source and cannot identify the speaker. */
internal object WakeMotion {
    private const val HOP = 256
    private const val BANDS = 9
    private const val WARP = .028
    // Provisional similarity gates, not probabilities. Export both sides of each decision.
    private const val MIN_PREFIX = .66
    private const val SINGLE_NAME_PREFIX = .70
    private const val MIN_PREFIX_MARGIN = .018
    private const val MIN_SUFFIX = .56
    private const val MIN_SCORE = .65
    private const val MIN_MARGIN = .016

    data class Result(
        val name: VoiceWakeAddress, val start: Int, val end: Int, val split: Int,
        val score: Double, val margin: Double, val prefix: Double, val suffix: Double,
        val strong: Boolean, val prefixClear: Boolean
    )

    private class Frame(
        val bands: DoubleArray, val level: Double, val pitch: Int, val periodicity: Double,
        val movement: DoubleArray = DoubleArray(BANDS), var pitchChange: Double? = null
    )

    private fun frames(trajectory: WakeTrajectory): Array<Frame> {
        val x = Array(trajectory.frames.size) { i ->
            val row = trajectory.frames[i]
            Frame(DoubleArray(BANDS) { row[it] / 255.0 }, row[9] / 255.0, row[10], row[11] / 255.0)
        }
        // Reconstruct relative dB per band from RMS envelope and magnitude fraction.
        // Floor weak bands before taking logs so quantisation noise cannot dominate.
        val db = Array(x.size) { i ->
            DoubleArray(BANDS) { b -> 42 * x[i].level + 20 * log10(x[i].bands[b].coerceAtLeast(.02)) }
        }
        for (i in x.indices) {
            val a = maxOf(0, i - 2)
            val b = minOf(x.lastIndex, i + 2)
            for (k in 0 until BANDS) {
                val slope = (db[b][k] + db[minOf(i + 1, b)][k] -
                    db[maxOf(i - 1, a)][k] - db[a][k]) / 48.0
                x[i].movement[k] = slope.coerceIn(-1.0, 1.0)
            }
            // Pitch bytes encode log frequency. Differencing removes the baseline.
            // Never estimate a pitch slope across an unvoiced consonant.
            if ((a..b).all { x[it].pitch > 0 }) {
                x[i].pitchChange = ((x[b].pitch - x[a].pitch) / 40.0).coerceIn(-1.0, 1.0)
            }
        }
        return x
    }

    private fun shape(x: Frame, y: Frame): Double {
        var d = .0
        for (k in 0 until BANDS) {
            val diff = x.bands[k] - y.bands[k]
            d += diff * diff
        }
        return d * .5
    }

    private fun cost(x: Frame, y: Frame): Double {
        if (x.level == .0 || y.level == .0) return if (x.level == y.level) .0 else .70
        var motion = .0
        for (k in 0 until BANDS) motion += minOf(1.0, abs(x.movement[k] - y.movement[k]))
        val a = x.pitchChange
        val b = y.pitchChange
        val pitch = if (a == null || b == null) .0 else minOf(1.0, abs(a - b))
        return .47 * motion / BANDS + .24 * shape(x, y) + .11 * abs(x.level - y.level) +
            .09 * abs(x.periodicity - y.periodicity) + .09 * pitch
    }

    /** Infer the boundary from an interior trough or spectral change in this
     * particular take. A weak duration prior only breaks similar alternatives.
     * Project this boundary through the DTW path, never split the live clip in half. */
    private fun boundary(ref: Array<Frame>, name: VoiceWakeAddress): Int {
        val prior = if (name == VoiceWakeAddress.HEY) .37 else .50
        var lo = maxOf(4, ref.size / 4)
        var hi = minOf(ref.size - 4, ref.size * 3 / 4)
        // The unvoiced /ts/ is often the largest drop in level. Keep the
        // vowel of Notes on the right when the take has reliable pitch.
        val voiced = ref.indices.filter { ref[it].pitch > 0 && ref[it].level >= .42 }
        if (voiced.size >= 8) {
            val needed = maxOf(4, voiced.size / 5)
            val left = maxOf(lo, voiced[needed - 1] + 1)
            val right = minOf(hi, voiced[voiced.size - needed])
            if (left <= right) { lo = left; hi = right }
        }
        return (lo..hi).maxByOrNull { i ->
            val trough = 1.0 - (ref[i - 1].level + ref[i].level + ref[i + 1].level) / 3
            trough + .32 * shape(ref[i - 2], ref[i + 2]) - .65 * abs(i.toDouble() / ref.size - prior)
        } ?: ref.size / 2
    }

    private data class Path(
        val start: Int, val split: Int, val end: Int, val referenceLength: Int,
        val prefix: Double, val suffix: Double
    ) {
        // Prefix is deliberately dominant. A matching suffix cannot clear the prefix gate.
        val score get() = .74 * prefix + .26 * suffix
    }

    /** Full reference against a contiguous subsequence. Each step consumes at
     * most two frames on one side. This allows different syllables to change
     * speed independently while bounding the overall rate to 0.5x–2x.
     * Reuse all DP storage across takes, including backtracking directions. */
    private class Search(val x: Array<Frame>) {
        private val width = x.size + 1
        private val directions = ByteArray(width * (WakeTrajectory.MAX_FRAMES + 1))
        private val totals = Array(3) { DoubleArray(width) }
        private val costs = Array(2) { DoubleArray(width) }

        fun align(ref: Array<Frame>, cut: Int): Path? {
            if (ref.size > 2 * x.size) return null
            totals[0].fill(.0)
            for (i in 1..ref.size) {
                val current = totals[i % 3]
                val prev = totals[(i - 1) % 3]
                val row = costs[i % 2]
                current[0] = Double.POSITIVE_INFINITY
                for (j in 1..x.size) {
                    val d = cost(x[j - 1], ref[i - 1])
                    row[j] = d
                    var best = prev[j - 1] + d
                    var step = 1
                    if (j >= 2) {
                        val slow = prev[j - 2] + .5 * (row[j - 1] + d) + WARP
                        if (slow < best) { best = slow; step = 2 }
                    }
                    // No fast step may give the same live frame to both words.
                    if (i >= 2 && i != cut + 1) {
                        val fast = totals[(i - 2) % 3][j - 1] + costs[(i - 1) % 2][j] + d + WARP
                        if (fast < best) { best = fast; step = 3 }
                    }
                    current[j] = best
                    directions[i * width + j] = step.toByte()
                }
            }
            val last = totals[ref.size % 3]
            val end = (1..x.size).minByOrNull { last[it] } ?: return null
            if (!last[end].isFinite()) return null
            var i = ref.size
            var j = end
            var split = -1
            var prefixCost = .0
            var suffixCost = .0
            while (i > 0) {
                if (i == cut) split = j
                val step = directions[i * width + j].toInt()
                val distance = cost(x[j - 1], ref[i - 1])
                val loss = when (step) {
                    2 -> .5 * (distance + cost(x[j - 2], ref[i - 1])) + WARP
                    3 -> distance + cost(x[j - 1], ref[i - 2]) + WARP
                    else -> distance
                }
                if (i <= cut) prefixCost += loss else suffixCost += loss
                j -= if (step == 2) 2 else 1
                i -= if (step == 3) 2 else 1
            }
            if (split - j < 4 || end - split < 4) return null
            fun evidence(from: Int, limit: Int, loss: Double, frames: Int): Double {
                // Require local voiced structure on each side of the split.
                var voiced = 0
                var movement = .0
                for (t in from until limit) {
                    if (x[t].level >= .42 && x[t].pitch > 0) voiced++
                    if (x[t].level >= .35) movement += x[t].movement.sumOf { abs(it) } / BANDS
                }
                if (voiced < 3 || movement < .20) return .0
                return exp(-2.0 * loss / frames)
            }
            // If DTW tries to stretch a single continuous vowel across both
            // words, insist on acoustic support for a transition near the split.
            val transition = (split - 2..minOf(end - 3, split + 2)).any { k ->
                x[k].level < .52 || shape(x[k - 2], x[k + 2]) >= .04 ||
                    abs(x[k - 2].level - x[k + 2].level) >= .10
            }
            return Path(j, split, end, ref.size, if (transition) evidence(j, split, prefixCost, cut) else .0,
                evidence(split, end, suffixCost, ref.size - cut))
        }
    }

    private data class Candidate(val name: VoiceWakeAddress, val path: Path, val count: Int)

    /** Only takes that place both portions in the same interval can support
     * each other. Missing or conflicting takes contribute zero. */
    private fun consensus(paths: List<Path>, required: Int): Path? {
        fun overlap(a: Int, b: Int, c: Int, d: Int): Double =
            maxOf(0, minOf(b, d) - maxOf(a, c)).toDouble() / (maxOf(b, d) - minOf(a, c))
        return paths.map { p ->
            val compatible = paths.filter {
                overlap(p.start, p.split, it.start, it.split) >= .5 &&
                    overlap(p.split, p.end, it.split, it.end) >= .5
            }
            fun support(score: (Path) -> Double) =
                compatible.map(score).sortedDescending().getOrNull(required - 1) ?: .0
            p.copy(prefix = support { it.prefix }, suffix = support { it.suffix })
        }.maxByOrNull { it.score }
    }

    fun analyze(audio: FloatArray, templates: Map<VoiceWakeAddress, List<WakeTrajectory>>,
                log: JSONObject): Result? {
        val trace = JSONObject()
        log.put("motion", trace)
        fun skip(reason: String): Result? { trace.put("status", reason); return null }
        if (templates.isEmpty()) return skip("no_timing_templates")
        val query = WakeTrajectoryDsp.extract(audio) ?: return skip("insufficient_signal")
        val search = Search(frames(query))
        val ranks = templates.mapNotNull { (name, takes) ->
            if (takes.size !in 1..5 || takes.any { runCatching { it.validate() }.isFailure })
                return@mapNotNull null
            val paths = takes.mapNotNull { take ->
                val ref = frames(take)
                search.align(ref, boundary(ref, name))
            }
            consensus(paths, takes.size / 2 + 1)?.let { Candidate(name, it, takes.size) }
        }.sortedByDescending { it.path.score }
        val best = ranks.firstOrNull() ?: return skip("no_complete_alignment")
        val p = best.path
        val margin = p.score - (ranks.getOrNull(1)?.path?.score ?: .0)
        val prefixMargin = p.prefix - (ranks.drop(1).maxOfOrNull { it.path.prefix } ?: .0)
        val threshold = if (ranks.size == 1) SINGLE_NAME_PREFIX else MIN_PREFIX
        val clear = p.prefix >= threshold && prefixMargin >= MIN_PREFIX_MARGIN
        val strong = clear && p.suffix >= MIN_SUFFIX && p.score >= MIN_SCORE && margin >= MIN_MARGIN
        val result = Result(best.name, p.start * HOP, minOf(audio.size, p.end * HOP), p.split * HOP,
            p.score, margin, p.prefix, p.suffix, strong, clear)
        val scores = JSONArray()
        for (candidate in ranks) scores.put(JSONObject().put("phrase", candidate.name.displayName)
            .put("takes", candidate.count).put("score", candidate.path.score)
            .put("prefix", candidate.path.prefix).put("suffix", candidate.path.suffix))
        trace.put("scores", scores).put("phrase", result.name.displayName)
            .put("startSample", result.start).put("endSample", result.end).put("splitSample", result.split)
            .put("referenceMs", p.referenceLength * 16).put("durationRatio", (p.end - p.start).toDouble() / p.referenceLength)
            .put("margin", margin).put("prefixMargin", prefixMargin).put("prefixMinimum", threshold)
            .put("prefixMarginMinimum", MIN_PREFIX_MARGIN).put("scoreMinimum", MIN_SCORE)
            .put("suffixMinimum", MIN_SUFFIX).put("marginMinimum", MIN_MARGIN)
            .put("prefixClear", clear).put("strong", strong)
            .put("status", when {
                p.prefix < threshold -> "weak_prefix"
                !clear -> "ambiguous_prefix"
                p.suffix < MIN_SUFFIX -> "weak_suffix"
                !strong -> "weak_or_ambiguous_match"
                else -> "localized"
            })
        return result
    }
}
