package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.HandsFreeVoiceRange.ANY
import com.praveen.ridernotes.recording.HandsFreeVoiceRange.HIGHER
import com.praveen.ridernotes.recording.HandsFreeVoiceRange.LOWER
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreePitchFilterTest {
    private fun voiced(hz: Double, n: Int = 6_400, second: Double = 0.4): FloatArray =
        FloatArray(n) { i ->
            val phase = 2 * PI * hz * i / 16_000
            (0.10 * (sin(phase) + second * sin(phase * 2) + 0.2 * sin(phase * 3))).toFloat()
        }

    private fun accepts(input: FloatArray, range: HandsFreeVoiceRange) =
        HandsFreePitchFilter.evaluate(input, range).accepted

    private fun assertUncertain(input: FloatArray) {
        for (range in listOf(LOWER, HIGHER)) {
            val result = HandsFreePitchFilter.evaluate(input, range)
            assertTrue(result.detail, result.accepted && "passed through" in result.detail)
        }
    }

    @Test fun offAlwaysPassesAndNeitherSelectionMutatesTheClip() {
        val input = voiced(215.0)
        val copy = input.copyOf()
        assertTrue(accepts(input, ANY))
        assertTrue(accepts(input, HIGHER))
        assertFalse(accepts(input, LOWER))
        assertArrayEquals(copy, input, 0f)
    }

    @Test fun opposingPitchIsFilteredInBothDirectionsWithSilenceAndDcOffset() {
        for (hz in listOf(95.0, 121.0, 146.0, 180.0, 221.0, 294.0)) {
            val input = FloatArray(4_000) + voiced(hz) + FloatArray(5_000)
            for (i in input.indices) input[i] += 0.04f
            assertTrue(accepts(input, if (hz < 150) LOWER else HIGHER))
            assertFalse(accepts(input, if (hz < 150) HIGHER else LOWER))
        }
    }

    @Test fun loudSecondHarmonicDoesNotDoubleThePitch() {
        val input = voiced(118.0, second = 3.0)
        assertTrue(accepts(input, LOWER))
        assertFalse(accepts(input, HIGHER))
    }

    @Test fun modestNoiseAndIntonationDoNotDisableFiltering() {
        val random = Random(11)
        val input = voiced(202.0) + voiced(232.0) + voiced(195.0)
        for (i in input.indices) input[i] += (random.nextFloat() - 0.5f) * 0.05f
        assertFalse(accepts(input, LOWER))
        assertTrue(accepts(input, HIGHER))
    }

    @Test fun ambiguousPitchOrTwoVoicesDoNotExcludeTheCommand() {
        assertUncertain(voiced(160.0))
        assertUncertain(voiced(115.0) + voiced(220.0))
        assertUncertain(voiced(225.0) + voiced(120.0))
    }

    @Test fun noiseSilenceShortAndInvalidAudioCannotRejectAWake() {
        val random = Random(7)
        assertUncertain(FloatArray(0))
        assertUncertain(FloatArray(8_000))
        assertUncertain(FloatArray(8_000) { 0.5f })
        assertUncertain(FloatArray(8_000) { random.nextFloat() - 0.5f })
        assertUncertain(voiced(212.0, n = 900))
        assertUncertain(voiced(212.0).apply { this[750] = Float.NaN })
        assertUncertain(voiced(52.0))
    }
}
