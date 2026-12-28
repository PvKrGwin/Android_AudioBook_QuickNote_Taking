package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RiderMissedWakeTileTest {
    private val session = HandsFreeSession.State(startedAtElapsedMs = 100L, missedWakeToken = "live")

    @Test
    fun bothOptInsAreRequiredEvenWhenAnOldTokenStillExists() {
        for (settings in listOf(
            WakeLogSettings(),
            WakeLogSettings(enabled = true, audio = true),
            WakeLogSettings(missed = true)
        )) {
            val status = session.missedWakeTileStatus(settings.allowMissed, 101L)
            assertEquals(MissedWakeTileStatus.DISABLED, status)
            assertTrue(status.hint.contains("Log hands-free wake events"))
            assertTrue(status.hint.contains("Save missed wakes (FN)"))
        }
    }

    @Test
    fun aLiveBufferDoesNotRequireOtherAudioLoggingOrNotificationPermission() {
        val settings = WakeLogSettings(enabled = true, missed = true, notifications = false, audio = false)
        assertEquals(MissedWakeTileStatus.READY, session.missedWakeTileStatus(settings.allowMissed, 101L))
    }

    @Test
    fun inactiveOrExpiredSessionsCannotDispatch() {
        for (state in listOf(HandsFreeSession.State(), session.ended(null), session.copy(startedAtElapsedMs = 0L))) {
            assertEquals(MissedWakeTileStatus.IDLE, state.missedWakeTileStatus(true, 101L))
        }
        assertEquals(MissedWakeTileStatus.IDLE, session.missedWakeTileStatus(true, session.expiresAtElapsedMs))
    }

    @Test
    fun aMicrophoneHandoffMustPublishItsOwnToken() {
        for (token in listOf(null, "", " ")) {
            val opening = session.copy(missedWakeToken = token)
            assertEquals(MissedWakeTileStatus.WAITING, opening.missedWakeTileStatus(true, 101L))
        }
        val ready = session.copy(missedWakeToken = "replacement")
        assertEquals(MissedWakeTileStatus.READY, ready.missedWakeTileStatus(true, 102L))
    }

    @Test
    fun commandsNotesAndEnvironmentalSuspensionBlockMarks() {
        val paused = listOf(session.copy(suspendedForOwner = true), session.copy(suspendedForEnvironment = true)) +
            ControlOwner.entries.map { session.copy(controlOwner = it) }
        for (state in paused) {
            assertEquals(MissedWakeTileStatus.PAUSED, state.missedWakeTileStatus(true, 101L))
        }
    }
}
