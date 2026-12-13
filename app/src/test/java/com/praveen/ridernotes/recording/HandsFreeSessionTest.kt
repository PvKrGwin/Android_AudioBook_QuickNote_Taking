package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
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

    @Test
    fun endingKeepsRecognizedWordsButClearsActiveOwnership() {
        val listening = HandsFreeSession.State(
            startedAtElapsedMs = 5_000L,
            diagnostics = "Phone microphone · wake cue completed",
            lastWakePhrase = "PANDA NODES",
            lastCommand = "record",
            lastCommandEngine = "Local streaming",
            lastCommandDecodeMs = 12L,
            lastVoiceStopSource = "Local keyword detector",
            controlOwner = ControlOwner.BLUETOOTH,
            controlPhase = ControlPhase.ACTIVE,
            suspendedForOwner = true
        )
        val ended = listening.ended(HandsFreeEndReason.APP_OPEN.message)
        assertFalse(ended.isActive)
        assertEquals(0L, ended.expiresAtElapsedMs)
        assertNull(ended.controlOwner)
        assertNull(ended.controlPhase)
        assertFalse(ended.suspendedForOwner)
        assertEquals(listening.diagnostics, ended.diagnostics)
        assertEquals("PANDA NODES", ended.lastWakePhrase)
        assertEquals("record", ended.lastCommand)
        assertEquals("Local streaming", ended.lastCommandEngine)
        assertEquals(12L, ended.lastCommandDecodeMs)
        assertEquals(listening.lastVoiceStopSource, ended.lastVoiceStopSource)
        assertEquals(HandsFreeEndReason.APP_OPEN.message, ended.message)
    }
}

