package com.praveen.ridernotes.recording

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class WakeBeamformerTest {
    private val size = 16_000
    private fun noise(seed: Long): FloatArray {
        val random = Random(seed)
        return FloatArray(size) { (random.nextFloat() - .5f) * .4f }
    }

    private fun correlation(x: FloatArray, y: FloatArray): Double {
        var xx = 0.0
        var yy = 0.0
        var xy = 0.0
        for (i in 32 until x.size - 32) {
            xx += x[i].toDouble() * x[i]
            yy += y[i].toDouble() * y[i]
            xy += x[i].toDouble() * y[i]
        }
        return xy / sqrt(xx * yy)
    }

    @Test fun twoOverlappingArrivalsYieldTwoBeamsWithImprovedTargetCorrelation() {
        val a = noise(19)
        val b = noise(61)
        val left = FloatArray(size) { a[it] + b[it] }
        val right = FloatArray(size) { i ->
            (a.getOrNull(i - 4) ?: 0f) + (b.getOrNull(i + 3) ?: 0f)
        }
        val before = left.copyOf()
        val otherBefore = right.copyOf()
        val beams = WakeBeamformer.beams(left, right, 6)
        assertEquals(2, beams.size)
        for ((lag, signal) in listOf(4.0 to a, -3.0 to b)) {
            val beam = beams.single { abs(it.lagSamples - lag) < .10 }
            assertEquals(size, beam.samples.size)
            assertTrue(correlation(signal, beam.samples) > correlation(signal, left) + .06)
        }
        assertArrayEquals(before, left, 0f)
        assertArrayEquals(otherBefore, right, 0f)
    }

    @Test fun fractionalDelaySurvivesGainAndPolarityMismatch() {
        val random = Random(49)
        val phases = DoubleArray(70) { 2 * PI * random.nextDouble() }
        fun signal(t: Double): Float {
            var v = 0.0
            for (i in phases.indices) v += sin((i + 2) * 2 * PI * 40 * t / 16000 + phases[i])
            return (v / 80).toFloat()
        }
        val left = FloatArray(size) { signal(it.toDouble()) }
        val right = FloatArray(size) { -.7f * signal(it - 2.4) }
        val strongest = WakeBeamformer.beams(left, right, 7).first()
        assertEquals(2.4, strongest.lagSamples, .15)
        assertTrue(correlation(left, strongest.samples) > .99)
        assertTrue(strongest.samples.all { it.isFinite() && it in -1f..1f })
    }

    @Test fun invalidOrUninformativePairsLeaveOriginalPathAvailable() {
        val a = noise(15)
        assertTrue(WakeBeamformer.beams(a, a.copyOf(), 6).isEmpty())
        assertTrue(WakeBeamformer.beams(a, FloatArray(size) { a[it] * .3f }, 6).isEmpty())
        assertTrue(WakeBeamformer.beams(a, FloatArray(size), 6).isEmpty())
        assertTrue(WakeBeamformer.beams(a, noise(25), 6).isEmpty())
        assertTrue(WakeBeamformer.beams(a, FloatArray(10), 6).isEmpty())
        assertTrue(WakeBeamformer.beams(a, noise(27).also { it[3] = Float.NaN }, 6).isEmpty())
        assertTrue(WakeBeamformer.beams(a, noise(29), 0).isEmpty())
    }
}
