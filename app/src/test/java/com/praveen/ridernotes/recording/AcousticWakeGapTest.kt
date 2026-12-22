package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.WakeWord
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

class AcousticWakeGapTest {
    private val hop = 320
    private val start = 6 * hop
    private val endFirst = start + 14 * hop
    private val beginLast = endFirst + 12 * hop

    // Broad harmonics with a repeatable pitch period. The between-word
    // sound has its own independent waveform and an adjustable level.
    private fun sample(gap: Int = 12, middle: Float = .012f, last: Float = .10f,
                       pitched: Boolean = true): FloatArray {
        val rng = Random(107)
        val wave = FloatArray(100) { rng.nextFloat() - .5f }
        val resume = endFirst + gap * hop
        return FloatArray(resume + 28 * hop) { i ->
            val value = if (pitched) wave[i % wave.size] else rng.nextFloat() - .5f
            when {
                i < start -> 0f
                i < endFirst -> .1f * value
                i < resume -> (rng.nextFloat() - .5f) * middle
                i < resume + 18 * hop -> last * value
                else -> 0f
            }
        }
    }

    private fun trial(raw: FloatArray = sample(), audio: FloatArray = raw, words: String = "",
                      other: FloatArray? = null, lag: Double? = null, endpoint: Boolean = true,
                      early: Boolean = false): FloatArray? =
        AcousticWakeGap.recover(WakeEnhancementWindow.Clip(raw, other,
            if (other == null) 0 else 6, endpoint, early = early), audio, words, lag)

    @Test fun failedTextCanOnlyProposeFreshAudioWithBothEdgesAndAShortPause() {
        val raw = sample()
        val previous = raw.copyOf()
        val joined = trial(raw)!!
        val cut = endFirst + 2 * hop
        assertEquals(raw.size - 8 * hop + 880, joined.size)
        assertTrue((cut until cut + 880).all { joined[it] == 0f })
        assertEquals(raw[start + 3], joined[start + 3], 0f)
        assertEquals(raw[beginLast + 100], joined[cut + 880 + 2 * hop + 100], 0f)
        assertEquals(raw.last(), joined.last(), 0f)
        joined.fill(0f)
        assertArrayEquals(previous, raw, 0f)
        assertNotNull(trial(words = "They NOTES"))
        assertNotNull(trial(words = "HE NOTICE"))
        assertNotNull(trial(words = "notes"))
    }

    @Test fun onlyOriginalVoicedRegionsSupplyLevelEvidenceForARecoveredWake() {
        val raw = sample()
        val clip = WakeEnhancementWindow.Clip(raw, null, 0, endpoint = true)
        val recovered = checkNotNull(AcousticWakeGap.recoverCandidate(clip, raw, "", null))
        assertEquals(TimedWakeWords(listOf(
            WakeWord("hey", start, endFirst), WakeWord("notes", beginLast, beginLast + 18 * hop)
        ), raw.size), recovered.levelTiming)
        recovered.audio.fill(0f)
    }

    @Test fun stereoRequiresBothVoicedPartsOnOneBeamAndTheGapElsewhere() {
        val raw = sample()
        fun channel(extra: Int = -3, last: Int = 3) = FloatArray(raw.size) { i ->
            val delay = if (i < endFirst) 3 else if (i < beginLast) extra else last
            raw.getOrNull(i - delay) ?: 0f
        }
        assertNotNull(trial(raw, other = channel(), lag = 3.0))
        assertNull(trial(raw, other = channel(), lag = -3.0))
        assertNull(trial(raw, other = channel(), lag = null))
        assertNull(trial(raw, other = channel(last = -3), lag = 3.0))
        assertNull(trial(raw, other = channel(extra = 3), lag = 3.0))
        assertNull(trial(raw, other = raw.copyOf(), lag = 3.0))
        assertNull(trial(raw, other = channel().also { it.fill(0f, endFirst, beginLast) }, lag = 3.0))
        assertNull(trial(raw, lag = 3.0))
    }

    @Test fun rejectsSilenceNoiseImbalanceHiddenThirdWordsAndAmbiguousSpeech() {
        assertNull(trial(sample(middle = 0f)))
        assertNull(trial(sample(middle = .06f)))
        assertNull(trial(sample(middle = .10f), audio = sample()))
        assertNull(trial(sample(last = .02f)))
        assertNull(trial(sample(pitched = false)))
        assertNull(trial(sample().also { it.fill(.1f, start, endFirst) }))
        assertNull(trial(sample().also { it[200] = Float.NaN }))
        assertNull(trial(sample() + sample()))
        assertNull(trial(sample(), audio = sample(gap = 13)))
        for (gap in listOf(0, 5, 21, 24, 32)) assertNull("gap $gap", trial(sample(gap = gap)))
        for (gap in listOf(6, 20)) assertNotNull("gap $gap", trial(sample(gap = gap)))
    }

    @Test fun weakConsonantsEitherSideOfQuietFramesDoNotExtendTheInterruption() {
        val raw = sample(gap = 24)
        val next = endFirst + 24 * hop
        // A 320 ms intrusion with a low-energy shoulder at each end.
        raw.fill(0f, endFirst + 2 * hop, endFirst + 4 * hop)
        assertNull(trial(raw))
        raw.fill(0f, next - 4 * hop, next - 2 * hop)
        assertNotNull(trial(raw))
    }

    @Test fun aRollingSliceEarlyTrialOrMeaningfulTranscriptNeverPermitsDeletion() {
        assertNull(trial(endpoint = false))
        assertNull(trial(early = true))
        for (words in listOf("no", "not", "don't", "hey no notes", "hey not notes", "pause", "record",
            "hey uh notes", "hey stop notes", "take notes", "he knows", "hey notes exit", "hey hey",
            "hey notes hey notes", "Panda notes", "hey back", "HE -10", "never", "no!")) {
            assertNull(words, trial(words = words))
        }
    }
}
