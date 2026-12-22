package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.RecordingSpeechActivity.NO_SPEECH
import com.praveen.ridernotes.recording.RecordingSpeechActivity.POSSIBLE_SPEECH
import com.praveen.ridernotes.recording.RecordingSpeechActivity.SPEECH
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerWakeGateTest {
    private val gate = SpeakerWakeGate()
    private var now = 0L

    private fun WakeEnhancementWindow.read(index: Int, onset: Boolean = false,
                                           playing: Boolean = true, quiet: Boolean = false) =
        accept(ShortArray(640) { index.toShort() }, null, 640, 0,
            if (quiet) NO_SPEECH else SPEECH, index * 40L,
            speakerPlaying = playing, foregroundOnset = onset)

    @Test fun continuousNarrationGetsOneShortKeywordRecheckAlignedToSpeakerOnset() {
        val window = WakeEnhancementWindow()
        for (i in 1..49) assertNull(window.read(i, onset = i == 25))
        val clip = checkNotNull(window.read(50))
        assertFalse(clip.endpoint)
        assertFalse(clip.early)
        assertEquals(23_680, clip.primary.size)
        assertEquals(14 / 32768f, clip.primary.first(), 0f)
        assertEquals(50 / 32768f, clip.primary.last(), 0f)
        clip.clear()
        for (i in 51..74) assertNull(window.read(i))
        // The normal rolling scanner stays available.
        assertFalse(checkNotNull(window.read(75)).endpoint)
    }

    @Test fun noExtraScanForHeadphonesOrAnInterruptedSpeakerRoute() {
        for (stop in listOf(0, 27)) {
            val window = WakeEnhancementWindow()
            for (i in 1..60) assertNull(window.read(i, onset = i == 25, playing = i < stop))
        }
        val window = WakeEnhancementWindow()
        window.read(1, onset = true)
        window.reset()
        for (i in 2..40) assertNull(window.read(i))
    }

    @Test fun realSpeechEndpointTakesPrecedenceAndCancelsSpeakerRecheck() {
        val window = WakeEnhancementWindow()
        for (i in 1..35) assertNull(window.read(i, onset = i == 25))
        for (i in 36..39) assertNull(window.read(i, quiet = true))
        assertTrue(checkNotNull(window.read(40, quiet = true)).endpoint)
        for (i in 41..60) assertNull(window.read(i))
    }

    private fun feed(level: Int, frames: Int, activity: RecordingSpeechActivity = SPEECH, chunk: Int = 512): Boolean {
        val pcm = ShortArray(chunk) { (if (it % 2 == 0) level else -level).toShort() }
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
        assertFalse(feed(950, 1))
        assertFalse(feed(2_000, 1, chunk = 64))
        assertTrue(feed(2_000, 1, chunk = 64))
        assertFalse(feed(2_000, 170))
        // Even a second level rise cannot re-trigger without a return to the book or a break.
        assertFalse(feed(9_000, 6))
        assertFalse(feed(500, 30))
        assertTrue(feed(2_000, 2))
    }

    @Test fun strongOnsetCanDipBeforeSpeechIsFullyClassified() {
        assertFalse(feed(500, 30))
        assertFalse(feed(1_400, 2, POSSIBLE_SPEECH))
        assertFalse(feed(1_410, 1, POSSIBLE_SPEECH, chunk = 64))
        assertTrue(feed(1_410, 1, POSSIBLE_SPEECH, chunk = 64))
    }

    @Test fun onlyStrongSpeechOverAudiblePlaybackCanUseShortInitialHistory() {
        assertFalse(feed(500, 12, NO_SPEECH))
        assertFalse(feed(1_500, 1, POSSIBLE_SPEECH))
        assertTrue(feed(1_500, 1, SPEECH))

        gate.reset()
        now += 5_000L
        assertFalse(feed(500, 12, NO_SPEECH))
        assertFalse(feed(1_100, 2, SPEECH))
        assertFalse(feed(2_000, 6, NO_SPEECH))

        gate.reset()
        assertFalse(feed(0, 12, NO_SPEECH))
        assertFalse(feed(1_500, 2, SPEECH))
    }

    @Test fun sharpMaskedRiseDipsOnFourthConsecutiveFrameAndCannotExtendItself() {
        for (hint in listOf(NO_SPEECH, RecordingSpeechActivity.UNAVAILABLE)) {
            gate.reset()
            now += 5_000L
            assertFalse(feed(500, 32, hint))
            assertFalse(feed(1_000, 3, hint, chunk = 640))
            assertTrue(feed(1_000, 1, hint, chunk = 64))
            assertFalse(feed(1_000, 170, hint))
            assertFalse(feed(4_000, 6, hint))
        }
    }

    @Test fun sharpMaskedRiseCannotJoinAcrossAGapOrStartFromSilence() {
        assertFalse(feed(500, 32, NO_SPEECH))
        assertFalse(feed(1_500, 2, NO_SPEECH))
        assertFalse(feed(500, 1, NO_SPEECH))
        assertFalse(feed(1_500, 3, NO_SPEECH))
        gate.reset()
        assertFalse(feed(0, 32, NO_SPEECH))
        assertFalse(feed(1_500, 5, NO_SPEECH))
    }

    @Test fun strongOnsetContinuesWhenPossibleSpeechBecomesSpeech() {
        assertFalse(feed(500, 30))
        assertFalse(feed(1_500, 1, POSSIBLE_SPEECH))
        assertTrue(feed(1_500, 1))
    }

    @Test fun sixDecibelsRequiresTwoConsecutiveFullSpeechFrames() {
        assertFalse(feed(500, 30))
        assertFalse(feed(995, 2))
        assertFalse(feed(1_500, 1, POSSIBLE_SPEECH))
        assertFalse(feed(999, 1))
        assertTrue(feed(999, 1))
    }

    @Test fun loudNonSpeechCannotSupplyAnEarlyVote() {
        assertFalse(feed(500, 30))
        assertFalse(feed(4_000, 1, NO_SPEECH))
        assertFalse(feed(2_000, 1, POSSIBLE_SPEECH))
        assertFalse(feed(2_000, 1, NO_SPEECH))
        assertFalse(feed(2_000, 1, POSSIBLE_SPEECH))
    }

    @Test fun silenceLowLevelsAndBriefNoiseCannotTrigger() {
        assertFalse(feed(0, 40, NO_SPEECH))
        assertFalse(feed(80, 4))
        assertFalse(feed(30_000, 5, NO_SPEECH))
        assertFalse(feed(0, 40, NO_SPEECH))
        assertTrue(feed(500, 2))
    }

    @Test fun moderateSoundOverPlaybackDipsEvenWhenSpeechIsMaskedOrUnavailable() {
        for (hint in listOf(NO_SPEECH, RecordingSpeechActivity.UNAVAILABLE, SPEECH)) {
            gate.reset()
            now += 5_000L
            assertFalse(feed(500, 32, hint))
            assertFalse(feed(710, 5, hint, chunk = 64))
            assertTrue(feed(710, 1, hint))
            assertFalse(feed(710, 170, hint))
        }
    }

    @Test fun returningNarrationAfterAWordGapIsNotANewForegroundSound() {
        assertFalse(feed(800, 96, NO_SPEECH))
        assertFalse(feed(120, 25, NO_SPEECH))
        assertFalse(feed(800, 12, NO_SPEECH))
        assertTrue(feed(1_200, 6, NO_SPEECH))
    }

    @Test fun briefGapsBetweenSyllablesDoNotLoseTheFirstStage() {
        assertFalse(feed(500, 30, NO_SPEECH))
        assertFalse(feed(800, 3, NO_SPEECH))
        assertFalse(feed(500, 2, NO_SPEECH))
        assertTrue(feed(800, 3, NO_SPEECH))
    }

    @Test fun steadyPlaybackAndShortPeakDoNotCauseRepeatedDips() {
        assertFalse(feed(600, 120, NO_SPEECH))
        assertFalse(feed(1_200, 3, NO_SPEECH))
        assertFalse(feed(600, 80, NO_SPEECH))
        assertTrue(feed(1_000, 6, NO_SPEECH))
        assertFalse(feed(1_000, 170, NO_SPEECH))
        assertFalse(feed(4_000, 8, NO_SPEECH))
        assertFalse(feed(600, 30, NO_SPEECH))
        assertTrue(feed(1_000, 6, NO_SPEECH))
    }

    @Test fun aBreakInsideTheVolumeDipCannotRearmOrExtendIt() {
        assertFalse(feed(300, 30))
        assertTrue(feed(1_000, 2))
        assertFalse(feed(0, 60, NO_SPEECH))
        assertFalse(feed(1_000, 70))
        assertFalse(feed(5_000, 4))
        assertFalse(feed(0, 30, NO_SPEECH))
        assertTrue(feed(500, 2))
    }

    @Test fun freshSpeechAfterARealBreakStillWaitsForCooldown() {
        assertFalse(feed(200, 30))
        assertTrue(feed(900, 2))
        assertFalse(feed(0, 95, NO_SPEECH))
        assertFalse(feed(900, 2))
        assertFalse(feed(0, 30, NO_SPEECH))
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
