package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceCommandFeedback.Cue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreePassiveCueTest {
    @Test fun timeoutNeverBorrowsAPlayerOnEitherWakeRoute() {
        for (speakerWake in listOf(false, true)) {
            for (playingAtWake in listOf(false, true)) {
                assertFalse(canPauseForHandsFreeCue(Cue.WAKE_SUSPENDED, speakerWake, playingAtWake))
            }
        }
    }

    @Test fun spokenPromptsRespectTheSpeakerHoldAndInitiallyPausedMedia() {
        for (cue in listOf(Cue.REWIND_AMOUNT, Cue.RECORD_UNAVAILABLE, Cue.STORAGE_FULL, Cue.SESSION_CLOSE)) {
            assertFalse(canPauseForHandsFreeCue(cue, speakerWake = true, playingAtWake = true))
            assertFalse(canPauseForHandsFreeCue(cue, speakerWake = false, playingAtWake = false))
            assertTrue(canPauseForHandsFreeCue(cue, speakerWake = false, playingAtWake = true))
        }
    }
}
