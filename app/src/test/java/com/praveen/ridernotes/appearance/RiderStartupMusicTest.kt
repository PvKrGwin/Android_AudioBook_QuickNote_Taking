package com.praveen.ridernotes.appearance

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RiderStartupMusicTest {
    @Test fun eachSwitchFromNotesTopicsOrLogStartsANewHomeLogoVisit() {
        var visit = 0
        for (tab in listOf(1, 3, 2)) {
            assertEquals(visit, nextHomeLogoVisit(visit, 0, tab))
            val entered = nextHomeLogoVisit(visit, tab, 0)
            assertEquals(visit + 1, entered)
            assertEquals(entered, nextHomeLogoVisit(entered, 0, 0))
            visit = entered
        }
        assertEquals(3, visit)
    }

    @Test fun openingHomeAndSwitchingBetweenOtherTabsDoNotRequestAnExtraAnimation() {
        assertEquals(0, nextHomeLogoVisit(0, 0, 0))
        assertEquals(0, nextHomeLogoVisit(0, 1, 3))
        assertEquals(0, nextHomeLogoVisit(0, 3, 2))
        assertEquals(2_800, HomeLogoDurationMs)
    }

    @Test fun startupCueDoesNotOverrideAudioOrTheUserPreference() {
        assertTrue(canStartOpeningMusic(true, false, false, true))
        assertFalse(canStartOpeningMusic(false, false, false, true))
        assertFalse(canStartOpeningMusic(true, true, false, true))
        assertFalse(canStartOpeningMusic(true, false, true, true))
        assertFalse(canStartOpeningMusic(true, false, false, false))
    }

    @Test fun firstLayoutOrWallpaperHitchResetsTheSettlingInterval() {
        val frames = StartupFrames()
        for (ms in listOf(0L, 20L, 40L, 60L, 320L, 340L, 360L, 380L, 400L, 420L)) {
            assertFalse(frames.accept(ms * 1_000_000L))
        }
        assertTrue(frames.accept(440_000_000L))
    }

    @Test fun lowFrameRateDoesNotWaitIndefinitely() {
        val frames = StartupFrames()
        for (ms in 0L..800L step 50L) assertFalse(frames.accept(ms * 1_000_000L))
        assertTrue(frames.accept(850_000_000L))
    }

    @Test fun starHeaderAndLogoClocksShareTheirOriginAndKeepTheirDurations() {
        val clock = 1_400f / OpeningDurationMs
        for (duration in listOf(2_800, 3_000, OpeningDurationMs)) {
            assertEquals(0f, entranceProgress(0f, duration), 0f)
            assertEquals(1_400f / duration, entranceProgress(clock, duration), .00001f)
            assertEquals(1f, entranceProgress(1f, duration), 0f)
        }
        assertEquals(1f, entranceProgress(3_100f / OpeningDurationMs, 3_000), 0f)
    }

    @Test fun warmupPreservesEverySampleFromTheFirstBeatToTheFinalFade() {
        val wav = testWav()
        val pcm = startupPcm(ByteArrayInputStream(wav))
        val lead = STARTUP_LEAD_FRAMES * 4
        assertEquals(lead + wav.size - 44, pcm.size)
        assertTrue((0 until lead).all { pcm[it] == 0.toByte() })
        assertArrayEquals(wav.copyOfRange(44, wav.size), pcm.copyOfRange(lead, pcm.size))
    }

    @Test fun incompleteOrInvalidMusicIsRejectedBeforePlayback() {
        val wav = testWav()
        assertTrue(runCatching { startupPcm(ByteArrayInputStream(wav, 0, wav.size - 4)) }.isFailure)
        wav[22] = 1
        assertTrue(runCatching { startupPcm(ByteArrayInputStream(wav)) }.isFailure)
    }

    private fun testWav(): ByteArray {
        val size = STARTUP_MUSIC_FRAMES * 4
        val header = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(2).putInt(48_000).putInt(192_000)
            .putShort(4).putShort(16).put("data".toByteArray()).putInt(size)
        val wav = header.array()
        for (i in 44..wav.lastIndex) wav[i] = (i % 251 + 1).toByte()
        return wav
    }
}
