package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeOwnershipLifecycleTest {
    @Test fun enabledListeningResumesOnlyAfterTheOwnerAndRecordingCleanupFinish() {
        for (owner in ControlOwner.entries) {
            val lease = ControlLease("operation", owner)
            assertFalse(shouldResumeHandsFreeListening(true, lease, false, false))
            assertFalse(shouldResumeHandsFreeListening(true, lease, true, false))
        }
        assertFalse(shouldResumeHandsFreeListening(true, null, true, false))
        assertFalse(shouldResumeHandsFreeListening(true, null, false, true))
        assertTrue(shouldResumeHandsFreeListening(true, null, false, false))
    }

    @Test fun endingListeningWhileSuspendedPreventsAutomaticRearm() {
        assertFalse(shouldResumeHandsFreeListening(false, ControlLease("button", ControlOwner.BLUETOOTH), false, false))
        assertFalse(shouldResumeHandsFreeListening(false, null, false, false))
    }
}
