package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.VoiceCommand
import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeWord
import java.util.Locale
import kotlin.math.abs

/**
 * A proposal for a fresh keyword and enrolled-voice check, never an admission.
 * The worker owns and clears the returned PCM. Only a single clip can supply it.
 * Decoder word edges are approximate, so refuse uncertain boundaries and keep
 * the original detector independent of this optional fallback.
 */
internal object InterruptedWake {
    /** Level checks use the original timeline, before joining or tapering words. */
    data class Candidate(val address: VoiceWakeAddress, val audio: FloatArray, val detail: String,
                         val levelTiming: TimedWakeWords)

    private const val FRAME = 320 // 20 ms at 16 kHz
    private const val FADE = 80  // 5 ms
    private val spaces = Regex("\\s+")
    private val token = Regex("[a-z]{1,20}(?:-[a-z]{1,12})?")

    // Never delete arbitrary text, even when it came from a different bearing.
    // Excludes imperatives, possessives, negations, numbers and wake aliases.
    private val fillers = setOf("ah", "oh", "uh", "um", "umm", "uhh", "er", "erm", "eh",
        "hm", "hmm", "huh", "ooh", "wow", "well", "yeah", "okay", "ok", "so", "then")
    private val blocked = VoiceWakeAddress.entries.flatMap { it.spokenNames }.flatMap { it.split(' ') }.toSet() +
        VoiceWakeAddress.noteVariants + setOf("chit-chat", "tik-tik", "no", "never", "not", "none",
            "nothing", "dont", "cannot", "cant", "wont", "without", "cancel", "ignore", "skip",
            "delete", "remove", "disable", "enable", "open", "close", "volume", "sound", "take")

    fun recover(clip: WakeEnhancementWindow.Clip, audio: FloatArray, words: String,
                timing: TimedWakeWords?, beamLag: Double?): Candidate? {
        val n = audio.size
        if (clip.early || clip.expectedGroup != null || timing == null || n !in 7_680..48_000 ||
            clip.primary.size != n || timing.samples != n || words.length !in 1..160 ||
            timing.words.size !in 3..10) return null
        val timed = timing.words
        val text = words.trim().lowercase(Locale.ROOT).split(spaces)
        if (timed.size != text.size || text.any { !token.matches(it) } ||
            timed.indices.any { i ->
                val part = timed[i]
                !part.text.equals(text[i], ignoreCase = true) || part.from < 0 ||
                    part.until <= part.from || part.until > n ||
                    (i > 0 && part.from < timed[i - 1].until)
            }) return null

        // A rolling clip may contain earlier conversation, but its latest
        // three words must be the one and only possible interrupted wake.
        val lead = text.dropLast(3)
        if (clip.endpoint && lead.isNotEmpty()) return null
        if (lead.any { it in blocked || '-' in it || VoiceCommand.parseAfterWake(it) != null ||
                VoiceCommand.parseRewindDuration(it) != null } ||
            lead.zipWithNext().any { (x, y) -> VoiceCommand.parseAfterWake("$x $y") != null }) return null
        val (name, filler, notes) = text.takeLast(3)
        if (notes != "notes" || filler !in fillers) return null
        val address = VoiceWakeAddress.entries.singleOrNull {
            val canonical = it.displayName.substringBefore(' ').lowercase(Locale.ROOT)
            name == canonical || name == canonical.replace("-", "")
        } ?: return null
        val (first, middle, last) = timed.takeLast(3)
        if (first.until - first.from !in 2_560..10_240 ||
            middle.until - middle.from !in 1_920..5_760 ||
            last.until - last.from !in 2_880..12_160 ||
            middle.from - first.until > 960 || last.from - middle.until > 960 ||
            last.from - first.until > 6_400 || last.until - first.from !in 7_680..24_000) return null
        if (clip.endpoint) {
            if (first.from > 9_600 || n - last.until > 9_600) return null
        } else if (n - last.until > 5_600 || n - first.from > 28_000) return null

        val other = clip.other
        if (audio.any { it !in -1f..1f } || clip.primary.any { it !in -1f..1f }) return null
        if (!plausible(clip.primary, first, middle, last, other == null) ||
            !plausible(audio, first, middle, last, other == null)) return null
        val reason = if (other == null) {
            if (beamLag != null || clip.maxLag != 0 || clip.preferOther) return null
            "Mono · quieter interruption"
        } else {
            if (clip.maxLag !in 1..16 || beamLag == null || !beamLag.isFinite() ||
                abs(beamLag) > clip.maxLag || other.size != n || other.any { it !in -1f..1f }) return null
            fun lag(part: WakeWord): Double? {
                val x = clip.primary.copyOfRange(part.from, part.until)
                val y = other.copyOfRange(part.from, part.until)
                return try { WakeWordDirection.lag(x, y, clip.maxLag) }
                finally { x.fill(0f); y.fill(0f) }
            }
            val a = lag(first) ?: return null
            val b = lag(last) ?: return null
            val extra = lag(middle) ?: return null
            if (abs(a - b) > .75 || abs(a - beamLag) > .75 || abs(b - beamLag) > .75 ||
                abs(a - extra) < 2.0 || abs(b - extra) < 2.0) return null
            "Two mics · different delay in the gap"
        }

        val split = first.until - first.from
        val joined = FloatArray(split + last.until - last.from)
        audio.copyInto(joined, 0, first.from, first.until)
        audio.copyInto(joined, split, last.from, last.until)
        for (i in 0 until FADE) {
            val gain = i.toFloat() / (FADE - 1)
            joined[split - 1 - i] *= gain
            joined[split + i] *= gain
        }
        return Candidate(address, joined, reason, timing.copy(words = listOf(first, last)))
    }

    private fun plausible(pcm: FloatArray, first: WakeWord, middle: WakeWord, last: WakeWord,
                          mono: Boolean): Boolean {
        // AC power in full frames rejects DC offsets and isolated impulses.
        // Both words need >= 120 ms of signal above -52 dBFS and broadly
        // similar levels. This is a quality screen, not proof of identity.
        fun power(from: Int): Double {
            var sum = 0.0
            var squares = 0.0
            for (i in from until from + FRAME) {
                val x = pcm[i].toDouble()
                sum += x
                squares += x * x
            }
            val mean = sum / FRAME
            return squares / FRAME - mean * mean
        }
        fun anchor(word: WakeWord): Double {
            var active = 0
            var total = 0.0
            for (start in word.from..(word.until - FRAME) step FRAME) {
                val level = power(start)
                if (level >= 6.31e-6) {
                    active++
                    total += level
                }
            }
            return if (active >= 6) total / active else 0.0
        }
        val a = anchor(first)
        val b = anchor(last)
        val lower = minOf(a, b)
        if (lower <= 0.0 || maxOf(a, b) > 5 * lower) return false
        if (!mono) return true
        // A single channel has no direction. Require genuine but much
        // quieter audio (at least 12 dB below both anchors) throughout.
        var active = 0
        for (start in middle.from..(middle.until - FRAME) step FRAME) {
            val level = power(start)
            if (level > .063 * lower) return false
            if (level >= 1e-7) active++
        }
        return active >= 2 && power(middle.until - FRAME) <= .063 * lower
    }
}
