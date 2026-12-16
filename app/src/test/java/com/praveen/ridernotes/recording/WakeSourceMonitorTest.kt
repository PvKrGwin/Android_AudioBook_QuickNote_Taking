package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.WakeWord
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

class WakeSourceMonitorTest {
    private val words = TimedWakeWords(listOf(WakeWord("HEY", 0, 6400),
        WakeWord("NOTES", 6400, 12800)), 12800)

    @Test fun delayedTranscriptUsesItsOriginalStereoFrameAcrossRingWrap() {
        val history = WakeSourceBuffer(Any(), 6)
        fun add(count: Int, level: Int) = history.append(
            ShortArray(count) { level.toShort() }, ShortArray(count) { (-level).toShort() }, count)
        add(108000, 30)
        add(6400, 100)
        add(6400, 500)
        val frame = history.end
        add(36000, 700)
        val pair = history.parts(frame, words)
        assertEquals(2, pair.size)
        assertTrue(pair[0].first.all { it == 100 / 32768f })
        assertTrue(pair[1].other!!.all { it == -500 / 32768f })
        add(80000, 900)
        assertTrue(history.parts(frame, words).isEmpty())
        pair.forEach { it.clear() }
        assertTrue(pair.all { it.first.all { value -> value == 0f } && it.other!!.all { value -> value == 0f } })
    }

    @Test fun missingHistoryOverlapsAndResetsNeverJoinTwoUtterances() {
        val history = WakeSourceBuffer(Any(), 0)
        val input = ShortArray(6400) { 200 }
        history.append(input, null, input.size)
        assertTrue(history.parts(history.end, words).isEmpty())
        history.append(input, null, input.size)
        val marker = history.end
        assertEquals(2, history.parts(marker, words).size)
        val overlap = words.copy(words = listOf(WakeWord("A", 0, 7500), WakeWord("B", 6400, 12800)))
        assertTrue(history.parts(marker, overlap).isEmpty())
        assertTrue(history.parts(marker + 1, words).isEmpty())
        assertTrue(history.parts(marker, words.copy(words = words.words.take(1))).isEmpty())
        history.clear()
        assertTrue(history.parts(marker, words).isEmpty())
    }

    @Test fun monoReportsOnlyVoiceSimilarityAndClearsTemporaryVectors() {
        val history = WakeSourceBuffer(Any(), 0)
        history.append(ShortArray(12800) { 200 }, null, 12800)
        val parts = history.parts(history.end, words)
        val vectors = mutableListOf<FloatArray>()
        val report = WakeSourceComparison.describe(parts, 0) {
            floatArrayOf(.6f, .8f).also { vector -> vectors.add(vector) }
        }
        assertTrue(report.contains("HEY → NOTES"))
        assertTrue(report.contains("Similar voice (1.00)"))
        assertFalse(report.contains("direction", ignoreCase = true))
        assertEquals(2, vectors.size)
        assertTrue(vectors.all { it.all { x -> x == 0f } })
        assertTrue(WakeSourceComparison.describe(parts, 0, null).contains("Source unclear"))
    }

    @Test fun similarDirectionCanAccompanyAChangeInVoice() {
        val rng = Random(34)
        fun part(name: String): WakeSourceBuffer.Part {
            val left = FloatArray(8000) { rng.nextFloat() - .5f }
            return WakeSourceBuffer.Part(name, left, FloatArray(left.size) { i -> left.getOrNull(i - 3) ?: 0f })
        }
        val parts = listOf(part("FIRST"), part("SECOND"))
        val report = WakeSourceComparison.describe(parts, 6) {
            if (it === parts[0].first) floatArrayOf(1f, 0f) else floatArrayOf(0f, 1f)
        }
        assertTrue(report.contains("Similar direction"))
        assertTrue(report.contains("Possible voice change"))
    }

    @Test fun weakEvidenceCannotClaimASpeakerChange() {
        assertEquals("Voice unclear", WakeSourceComparison.voice(null, 8000))
        assertEquals("Voice unclear", WakeSourceComparison.voice(Double.NaN, 8000))
        assertEquals("Voice unclear", WakeSourceComparison.voice(.95, 4000))
        assertTrue(WakeSourceComparison.voice(.10, 5600).startsWith("Voice unclear"))
        assertTrue(WakeSourceComparison.voice(.48, 9600).startsWith("Voice unclear"))
        val short = List(2) { WakeSourceBuffer.Part("SHORT", FloatArray(4400), null) }
        val report = WakeSourceComparison.describe(short, 0) { error("Short word reached the speaker model") }
        assertTrue(report.endsWith("Voice unclear"))
    }
}
