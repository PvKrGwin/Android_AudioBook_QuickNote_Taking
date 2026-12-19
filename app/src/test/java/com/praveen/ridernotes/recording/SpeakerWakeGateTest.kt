package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerWakeGateTest {
    private val gate = SpeakerWakeGate()
    private var now = 0L

    private fun feed(level: Int, frames: Int, speech: Boolean = true, chunk: Int = 512): Boolean {
        val pcm = ShortArray(chunk) { (if (it % 2 == 0) level else -level).toShort() }
        val activity = if (speech) RecordingSpeechActivity.SPEECH else RecordingSpeechActivity.NO_SPEECH
        var left = frames * 512
        var triggered = false
        while (left > 0) {
            val n = minOf(left, chunk)
            now += n / 16
            if (gate.observe(pcm, n, activity, now)) triggered = true
            left -= n
        }
        return triggered
    }

    @Test fun audiobookSpeechNeedsASustainedForegroundRiseEvenWithShortReads() {
        assertFalse(feed(500, 60, chunk = 640))
        assertFalse(feed(1_000, 1))
        assertFalse(feed(2_000, 1, chunk = 64))
        assertTrue(feed(2_000, 1, chunk = 64))
        assertFalse(feed(2_000, 170))
        // Even a second level rise cannot re-trigger without a return to the book or a break.
        assertFalse(feed(9_000, 6))
        assertFalse(feed(500, 30))
        assertTrue(feed(2_000, 2))
    }

    @Test fun silenceLowLevelsAndNonSpeechCannotTrigger() {
        assertFalse(feed(0, 40, speech = false))
        assertFalse(feed(80, 4))
        assertFalse(feed(30_000, 5, speech = false))
        assertFalse(feed(0, 40, speech = false))
        assertTrue(feed(500, 2))
    }

    @Test fun aBreakInsideTheVolumeDipCannotRearmOrExtendIt() {
        assertFalse(feed(300, 30))
        assertTrue(feed(1_000, 2))
        assertFalse(feed(0, 60, speech = false))
        assertFalse(feed(1_000, 70))
        assertFalse(feed(5_000, 4))
        assertFalse(feed(0, 30, speech = false))
        assertTrue(feed(500, 2))
    }

    @Test fun freshSpeechAfterARealBreakStillWaitsForCooldown() {
        assertFalse(feed(200, 30))
        assertTrue(feed(900, 2))
        assertFalse(feed(0, 95, speech = false))
        assertFalse(feed(900, 2))
        assertFalse(feed(0, 30, speech = false))
        assertTrue(feed(900, 2))
    }

    @Test fun routeResetOrCaptureGapRequiresANewBaseline() {
        assertFalse(feed(200, 24))
        assertFalse(feed(900, 1))
        gate.reset()
        assertFalse(feed(900, 3))
        assertFalse(feed(200, 30))
        now += 1_000L
        assertFalse(feed(900, 2))
        assertFalse(feed(200, 30))
        assertTrue(feed(900, 2))
    }
}
