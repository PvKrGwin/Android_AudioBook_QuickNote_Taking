package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.PlaybackPauseConfirmation.Step
import org.junit.Assert.*
import org.junit.Test

class PlaybackPauseConfirmationTest {
    @Test fun delayedFocusResumeNeedsOneNewPauseAndAStablePauseObservation() {
        val proof = PlaybackPauseConfirmation(100L)
        assertEquals(Step.WAIT, proof.observe(true, 100L))
        assertEquals(Step.WAIT, proof.observe(true, 175L))
        assertEquals(Step.PAUSE_AGAIN, proof.observe(false, 325L))
        assertEquals(Step.WAIT, proof.observe(false, 400L))
        assertEquals(Step.WAIT, proof.observe(true, 475L))
        assertEquals(Step.WAIT, proof.observe(true, 774L))
        assertEquals(Step.CONFIRMED, proof.observe(true, 775L))
        assertEquals(Step.CONFIRMED, proof.observe(false, 850L))
    }

    @Test fun aStablePauseDoesNotDispatchAnotherCommand() {
        val proof = PlaybackPauseConfirmation(0L)
        assertEquals(Step.WAIT, proof.observe(true, 0L))
        assertEquals(Step.WAIT, proof.observe(true, 150L))
        assertEquals(Step.CONFIRMED, proof.observe(true, 300L))
    }

    @Test fun aPlayerThatNeverPausesCannotBeReportedAsSuccessOrRetriedForever() {
        val proof = PlaybackPauseConfirmation(0L)
        assertEquals(Step.WAIT, proof.observe(false, 0L))
        assertEquals(Step.PAUSE_AGAIN, proof.observe(false, 150L))
        assertEquals(Step.WAIT, proof.observe(false, 1100L))
        assertEquals(Step.TIMED_OUT, proof.observe(false, 1500L))
        assertEquals(Step.TIMED_OUT, proof.observe(true, 1800L))
    }

    @Test fun aNewWakeClearsTheOldMediaResultAndPartialWordsAreLabelled() {
        val state = HandsFreeSession.State(lastMediaCommandDiagnostic = "Pause confirmed by player")
        assertNull(state.newWake("Hey Notes").lastMediaCommandDiagnostic)
        assertTrue(provisionalCommandWords("STOP").contains("Partial"))
        assertEquals("Listening", provisionalCommandWords(""))
    }
}
