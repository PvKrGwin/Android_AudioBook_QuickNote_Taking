package com.praveen.ridernotes.appearance

import org.junit.Assert.*
import org.junit.Test

class RiderStartupMusicTest {
    @Test fun startupCueDoesNotOverrideAudioOrTheUserPreference() {
        assertTrue(canStartOpeningMusic(true, false, false, true))
        assertFalse(canStartOpeningMusic(false, false, false, true))
        assertFalse(canStartOpeningMusic(true, true, false, true))
        assertFalse(canStartOpeningMusic(true, false, true, true))
        assertFalse(canStartOpeningMusic(true, false, false, false))
    }
}
