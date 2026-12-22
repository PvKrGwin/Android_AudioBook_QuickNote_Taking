package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeWord
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

class InterruptedWakeTest {
    private val timing = TimedWakeWords(listOf(WakeWord("HEY", 0, 4_800),
        WakeWord("WELL", 4_800, 8_000), WakeWord("NOTES", 8_000, 14_400)), 14_400)

    private fun signal(gap: Float = .01f, last: Float = .1f): FloatArray {
        val rng = Random(134)
        return FloatArray(timing.samples) { i ->
            val scale = if (i < 4_800) .1f else if (i < 8_000) gap else last
            (rng.nextFloat() - .5f) * scale
        }
    }

    private fun stereo(first: FloatArray, gap: Int = -3, last: Int = 3) =
        FloatArray(first.size) { i ->
            val delay = if (i < 4_800) 3 else if (i < 8_000) gap else last
            first.getOrNull(i - delay) ?: 0f
        }

    private fun propose(
        raw: FloatArray = signal(), second: FloatArray? = null, audio: FloatArray = raw,
        beam: Double? = null, timed: TimedWakeWords? = timing,
        words: String = timed?.words?.joinToString(" ") { it.text }.orEmpty(),
        endpoint: Boolean = true, early: Boolean = false
    ) = InterruptedWake.recover(WakeEnhancementWindow.Clip(raw, second,
        if (second == null) 0 else 6, endpoint, early = early), audio, words, timed, beam)

    @Test fun oneQuietFillerYieldsFreshTaperedAudioFromTheTwoWordsOnly() {
        val raw = signal()
        val previous = raw.copyOf()
        val filtered = FloatArray(raw.size) { raw[it] * .7f }
        val result = propose(raw, audio = filtered, words = "  hey   well NOTES  ")!!
        assertEquals(VoiceWakeAddress.HEY, result.address)
        assertTrue(result.detail.contains("Mono"))
        assertEquals(11_200, result.audio.size)
        assertEquals(filtered[800], result.audio[800], 0f)
        assertEquals(0f, result.audio[4_799], 0f)
        assertEquals(0f, result.audio[4_800], 0f)
        assertEquals(filtered[8_800], result.audio[5_600], 0f)
        result.audio.fill(0f)
        assertArrayEquals(previous, raw, 0f)
        assertTrue(filtered.any { it != 0f })
    }

    @Test fun matchingSidesAndAnIndependentMiddleDirectionRequireTheRightBeam() {
        val raw = signal(gap = .14f)
        val other = stereo(raw)
        assertNotNull(propose(raw, other, beam = 3.1))
        assertNull(propose(raw, other, beam = -3.0))
        assertNull(propose(raw, other, beam = null))
        assertNull(propose(raw, other, beam = Double.NaN))
        assertNull(propose(raw, stereo(raw, last = -3), beam = 3.0))
        assertNull(propose(raw, stereo(raw, gap = 3), beam = 3.0))
        assertNull(propose(raw, raw.copyOf(), beam = 3.0))
        assertNull(propose(raw, other.copyOf(8_000), beam = 3.0))
        assertNull(propose(raw, other.also { it.fill(0f, 4_800, 8_000) }, beam = 3.0))
        assertNull(propose(beam = 3.0))
    }

    @Test fun loudMiddleCannotBeHiddenByFilteringAndBothWordsNeedSustainedSignal() {
        val loud = signal(gap = .1f)
        assertNull(propose(raw = loud))
        assertNull(propose(raw = loud, audio = signal()))
        assertNull(propose(audio = loud))
        assertNull(propose(signal(gap = 0f)))
        assertNull(propose(signal(last = .01f)))
        assertNull(propose(signal().also { it.fill(.2f, 0, 4_800) }))
        assertNull(propose(signal().also { it.fill(0f, 0, 4_800); it[600] = .9f }))
        assertNull(propose(signal().also { it[1] = Float.NaN }))
        assertNull(propose(audio = signal().also { it[10] = Float.NEGATIVE_INFINITY }))
    }

    @Test fun canonicalPandaAndRiderWorkButNegativesCommandsAndArbitraryEditsAreNeverDropped() {
        fun change(i: Int, name: String) = timing.copy(words = timing.words.mapIndexed { k, w ->
            if (i == k) w.copy(text = name) else w
        })
        assertEquals(VoiceWakeAddress.PANDA, propose(timed = change(0, "Panda"))!!.address)
        assertEquals(VoiceWakeAddress.RIDER, propose(timed = change(0, "RIDER"))!!.address)
        assertNull(propose(timed = change(0, "writer")))
        assertNull(propose(timed = change(2, "nodes")))
        for (middle in listOf("no", "not", "don't", "cancel", "Stop", "stop!", "never",
            "play", "bag", "Panda", "exit", "open", "take", "more", "delete", "my", "one",
            "volume", "5", "hey", "my uh", "oh-no", "café", "your")) {
            assertNull(middle, propose(timed = change(1, middle)))
        }
        assertNull(propose(words = "hey no notes"))
        assertNull(propose(words = "hey well notes pause"))
        assertNull(propose(words = "hey notes"))
    }

    @Test fun invalidMissingStaleAndOverlappingTimesCannotCreateAProposal() {
        assertNull(propose(timed = null))
        assertNull(propose(timed = timing.copy(samples = timing.samples + 1)))
        assertNull(propose(early = true, endpoint = false))
        assertNull(propose(audio = signal().copyOf(10_000)))
        val (first, mid, last) = timing.words
        for (bad in listOf(listOf(first.copy(from = -1), mid, last),
            listOf(first, mid.copy(from = 4_799), last), listOf(first, mid, last.copy(until = 14_401)),
            listOf(first, mid.copy(until = 4_810), last), listOf(first.copy(until = 2_900), mid, last),
            listOf(first, last), listOf(first, mid, mid, last))) {
            assertNull(propose(timed = timing.copy(words = bad)))
        }
        val late = signal().copyOf(28_000)
        assertNull(propose(raw = late, timed = timing.copy(samples = late.size)))
    }

    @Test fun onlyASingleRecentWakeAtTheEndOfRollingSpeechQualifies() {
        fun rolling(prefix: String, tail: Int = 1_600, endpoint: Boolean = false): InterruptedWake.Candidate? {
            val n = 48_000
            val start = n - tail - timing.samples
            val raw = FloatArray(n)
            signal().copyInto(raw, start)
            val earlier = prefix.split(' ').mapIndexed { i, t -> WakeWord(t, i * 3_200, (i + 1) * 3_200) }
            val now = timing.words.map { it.copy(from = start + it.from, until = start + it.until) }
            return propose(raw, timed = TimedWakeWords(earlier + now, n), endpoint = endpoint)
        }
        val recovered = checkNotNull(rolling("the weather"))
        assertEquals(TimedWakeWords(listOf(
            WakeWord("HEY", 32_000, 36_800), WakeWord("NOTES", 40_000, 46_400)
        ), 48_000), recovered.levelTiming)
        recovered.audio.fill(0f)
        assertNull(rolling("the weather", tail = 8_000))
        assertNull(rolling("the weather", endpoint = true))
        for (prefix in listOf("hey well notes", "pause", "rider", "no", "exit", "stop", "back",
            "song up", "please dont", "do not", "take notes", "panda", "eggs it")) {
            assertNull(prefix, rolling(prefix))
        }
    }
}
