package com.praveen.ridernotes.voice

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class WakeTrajectoryTest {
    private val dsp = WakeTrajectoryDsp
    private fun tone(i: Int, hz: Int) = sin(2 * PI * i * hz / 16_000)
    private fun syllables(n: Int = 3_200, level: Double = .05, reverse: Boolean = false): FloatArray {
        val notes = intArrayOf(156, 625, 1875, 3438)
        return FloatArray(n * notes.size) { i ->
            val band = if (reverse) notes.lastIndex - i / n else i / n
            val env = sin(PI * (i % n) / n)
            (level * env * tone(i, notes[band])).toFloat()
        }
    }

    @Test fun trajectoryIsCompactAndBounded() {
        assertNull(dsp.extract(FloatArray(16_000)))
        assertNull(dsp.extract(FloatArray(16_000) { .5f }))
        assertNull(dsp.extract(syllables().also { it[312] = Float.NaN }))
        assertNull(dsp.extract(syllables().also { it[179] = 1.01f }))
        assertNull(dsp.extract(syllables().copyOf(3_199)))
        assertNull(dsp.extract(syllables().copyOf(64_001)))
        for (size in listOf(3_200, 3_201, 16_037, 64_000)) {
            val template = requireNotNull(dsp.extract(syllables().copyOf(size)))
            template.validate()
            assertEquals((size + 255) / 256, template.frames.size)
            assertTrue(template.frames.all { it.size == 12 && it.all { x -> x in 0..255 } })
        }
    }

    @Test fun subsequenceAlignmentTracksQuietStretchedPhraseAndRejectsReorderedBands() {
        val training = List(5) { requireNotNull(dsp.extract(syllables(n = 3100 + it * 50))) }
        val phrase = syllables(n = 4_000, level = .002)
        val before = 6_400
        val mixed = FloatArray(before) { (.002 * tone(it, 1060)).toFloat() } + phrase +
            FloatArray(5_000) { (.003 * tone(it, 2700)).toFloat() }
        val match = requireNotNull(dsp.match(mixed, training))
        assertTrue("start = ${match.start}", abs(match.start - before) <= 1024)
        assertTrue("end = ${match.endExclusive}", abs(match.endExclusive - before - phrase.size) <= 1024)
        assertTrue("score = ${match.score}", match.score > .70)
        val other = requireNotNull(dsp.match(syllables(reverse = true), training))
        assertTrue(other.score + .20 < match.score)
        val exact = requireNotNull(dsp.match(syllables(), listOf(training[2])))
        assertEquals(1.0, exact.score, .0001)
    }

    @Test fun maskAddsEnergyToExpectedBandsAndPreservesSamplesOutsideMatch() {
        val phrase = syllables(level = .01)
        val template = requireNotNull(dsp.extract(phrase))
        val before = 4096
        val audio = FloatArray(before + phrase.size + 4501) { i ->
            (phrase.getOrElse(i - before) { 0f } + .001 * tone(i, 6000)).toFloat()
        }
        val original = audio.copyOf()
        val match = requireNotNull(dsp.match(audio, listOf(template)))
        val out = dsp.enhance(audio, match, 18.0)
        assertArrayEquals(original, audio, 0f)
        assertNotSame(audio, out)
        assertEquals(audio.size, out.size)
        assertTrue((0 until match.start).all { audio[it] == out[it] })
        assertTrue((match.endExclusive until out.size).all { audio[it] == out[it] })
        fun component(pcm: FloatArray, hz: Int) =
            abs((before + 3600 until before + 6000).sumOf { pcm[it] * tone(it, hz) })
        assertTrue(component(out, 625) > 3 * component(audio, 625))
        assertTrue(component(out, 6000) < 1.8 * component(audio, 6000))
        assertArrayEquals(audio, dsp.enhance(audio, match, 0.0), 0f)
        assertArrayEquals(out, dsp.enhance(audio, match, 80.0), 0f)
    }

    @Test fun guardHeadroomAndRequireUsableTemplates() {
        val loud = syllables(level = .85)
        val template = requireNotNull(dsp.extract(loud))
        assertNull(dsp.match(loud, emptyList()))
        assertNull(dsp.match(loud, List(6) { template }))
        assertNull(dsp.match(loud.copyOf(3_200), listOf(template)))
        val match = requireNotNull(dsp.match(loud, listOf(template)))
        val out = dsp.enhance(loud, match, 18.0)
        assertTrue(out.all { it.isFinite() && abs(it) <= .950001f })
        assertArrayEquals(loud, dsp.enhance(loud, match, Double.NaN), 0f)
    }
}
