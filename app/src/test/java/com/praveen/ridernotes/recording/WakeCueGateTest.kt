package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeCueGateTest {
    @Test fun playerCompletionAndWatchdogCannotOpenTheWindowTwice() {
        val gate = WakeCueGate()
        gate.begin(1L)
        assertTrue(gate.complete(1L))
        assertFalse(gate.complete(1L))
    }

    @Test fun aLatePlayerCallbackCannotFinishANewerWakeCue() {
        val gate = WakeCueGate()
        gate.begin(1L)
        gate.begin(3L)
        assertFalse(gate.complete(1L))
        assertTrue(gate.complete(3L))
    }

    @Test fun cancellationDiscardsTheOldCallbackAndAllowsAnotherWake() {
        val gate = WakeCueGate()
        gate.begin(1L)
        gate.cancel()
        assertFalse(gate.complete(1L))
        gate.begin(3L)
        assertTrue(gate.complete(3L))
    }
}
