package com.praveen.ridernotes.recording

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

class MissedWakeBufferTest {
    private val buffer = MissedWakeBuffer()

    @Test fun irregularChunksWrapAtExactlyFiveSecondsAndExcludeUnusedSamples() {
        val source = ShortArray(181_743) { (it * 9).toShort() }
        var offset = 0
        val sizes = listOf(1, 319, 641, 512, 16_000, 63, 3_203)
        var chunkIndex = 0
        while (offset < source.size) {
            val n = minOf(sizes[chunkIndex++ % sizes.size], source.size - offset)
            val chunk = source.copyOfRange(offset, offset + n) + shortArrayOf(-17)
            offset += n
            buffer.observe(chunk, n, offset / 16L)
            chunk.fill(0)
        }
        val tap = buffer.take(offset / 16L)
        assertNull(buffer.take(offset / 16L))
        buffer.observe(source, source.size, 20_000L)
        val expected = source.copyOfRange(source.size - 80_000, source.size)
        assertArrayEquals(expected, tap)
        assertArrayEquals(expected, buffer.take(20_000L))
    }

    @Test fun shortPartialReadsDoNotLeakIntoNextTapAndQuietAudioStillCounts() {
        assertNull(buffer.take(0L))
        val partial = ShortArray(3_200) { 42 }
        buffer.observe(partial, 3_199, 200L)
        assertNull(buffer.take(200L))
        val quiet = ShortArray(3_200)
        buffer.observe(quiet, 3_201, 400L)
        assertArrayEquals(quiet, buffer.take(400L))
        assertNull(buffer.take(400L))
        buffer.observe(partial, 3_200, 600L)
        buffer.reset()
        assertNull(buffer.take(600L))
    }

    @Test fun aGapOrClockRollbackCannotStitchTogetherTwoHistories() {
        val before = ShortArray(3_200) { 12 }
        val after = ShortArray(3_200) { 24 }
        for (now in listOf(1_521L, 900L)) {
            buffer.observe(before, before.size, 1_000L)
            buffer.observe(after, after.size, now)
            assertArrayEquals(after, buffer.take(now))
        }
        buffer.observe(before, before.size, 1_000L)
        assertNull(buffer.take(999L))
        assertNull(buffer.take(1_001L))
        buffer.observe(before, before.size, 1_500L)
        buffer.observe(after, 0, 1_800L)
        buffer.observe(after, -1, 1_810L)
        assertNull(buffer.take(1_821L))
        buffer.observe(after, after.size, 2_500L)
        assertArrayEquals(after, buffer.take(2_820L))
    }

    @Test fun repeatedShortStallsInvalidateHistoryEvenWhenNoSingleGapIsLong() {
        val read = ShortArray(640) { 100 }
        repeat(5) { buffer.observe(read, read.size, it * 40L) }
        // Each read covers 40 ms with an additional 100 ms stall.
        repeat(4) { buffer.observe(read, read.size, 300L + it * 140L) }
        assertNull(buffer.take(720L))
    }

    private fun sample(vararg startsMs: Int) = ShortArray(80_000) { i ->
        if (startsMs.any { start -> i / 16 in start until start + 600 })
            (7_000 * sin(2 * PI * 180 * i / 16_000)).toInt().toShort() else 64
    }

    @Test fun anEarlyOrLateRiseCanSupplyMeasurementsButNeverShortensTheExport() {
        for (start in listOf(0, 300, 2_000, 4_400)) {
            val pcm = sample(start)
            pcm[32_000] = Short.MIN_VALUE // Isolated impulse cannot dominate the selected region.
            val original = pcm.copyOf()
            val signal = MissedWakeSignal.measure(pcm)
            assertArrayEquals(original, pcm)
            assertEquals(5_000, signal.getInt("durationMs"))
            assertEquals(0.0, signal.getDouble("peakDbfs"), .001)
            assertEquals("estimated_level_rise", signal.getString("regionSource"))
            assertEquals(maxOf(0, start - 100), signal.getInt("regionStartMs"))
            assertEquals(minOf(5_000, start + 700), signal.getInt("regionEndMs"))
            assertEquals(20 * log10(64.0 / 32768), signal.getDouble("noiseFloorDbfs"), .001)
            assertTrue(signal.getDouble("snrEstimateDb") > 30)
            assertEquals(180.0, signal.getJSONObject("acoustics").getJSONArray("pitchHz").getDouble(1), 2.0)
            assertTrue(signal.getJSONArray("limitations").toString().contains("unknown_tap_delay"))
            assertEquals(160_044, WakeAudioAnalysis.wav(pcm).size)
        }
    }

    @Test fun competingRisesFlatMediaAndImpulsesCannotManufactureAPhrase() {
        val impulse = sample().apply { this[17_001] = Short.MAX_VALUE }
        for (pcm in listOf(sample(500, 3_000), ShortArray(80_000) { 1_000 }, impulse,
                ShortArray(3_200), shortArrayOf(), shortArrayOf(1, -2))) {
            val report = MissedWakeSignal.measure(pcm)
            assertEquals("unresolved", report.getString("regionSource"))
            assertFalse(report.has("regionStartMs"))
            assertFalse(report.has("acoustics"))
            assertFalse(report.has("snrEstimateDb"))
            assertEquals(pcm.size / 16.0, report.getDouble("durationMs"), 1e-8)
        }
    }
}
