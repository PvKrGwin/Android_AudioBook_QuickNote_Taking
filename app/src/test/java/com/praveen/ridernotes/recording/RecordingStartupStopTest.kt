package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStartupStopTest {
    @Test
    fun duplicateStopIsIgnoredOnlyWhileMicrophoneIsPreparing() {
        assertTrue(RecordingController.shouldIgnoreStartupStop(false, 1_000L, 900L))
        assertFalse(RecordingController.shouldIgnoreStartupStop(true, 1_000L, 900L))
    }

    @Test
    fun longStartupStillAllowsCancel() {
        assertFalse(RecordingController.shouldIgnoreStartupStop(false, 1_000L, 2_000L))
    }
}
