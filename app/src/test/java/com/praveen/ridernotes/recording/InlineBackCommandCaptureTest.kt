package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineBackCommandCaptureTest {
    @Test
    fun retainsPrefixAndTrailingNumberWithoutSubmittingAtKeywordBoundary() {
        val capture = InlineBackCommandCapture(sampleRate = 1_000)
        assertNull(capture.accept(ShortArray(1_000), 1_000))
        assertNull(capture.accept(ShortArray(300) { 1_000 }, 300)) // Chit-Chat
        assertNull(capture.accept(ShortArray(200) { 2_000 }, 200)) // Back
        assertTrue(capture.begin())
        assertNull(capture.accept(ShortArray(300), 300))
        assertNull(capture.accept(ShortArray(400) { 3_000 }, 400)) // Twenty
        assertNull(capture.accept(ShortArray(600), 600))
        val result = capture.accept(ShortArray(200), 200) as? InlineBackCommandCapture.Result.Audio
        assertNotNull(result)
        val samples = result!!.samples
        assertTrue(samples.count { it == 1_000 / 32768f } == 300)
        assertTrue(samples.count { it == 2_000 / 32768f } == 200)
        assertTrue(samples.count { it == 3_000 / 32768f } == 400)
        assertFalse(capture.isCapturing)
        assertNull(capture.accept(ShortArray(1_000), 1_000))
    }

    @Test
    fun alreadyEndedPhraseSubmitsWithoutNewLoudSamples() {
        val capture = InlineBackCommandCapture(sampleRate = 1_000)
        capture.accept(ShortArray(700) { 2_000 }, 700)
        capture.accept(ShortArray(500), 500)
        assertTrue(capture.begin())
        assertNull(capture.accept(ShortArray(500), 500)) // Grace still protects a late number.
        val result = capture.accept(ShortArray(300), 300) as? InlineBackCommandCapture.Result.Audio
        assertNotNull(result)
        assertTrue(result!!.samples.count { it == 2_000 / 32768f } == 700)
    }

    @Test
    fun longSpeechFailsInsteadOfSubmittingATruncatedCommand() {
        val capture = InlineBackCommandCapture(sampleRate = 1_000)
        capture.accept(ShortArray(700) { 2_000 }, 700)
        assertTrue(capture.begin())
        assertSame(InlineBackCommandCapture.Result.TooLong,
            capture.accept(ShortArray(3_100) { 3_000 }, 3_100))
        assertNull(capture.accept(ShortArray(1_000), 1_000))
    }

    @Test
    fun keywordAfterLongVoicedLeadInCannotRewindFromATruncatedTail() {
        val capture = InlineBackCommandCapture(sampleRate = 1_000)
        capture.accept(ShortArray(3_200) { 2_000 }, 3_200)
        assertFalse(capture.begin())
        assertFalse(capture.isCapturing)
        assertNull(capture.accept(ShortArray(1_000), 1_000))
    }

    @Test
    fun cancelledCaptureCannotCompleteOrReuseOldAudio() {
        val capture = InlineBackCommandCapture(sampleRate = 1_000)
        capture.accept(ShortArray(700) { 2_000 }, 700)
        assertTrue(capture.begin())
        capture.reset()
        assertFalse(capture.isCapturing)
        assertFalse(capture.begin())
        assertNull(capture.accept(ShortArray(1_000), 1_000))
    }

    @Test
    fun closedCaptureCannotArmOrComplete() {
        val capture = InlineBackCommandCapture(sampleRate = 1_000)
        capture.accept(ShortArray(700) { 2_000 }, 700)
        assertTrue(capture.begin())
        capture.close()
        assertFalse(capture.isCapturing)
        assertFalse(capture.begin())
        assertNull(capture.accept(ShortArray(1_000) { 2_000 }, 1_000))
    }
}
