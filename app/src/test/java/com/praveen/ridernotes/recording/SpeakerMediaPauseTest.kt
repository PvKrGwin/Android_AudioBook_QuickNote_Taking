package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.SpeakerMediaPause.Note
import com.praveen.ridernotes.recording.SpeakerMediaPause.Wake
import com.praveen.ridernotes.recording.SpeakerMediaState.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerMediaPauseTest {
    private val pause = SpeakerMediaPause(0L)

    private fun wake(state: SpeakerMediaState, music: Boolean, now: Long): Wake {
        pause.observed(state, now, pause.mayRequestPause(now))
        return pause.wake(state, music, now)
    }

    private fun note(state: SpeakerMediaState, ready: Boolean, now: Long): Note {
        pause.observed(state, now, pause.mayRequestPause(now))
        return pause.note(state, ready, now)
    }

    @Test fun delayedPlayerAndSoundTailMustSettleBeforeRestoringForChime() {
        assertEquals(Wake.WAIT, wake(PLAYING, true, 0))
        assertEquals(Wake.WAIT, wake(PLAYING, false, 120))
        assertEquals(Wake.WAIT, wake(PAUSED, false, 300))
        assertEquals(Wake.WAIT, wake(PAUSED, true, 420))
        assertEquals(Wake.READY, wake(PAUSED, false, 480))
    }

    @Test fun restartedPlaybackResetsQuietIntervalAndRateLimitsCorrectivePause() {
        wake(PLAYING, true, 0)
        assertFalse(pause.mayRequestPause(299))
        assertTrue(pause.mayRequestPause(300))
        assertEquals(Wake.WAIT, wake(PAUSED, false, 300))
        assertEquals(Wake.WAIT, wake(PLAYING, true, 400))
        assertEquals(Wake.WAIT, wake(PAUSED, false, 520))
        assertEquals(Wake.READY, wake(PAUSED, false, 640))
    }

    @Test fun commandRestartIsRetainedEvenIfTheNextCheckConfirmsQuiet() {
        assertEquals(Wake.WAIT, wake(PLAYING, true, 0))
        assertEquals(Wake.WAIT, wake(PAUSED, false, 120))
        assertEquals(Wake.READY, wake(PAUSED, false, 240))
        pause.commandObservation(PAUSED)
        assertEquals(false, pause.playingDuringCommand)
        assertTrue(pause.mayRequestPause(1850))
        pause.observed(PLAYING, 1850, requested = true)
        pause.commandObservation(PLAYING)
        assertFalse(pause.mayRequestPause(2050))
        pause.commandObservation(PAUSED)
        assertEquals(PAUSED, pause.atCommand)
        assertEquals(true, pause.playingDuringCommand)
        assertTrue(pause.mayRequestPause(2150))
    }

    @Test fun unconfirmedCommandEntryNeverRewritesItselfToPaused() {
        pause.commandObservation(UNAVAILABLE)
        assertEquals(null, pause.playingDuringCommand)
        pause.commandObservation(PAUSED)
        assertEquals(UNAVAILABLE, pause.atCommand)
        assertEquals(false, pause.playingDuringCommand)
    }

    @Test fun unavailablePlayerCanUseFocusForWakeButCannotAnnounceAMediaNote() {
        assertEquals(Wake.WAIT, wake(UNAVAILABLE, true, 100))
        assertEquals(Wake.READY, wake(UNAVAILABLE, false, 150))
        assertEquals(Wake.FOCUS_ONLY, wake(PLAYING, true, 1_000))
        assertEquals(Note.FAILED, note(UNAVAILABLE, true, 3_000))
    }

    @Test fun headsetTransitionCancelsSpeakerPathAndUnknownOutputHasBoundedGrace() {
        assertEquals(Wake.WAIT, wake(ROUTE_PENDING, false, 200))
        assertEquals(Wake.CANCEL, wake(ROUTE_PENDING, false, 1_000))
        assertEquals(Wake.CANCEL, wake(ROUTE_CHANGED, false, 200))
        assertEquals(Note.FAILED, note(ROUTE_CHANGED, true, 200))
    }

    @Test fun delayedMicCannotGiveFalseStartAndAnnouncementsAreOneShot() {
        assertEquals(Note.WAIT, note(PAUSED, false, 0))
        assertEquals(Note.WAIT, note(PAUSED, false, 400))
        assertEquals(Note.ANNOUNCE, note(PAUSED, true, 500))
        assertEquals(Note.WAIT, note(PAUSED, true, 1_500))
        pause.announcementFinished(2_000)
        assertEquals(Note.BEEP, note(PAUSED, true, 2_000))
        assertEquals(Note.WAIT, note(PAUSED, true, 2_080))
    }

    @Test fun micTimeoutDoesNotPlayStartAnnouncement() {
        assertEquals(Note.WAIT, note(PAUSED, false, 0))
        assertEquals(Note.FAILED, note(PAUSED, false, 3_000))
    }

    @Test fun restartDuringAnnouncementRequiresFreshPauseBeforeBeep() {
        assertEquals(Note.WAIT, note(PAUSED, true, 0))
        assertEquals(Note.ANNOUNCE, note(PAUSED, true, 160))
        pause.announcementFinished(1_800)
        assertEquals(Note.WAIT, note(PLAYING, true, 1_800))
        assertEquals(Note.WAIT, note(PAUSED, true, 1_920))
        assertEquals(Note.WAIT, note(PAUSED, false, 2_040))
        assertEquals(Note.BEEP, note(PAUSED, true, 2_120))
        assertTrue(pause.repeatBeep(2_340))
        assertEquals(Note.WAIT, note(PAUSED, true, 2_350))
        assertEquals(Note.BEEP, note(PAUSED, true, 2_470))
        assertFalse(pause.repeatBeep(2_690))
    }

    @Test fun cannotHoldTheMicIndefinitelyIfMediaRefusesToPauseAgain() {
        note(PAUSED, true, 0)
        assertEquals(Note.ANNOUNCE, note(PAUSED, true, 120))
        pause.announcementFinished(1_800)
        assertEquals(Note.WAIT, note(PLAYING, true, 1_800))
        assertEquals(Note.FAILED, note(PLAYING, true, 4_800))
    }
}
