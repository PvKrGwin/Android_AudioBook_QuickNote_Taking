package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeWord
import kotlin.math.abs
import kotlin.math.sqrt
import java.util.Locale

/** Last-resort proposal on one complete 16 kHz phone endpoint. It never
 * authorizes a wake. The caller must rerun the exact Hey Notes keyword,
 * enrolled voice and spectral gates and then clear the returned PCM. */
internal object AcousticWakeGap {
    private const val HOP = 320 // 20 ms
    private const val PAUSE = 880 // 55 ms
    private val spaces = Regex("\\s+")
    // Restrict even a failed transcription to blank or short plausible
    // fragments. No arbitrary middle words, negative phrases or commands.
    private val fragments = buildSet {
        add("")
        val endings = listOf("notes", "note", "notice", "noticed")
        addAll(endings)
        for (start in listOf("hey", "he", "they")) {
            add(start)
            for (end in endings) add("$start $end")
        }
    }

    fun recover(clip: WakeEnhancementWindow.Clip, audio: FloatArray, words: String,
                beamLag: Double?): FloatArray? = recoverCandidate(clip, audio, words, beamLag)?.audio

    fun recoverCandidate(clip: WakeEnhancementWindow.Clip, audio: FloatArray, words: String,
                         beamLag: Double?): InterruptedWake.Candidate? {
        val raw = clip.primary
        if (!clip.endpoint || clip.early || clip.expectedGroup != null ||
            words.length > 40 || words.trim().lowercase(Locale.ROOT).replace(spaces, " ") !in fragments ||
            audio.size !in 8_000..48_000 || raw.size != audio.size ||
            raw.any { it !in -1f..1f } || audio.any { it !in -1f..1f }) return null
        val power = levels(audio)
        val gate = maxOf(6.31e-6, power.maxOrNull()!! * .10)
        val peaks = power.indices.filter { power[it] >= gate }
        // Exactly two runs. Bridge only short within-syllable dips.
        val split = (1 until peaks.size).singleOrNull { peaks[it] - peaks[it - 1] > 6 } ?: return null
        if (split < 6 || peaks.size - split < 6) return null
        val first = peaks.first()..peaks[split - 1]
        val last = peaks[split]..peaks.last()
        if (first.count() > 33 || last.count() > 38 || last.last - first.first >= 80 ||
            first.first > 32 || power.lastIndex - last.last > 42) return null
        // Keep weak consonant shoulders with their respective word.
        val trim = minOf(2, (last.first - first.last - 7) / 2)
        val gap = (first.last + 1 + trim)..(last.first - 1 - trim)
        if (gap.count() !in 6..20) return null
        val excess = last.first - first.last - 21
        if (excess > 0) {
            // A fading consonant can precede a *quieter* frame, so merely
            // counting consecutive quiet frames from the loud vowel would
            // mistake that consonant for part of the interruption. Require
            // a deep trough within 80 ms of each shoulder credited. A
            // continuously audible gap over 400 ms is still ineligible.
            val quiet = gap.maxOf { power[it] } * .04
            val leftShoulder = (1..4).any { power[first.last + it] < quiet }
            val rightShoulder = (1..4).any { power[last.first - it] < quiet }
            val padding = (if (leftShoulder) trim else 0) + (if (rightShoulder) trim else 0)
            if (padding < excess) return null
        }
        val other = clip.other
        if (!balanced(power, first, last, gap, requireDip = true) ||
            !balanced(levels(raw), first, last, gap, requireDip = other == null) ||
            !voiced(audio, first) || !voiced(audio, last)) return null
        if (other == null) {
            if (beamLag != null || clip.maxLag != 0 || clip.preferOther) return null
        } else {
            if (other.size != raw.size || other.any { it !in -1f..1f } ||
                clip.maxLag !in 1..16 || beamLag == null || !beamLag.isFinite() ||
                abs(beamLag) > clip.maxLag) return null
            fun lag(frames: IntRange): Double? {
                val start = frames.first * HOP
                val stop = (frames.last + 1) * HOP
                val a = raw.copyOfRange(start, stop)
                val b = other.copyOfRange(start, stop)
                return try { WakeWordDirection.lag(a, b, clip.maxLag) }
                finally { a.fill(0f); b.fill(0f) }
            }
            val a = lag(first) ?: return null
            val b = lag(last) ?: return null
            val x = lag(gap) ?: return null
            if (abs(a - b) > .75 || abs(a - beamLag) > .75 || abs(b - beamLag) > .75 ||
                abs(a - x) < 2.0 || abs(b - x) < 2.0) return null
        }
        val cut = gap.first * HOP
        val resume = (gap.last + 1) * HOP
        val joined = FloatArray(cut + PAUSE + audio.size - resume)
        audio.copyInto(joined, 0, 0, cut)
        audio.copyInto(joined, cut + PAUSE, resume)
        val taper = if (trim > 0) HOP * trim else 80
        for (i in 0 until taper) {
            val gain = i.toFloat() / (taper - 1)
            joined[cut - 1 - i] *= gain
            joined[cut + PAUSE + i] *= gain
        }
        val anchors = TimedWakeWords(listOf(
            WakeWord("hey", first.first * HOP, (first.last + 1) * HOP),
            WakeWord("notes", last.first * HOP, (last.last + 1) * HOP)
        ), audio.size)
        return InterruptedWake.Candidate(VoiceWakeAddress.HEY, joined, "Two voiced regions · quieter gap", anchors)
    }

    private fun levels(pcm: FloatArray) = DoubleArray(pcm.size / HOP) { frame ->
        var sum = 0.0
        var square = 0.0
        for (i in frame * HOP until (frame + 1) * HOP) {
            val x = pcm[i].toDouble()
            sum += x
            square += x * x
        }
        val mean = sum / HOP
        (square / HOP - mean * mean).coerceAtLeast(0.0)
    }

    private fun balanced(p: DoubleArray, first: IntRange, last: IntRange, gap: IntRange,
                         requireDip: Boolean): Boolean {
        val a = first.sumOf { p[it] } / first.count()
        val b = last.sumOf { p[it] } / last.count()
        val low = minOf(a, b)
        if (low < 6.31e-6 || maxOf(a, b) > 5 * low) return false
        // Do not repair ordinary silence. Require a real interruption,
        // well below both words in the selected beam or mono signal.
        if (gap.count { p[it] >= maxOf(1e-7, low * .0016) } < 3) return false
        return !requireDip || (gap.maxOf { p[it] } < low * .20 &&
            gap.sumOf { p[it] } / gap.count() < low * .063)
    }

    // At least two independent 40 ms windows must show pitch periodicity
    // in the speech band. DC and isolated peaks cannot supply voicing.
    private fun voiced(x: FloatArray, frames: IntRange): Boolean {
        var voiced = 0
        for (frame in frames.first until frames.last step 2) {
            val start = frame * HOP
            val end = start + 2 * HOP
            var mean = 0.0
            for (i in start until end) mean += x[i]
            mean /= 2 * HOP
            for (delay in 40..228 step 2) {
                var xx = 0.0
                var xy = 0.0
                var yy = 0.0
                for (i in start + delay until end) {
                    val a = x[i] - mean
                    val b = x[i - delay] - mean
                    xx += a * a
                    xy += a * b
                    yy += b * b
                }
                if (minOf(xx, yy) > .002 && xy > .55 * sqrt(xx * yy)) {
                    if (++voiced >= 2) return true
                    break
                }
            }
        }
        return false
    }
}
