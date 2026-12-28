package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceSignatureRoute
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

class WakeAudioAnalysisTest {
    @Test fun wakeClipNeverCarriesHeadsetSamplesIntoAPhoneReplay() {
        val ring = WakeAudioBuffer()
        ring.observe(shortArrayOf(11, 12), 2, VoiceSignatureRoute.HEADSET)
        ring.observe(shortArrayOf(21, 22), 2, VoiceSignatureRoute.PHONE)
        ring.observe(shortArrayOf(23), 1, VoiceSignatureRoute.PHONE)
        assertArrayEquals(shortArrayOf(21, 22, 23), ring.snapshot())
        ring.observe(shortArrayOf(31), 1, null)
        assertArrayEquals(shortArrayOf(31), ring.snapshot())
        ring.observe(shortArrayOf(41), 1, VoiceSignatureRoute.HEADSET)
        assertArrayEquals(shortArrayOf(41), ring.snapshot())
    }

    @Test fun rollingCopyIsChronologicalBoundedAndIndependentOfBothBuffers() {
        val ring = WakeAudioBuffer()
        val data = ShortArray(73_000) { it.toShort() }
        var start = 0
        for (size in listOf(511, 16_000, 32_000, 7_490, 16_999)) {
            val chunk = data.copyOfRange(start, start + size) + shortArrayOf(-1)
            ring.observe(chunk, size)
            chunk.fill(0)
            start += size
            assertArrayEquals(data.copyOfRange(maxOf(0, start - 56_000), start), ring.snapshot())
        }
        val event = ring.snapshot()
        ring.reset()
        assertTrue(ring.snapshot().isEmpty())
        assertArrayEquals(data.copyOfRange(17_000, data.size), event)
        ring.observe(data, -1)
        assertTrue(ring.snapshot().isEmpty())
        ring.observe(data, data.size)
        assertArrayEquals(event, ring.snapshot())
    }

    @Test fun wakeNoiseAndSignalUseSeparateIntervalsAndIgnoreOneClick() {
        val pcm = ShortArray(56_000) { if (it < 24_000) 1_024 else 4_096 }
        pcm[0] = Short.MIN_VALUE
        val result = WakeAudioAnalysis.measure(pcm)
        assertEquals(3500, result.getInt("durationMs"))
        assertEquals(1500, result.getInt("noiseWindowMs"))
        assertEquals(2000, result.getInt("signalWindowMs"))
        assertEquals(20 * log10(1.0 / 32), result.getDouble("noiseFloorDbfs"), 1e-6)
        assertEquals(20 * log10(1.0 / 8), result.getDouble("signalDbfs"), 1e-6)
        assertEquals(10 * log10(15.0), result.getDouble("snrEstimateDb"), 1e-6)
        assertEquals(0.0, result.getDouble("peakDbfs"), 1e-6)
        assertEquals(1.0 / pcm.size, result.getDouble("clippedFraction"), 1e-10)
    }

    @Test fun absentOrSilentBackgroundNeverManufacturesAnSnr() {
        val short = WakeAudioAnalysis.measure(ShortArray(39_999) { 200 })
        assertFalse(short.has("noiseFloorDbfs"))
        assertFalse(short.has("snrEstimateDb"))
        val silent = WakeAudioAnalysis.measure(ShortArray(40_000))
        assertEquals(-120.0, silent.getDouble("noiseFloorDbfs"), 1e-6)
        assertFalse(silent.has("snrEstimateDb"))
        assertEquals("unavailable", silent.getString("acousticsSource"))
        assertFalse(WakeAudioAnalysis.measure(shortArrayOf()).has("rmsDbfs"))
        assertFalse(WakeAudioAnalysis.measure(ShortArray(56_000) { 800 }).has("snrEstimateDb"))
    }

    @Test fun commandUsesTheFullSegmentAndDoesNotCallItsBeginningNoise() {
        val data = ShortArray(48_000) { (7_000 * sin(2 * PI * 180 * it / 16_000)).toInt().toShort() }
        val result = WakeAudioAnalysis.measureCommand(data)
        assertEquals(3000, result.getInt("signalWindowMs"))
        assertFalse(result.has("noiseFloorDbfs"))
        assertFalse(result.has("snrEstimateDb"))
        assertEquals("trimmed", result.getString("acousticsSource"))
        val features = result.getJSONObject("acoustics")
        assertEquals(3000, features.getInt("durationMs"))
        assertEquals(6, features.getJSONArray("bandFractions").length())
        assertEquals(180.0, features.getJSONArray("pitchHz").getDouble(1), 2.0)
    }

    @Test fun audioIsAnExactSignedLittleEndianMonoPcmWave() {
        val samples = shortArrayOf(Short.MIN_VALUE, -1, 0, 1, Short.MAX_VALUE)
        val bytes = WakeAudioAnalysis.wav(samples)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 8, buffer.getInt(4))
        assertEquals("WAVEfmt ", String(bytes, 8, 8, Charsets.US_ASCII))
        assertEquals(1, buffer.getShort(20).toInt())
        assertEquals(1, buffer.getShort(22).toInt())
        assertEquals(16_000, buffer.getInt(24))
        assertEquals(32_000, buffer.getInt(28))
        assertEquals(16, buffer.getShort(34).toInt())
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        assertEquals(samples.size * 2, buffer.getInt(40))
        assertEquals(44 + samples.size * 2, bytes.size)
        samples.forEachIndexed { index, value -> assertEquals(value, buffer.getShort(44 + index * 2)) }
    }
}
