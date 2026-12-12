package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeSessionTest {
    @Test
    fun reminderIsScheduledThirtyMinutesAfterArming() {
        val idle = HandsFreeSession.State()
        assertFalse(idle.isActive)
        assertEquals(0L, idle.reminderAtElapsedMs)

        val armed = HandsFreeSession.State(startedAtElapsedMs = 5_000L)
        assertTrue(armed.isActive)
        assertEquals(1_805_000L, armed.reminderAtElapsedMs)
    }

    @Test
    fun stopThresholdIsStrictlyBelowFifteenPercent() {
        assertTrue(HandsFreeSession.batteryTooLow(14))
        assertFalse(HandsFreeSession.batteryTooLow(15))
        assertFalse(HandsFreeSession.batteryTooLow(null))
    }
}
