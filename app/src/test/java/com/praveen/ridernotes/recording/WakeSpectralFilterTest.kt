package com.praveen.ridernotes.recording

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeSpectralFilterTest {
    private fun tone(index: Int, hz: Int) = sin(2.0 * PI * hz * index / 16_000)

    private fun projection(pcm: FloatArray, hz: Int, span: IntRange): Double =
        abs(span.sumOf { pcm[it] * tone(it, hz) })

    @Test fun singleChannelPersistentHumIsReducedWhileIntermittentToneSurvives() {
        val active = 4_000 until 12_000
        val mix = FloatArray(16_037) { i ->
            (.2 * tone(i, 250) + if (i in active) .15 * tone(i, 1500) else 0.0).toFloat()
        }
        val original = mix.copyOf()
        val enhanced = WakeSpectralFilter.enhance(mix)
        assertNotSame(mix, enhanced)
        assertArrayEquals(original, mix, 0f)
        assertEquals(mix.size, enhanced.size)
        assertTrue(projection(enhanced, 250, active) < .60 * projection(mix, 250, active))
        assertTrue(projection(enhanced, 1500, active) > .85 * projection(mix, 1500, active))
        val quieter = WakeSpectralFilter.enhance(FloatArray(mix.size) { mix[it] * .125f })
        assertArrayEquals(FloatArray(mix.size) { enhanced[it] * .125f }, quieter, .00001f)
    }

    @Test fun sameBinEnergyRiseRestoresGainWithoutClaimingToSeparateTwoVoices() {
        val mix = FloatArray(16_000) { i ->
            (tone(i, 440) * if (i in 4_000 until 12_000) .35 else .11).toFloat()
        }
        val enhanced = WakeSpectralFilter.enhance(mix)
        val steady = 500 until 3_500
        val rising = 5_000 until 11_000
        assertTrue(projection(enhanced, 440, steady) < .60 * projection(mix, 440, steady))
        assertTrue(projection(enhanced, 440, rising) > .80 * projection(mix, 440, rising))
    }

    @Test fun overlapAddPreservesCandidateEdgesAndDoesNotShiftAudio() {
        val edges = FloatArray(16_037) { i ->
            when {
                i < 1_600 -> (.3 * tone(i, 440)).toFloat()
                i >= 14_000 -> (.4 * tone(i, 1000)).toFloat()
                else -> 0f
            }
        }
        assertArrayEquals(edges, WakeSpectralFilter.enhance(edges), .00001f)
    }

    @Test fun silenceInvalidAndOutOfWindowInputsRemainBoundedAndIndependent() {
        for (size in listOf(0, 100, 3_200, 64_000, 64_001)) {
            val silence = FloatArray(size)
            val result = WakeSpectralFilter.enhance(silence)
            assertNotSame(silence, result)
            assertArrayEquals(silence, result, 0f)
        }
        val invalid = FloatArray(4_000) { if (it % 2 == 0) Float.NaN else 2f }
        val result = WakeSpectralFilter.enhance(invalid)
        assertTrue(result.all { it.isFinite() && it in -1f..1f })
        assertTrue(invalid.first().isNaN())
        assertEquals(2f, invalid[1], 0f)
    }
}
