package com.praveen.ridernotes.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordTimingTest {
    @Test fun splitPiecesUseTheSameNonOverlappingBoundary() {
        val times = floatArrayOf(.25f, .375f, .625f, .75f)
        val expected = listOf(WakeWord("HEY", 800, 8000), WakeWord("NOTES", 8000, 15200))
        for (marker in listOf("▁", " ")) {
            val tokens = arrayOf(marker + "HE", "Y", marker + "NOT", "ES")
            assertEquals(expected, WakeWordTiming.words(tokens, times, 16_000L))
        }
    }

    @Test fun standaloneMarkerAndLongGapExcludeInterveningAudio() {
        val words = WakeWordTiming.words(arrayOf("▁HEY", "▁", "N", "UT", "S"),
            floatArrayOf(.125f, 1f, 1.125f, 1.2f, 1.25f), 21_600L)
        assertEquals(listOf(WakeWord("HEY", 0, 5200), WakeWord("NUTS", 12_800, 21_600)), words)
    }

    @Test fun longStreamsUseOnlyTheirRealRetainedTail() {
        val words = WakeWordTiming.words(arrayOf("▁HEY", "▁NOTES"),
            floatArrayOf(7199.25f, 7199.75f), 7200L * 16_000)
        assertEquals(listOf(WakeWord("HEY", 48_800, 55_200), WakeWord("NOTES", 56_800, 63_200)), words)
    }

    @Test fun staleInvalidUnorderedOrTruncatedTimesCannotLabelSpeech() {
        val tokens = arrayOf("▁HEY", "▁NOTES")
        for (times in listOf(floatArrayOf(), floatArrayOf(.5f), floatArrayOf(.3f, .4f),
            floatArrayOf(2.5f, 4.5f), floatArrayOf(1.05f, 4.5f), floatArrayOf(4.5f, 4.3f),
            floatArrayOf(4.5f, 4.5f), floatArrayOf(4.5f, 5f), floatArrayOf(-.2f, 4.75f),
            floatArrayOf(Float.NaN, 4.5f), floatArrayOf(4.5f, Float.POSITIVE_INFINITY))) {
            assertTrue(times.contentToString(), WakeWordTiming.words(tokens, times, 80_000L).isEmpty())
        }
    }

    @Test fun skipComparisonsAcrossAnExtendedBreakEvenInOneDecoderResult() {
        val tokens = arrayOf("▁HEY", "▁NOTES")
        assertEquals(2, WakeWordTiming.words(tokens, floatArrayOf(.25f, 1.25f), 24_000L).size)
        assertTrue(WakeWordTiming.words(tokens, floatArrayOf(.25f, 1.26f), 24_000L).isEmpty())
    }

    @Test fun unmarkedOrAmbiguousTokensNeverCreateInventedWords() {
        for (tokens in listOf(arrayOf("HEY", "NOTES"), arrayOf("▁HEY", "▁"), arrayOf("▁", "▁N"),
            arrayOf("▁HERE", " WE GO"), arrayOf("▁HEY", ""), arrayOf("▁HEY", "<unk>"))) {
            assertTrue(WakeWordTiming.words(tokens, floatArrayOf(.2f, .6f), 16_000L).isEmpty())
        }
        assertTrue(WakeWordTiming.words(arrayOf("▁HE", "Y"), floatArrayOf(.2f, 1.2f), 24_000L).isEmpty())
        assertEquals(listOf(WakeWord("CHITCHAT", 0, 12_800)), WakeWordTiming.words(
            arrayOf("▁CHI", "T", "CH", "AT"), floatArrayOf(.2f, .3f, .45f, .6f), 16_000L))
    }
}
