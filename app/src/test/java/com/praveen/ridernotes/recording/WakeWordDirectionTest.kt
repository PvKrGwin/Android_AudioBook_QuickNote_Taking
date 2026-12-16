package com.praveen.ridernotes.recording

import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class WakeWordDirectionTest {
    private fun noise(seed: Long, size: Int = 4_800): FloatArray {
        val random = Random(seed)
        return FloatArray(size) { (random.nextFloat() - .5f) * .4f }
    }

    private fun lagOf(seed: Long, delay: Int): Double? {
        val left = noise(seed, 2_560)
        val background = noise(seed + 1, left.size)
        val right = FloatArray(left.size) { i ->
            -.65f * (left.getOrNull(i - delay) ?: 0f) + .1f * background[i]
        }
        return WakeWordDirection.lag(left, right, 7)
    }

    @Test fun comparesIndependentWordsWithNoiseAndDifferentMicGains() {
        val first = lagOf(17, 3)
        val second = lagOf(29, 3)
        val third = lagOf(52, -2)
        assertEquals(3.0, first!!, .10)
        assertEquals(-2.0, third!!, .10)
        assertEquals("Similar direction", WakeWordDirection.compare(listOf(first, second)))
        assertEquals("Different directions", WakeWordDirection.compare(listOf(first, second, third)))
        assertEquals(0.0, lagOf(38, 0)!!, .10)
    }

    @Test fun refusesMixedChangingOrAmbiguousArrivals() {
        val a = noise(2)
        val b = noise(66)
        val mixed = FloatArray(a.size) { a[it] + b[it] }
        val shifted = FloatArray(a.size) { (a.getOrNull(it + 3) ?: 0f) + (b.getOrNull(it - 4) ?: 0f) }
        val changing = FloatArray(a.size) { a.getOrNull(if (it < a.size / 2) it + 3 else it - 4) ?: 0f }
        assertNull(WakeWordDirection.lag(mixed, shifted, 7))
        assertNull(WakeWordDirection.lag(a, changing, 7))
        assertNull(WakeWordDirection.lag(a, b, 7))
        val tone = FloatArray(a.size) { sin(2 * PI * it / 8).toFloat() }
        assertNull(WakeWordDirection.lag(tone, FloatArray(a.size) { tone[(it + 2) % 8] }, 7))
    }

    @Test fun rejectsMissingWeakDuplicateAndInvalidChannels() {
        val a = noise(41)
        for (other in listOf(a.copyOf(), FloatArray(a.size) { -.4f * a[it] },
                FloatArray(a.size), noise(44, 500), noise(62).also { it[1] = Float.NaN })) {
            assertNull(WakeWordDirection.lag(a, other, 6))
        }
        assertNull(WakeWordDirection.lag(a, noise(32), 0))
        assertNull(WakeWordDirection.lag(a.copyOf(800), noise(33, 800), 6))
    }

    @Test fun insufficientEvidenceAndIntermediateGapsDoNotImplyADirection() {
        for (lags in listOf(listOf(2.0), listOf(2.0, null, 2.1), listOf(2.0, 3.2),
                listOf(2.0, Double.NaN), listOf(2.0, 17.0))) {
            assertEquals("Direction unclear", WakeWordDirection.compare(lags))
        }
    }
}
