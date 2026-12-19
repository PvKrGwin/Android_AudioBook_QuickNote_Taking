package com.praveen.ridernotes.voice

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class SoftWakeSignalTest {
    // Controlled signal fixtures test the acoustic screens, not model accuracy.
    private fun sample(frames: Int = 20, amplitude: Float = .0036f,
                       modulated: Boolean = true, noise: Boolean = false): FloatArray {
        val envelope = floatArrayOf(.62f, 1f, .8f, .6f, .95f)
        val random = Random(23)
        return FloatArray(16_000) { i ->
            val frame = i / 320 - 10
            if (frame !in 0 until frames) 0f else {
                val scale = if (modulated) envelope[frame % envelope.size] else 1f
                val wave = if (noise) random.nextFloat() * 2f - 1f else sin(2 * PI * i / 80).toFloat()
                amplitude * scale * wave
            }
        }
    }

    @Test fun quietVoicedWakeCanReachTheOrdinaryModelWithOriginalTiming() {
        val input = sample()
        val before = input.copyOf()
        assertNull(VoiceSignatureAudio.trimmed(input))
        val boosted = checkNotNull(SoftWakeSignal.boosted(input))
        assertEquals(input.size, boosted.size)
        assertTrue(boosted.maxOrNull()!! > input.maxOrNull()!!)
        val gain = boosted.maxOrNull()!! / input.maxOrNull()!!
        assertTrue(gain <= 8f)
        assertTrue(input.indices.all { abs(input[it] * gain - boosted[it]) < .000001f })
        assertNotNull(VoiceSignatureAudio.trimmed(boosted))
        boosted.fill(0f)
        assertArrayEquals(before, input, 0f)
    }

    @Test fun noBoostForOrdinarySpeechLowContrastOrSimpleNoise() {
        assertNull(SoftWakeSignal.boosted(sample(amplitude = .04f)))
        assertNull(SoftWakeSignal.boosted(sample(amplitude = .0007f)))
        assertNull(SoftWakeSignal.boosted(sample(modulated = false)))
        assertNull(SoftWakeSignal.boosted(sample(noise = true)))
        assertNull(SoftWakeSignal.boosted(FloatArray(16_000) { .0035f }))
        assertNull(SoftWakeSignal.boosted(FloatArray(16_000)))
        assertNull(SoftWakeSignal.boosted(FloatArray(16_000).apply { this[1000] = .02f }))
        val buried = sample()
        for (i in buried.indices) buried[i] += .003f * sin(2 * PI * i / 64).toFloat()
        assertNull(SoftWakeSignal.boosted(buried))
    }

    @Test fun rejectShortWakeClippingAndInvalidInput() {
        assertNull(SoftWakeSignal.boosted(sample(frames = 9)))
        for (bad in listOf(1f, Float.NaN, Float.NEGATIVE_INFINITY)) {
            val pcm = sample().apply { this[0] = bad }
            assertNull(SoftWakeSignal.boosted(pcm))
            assertNull(SoftWakeSignal.shortCommand(pcm, -60.0))
        }
        assertNull(SoftWakeSignal.boosted(FloatArray(3_199)))
        assertNull(SoftWakeSignal.boosted(sample().copyOf(64_001)))
    }

    @Test fun admittedShortCommandKeepsRealSurroundingSamplesAndOriginalLevel() {
        for (frames in 5..9) {
            val input = sample(frames, .05f)
            assertNull(VoiceSignatureAudio.trimmed(input))
            assertNull(VoiceSignatureAudio.trimmed(input, -35.0))
            val actual = checkNotNull(SoftWakeSignal.shortCommand(input, -35.0))
            assertArrayEquals(input.copyOfRange(2_240, 3_200 + frames * 320 + 960), actual, 0f)
            assertTrue(actual.size >= 3_200)
        }
    }

    @Test fun shortCommandsRequireVoiceStructureAndTheAdmittedLevel() {
        val input = sample(6)
        assertNotNull(SoftWakeSignal.shortCommand(input, -58.0))
        for (level in listOf(-45.0, -61.0, -19.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(SoftWakeSignal.shortCommand(input, level))
        }
        assertNull(SoftWakeSignal.shortCommand(sample(4), -60.0))
        assertNull(SoftWakeSignal.shortCommand(sample(9, noise = true), -60.0))
        assertNull(SoftWakeSignal.shortCommand(sample(9, modulated = false), -60.0))
        assertNull(SoftWakeSignal.shortCommand(sample(9).apply {
            copyInto(this, 12_800, 3_200, 3_840)
            fill(0f, 3_200, 3_840)
        }, -60.0))
    }
}
