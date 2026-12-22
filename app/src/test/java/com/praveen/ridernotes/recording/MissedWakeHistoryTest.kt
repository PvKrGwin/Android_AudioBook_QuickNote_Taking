package com.praveen.ridernotes.recording

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MissedWakeHistoryTest {
    private val current = MissedWakeHistory.Scope(2, 1, 0)
    private val history = MissedWakeHistory()
    private val first = ShortArray(8_000) { 1 }
    private val second = ShortArray(8_000) { 2 }

    @Test fun missedAudioRequiresIndependentConsentAndMasterLogging() {
        val old = JSONObject().put("enabled", true).put("audio", true).put("titles", true)
        assertFalse(WakeLogSettings.parse(old).allowMissed)
        val optedIn = WakeLogSettings(enabled = true, audio = false, missed = true)
        assertEquals(optedIn, WakeLogSettings.parse(optedIn.json()))
        assertTrue(optedIn.allowMissed)
        assertFalse(optedIn.copy(enabled = false).allowMissed)
        assertFalse(WakeLogSettings.parse(optedIn.copy(enabled = false).json()).missed)
        assertFalse(WakeLogSettings().allowMissed)
    }

    @Test fun aNewOwnershipWindowOrMicRouteCannotBorrowOlderSamples() {
        for (next in listOf(current.copy(window = 3), current.copy(route = 2), current.copy(ownerRevision = 1))) {
            val reader = MissedWakeHistory()
            reader.observe(current, first, first.size, 500L, "PHONE", true)
            assertNull(reader.take(next, 510L, false))
            reader.observe(current, first, first.size, 1000L, "PHONE", true)
            reader.observe(next, second, second.size, 1500L, "PHONE", false)
            assertArrayEquals(second, reader.take(next, 1501L, false)!!.samples)
        }
        history.observe(current, first, first.size, 500L, "PHONE", true)
        history.observe(current, second, second.size, 1000L, "HEADSET", false)
        val report = history.take(current, 1010L, true)!!
        assertEquals("HEADSET", report.input)
        assertFalse(report.speakerPlaying)
        assertTrue(report.probePending)
        assertEquals(10L, report.lastSampleAgeMs)
        assertArrayEquals(second, report.samples)
    }

    @Test fun suspensionAndCloseDiscardTheIdleBufferAndRejectStaleTaps() {
        history.observe(current, first, first.size, 500L, "PHONE", false)
        history.observe(null, second, second.size, 1000L, "PHONE", false)
        assertNull(history.take(current, 1010L, false))
        history.observe(current, first, first.size, 1500L, "PHONE", false)
        history.reset()
        assertNull(history.take(current, 1520L, false))
        history.observe(current, second, second.size, 2000L, "PHONE", false)
        assertNull(history.take(null, 2010L, false))
        assertNull(history.take(current, 2020L, false))
    }

    @Test fun onlyRecentRejectionsAreAttachedAndDoubleTapsDoNotDuplicateEvidence() {
        history.observe(current, first, first.size, 500L, "PHONE", true)
        val rejection = MissedWakeRejection(440L, "Hey Notes", -54.0, "Below minimum")
        history.rejected(current, rejection)
        history.rejected(current.copy(route = 2), rejection.copy(reason = "Wrong mic"))
        val report = history.take(current, 510L, false)!!
        assertEquals(rejection, report.rejection)
        assertTrue(report.speakerPlaying)
        assertArrayEquals(first, report.samples)
        history.observe(current, second, second.size, 1000L, "PHONE", true)
        assertNull(history.take(current, 1010L, false))
        history.observe(current, second, second.size, 1500L, "PHONE", true)
        history.rejected(current, rejection)
        val next = history.take(current, 1510L, false)!!
        assertNull(next.rejection)
        assertArrayEquals(second + second, next.samples)
    }

    @Test fun endingASessionRemovesItsActionToken() {
        val active = HandsFreeSession.State(startedAtElapsedMs = 42L, missedWakeToken = "reader")
        assertNull(active.ended("Finished").missedWakeToken)
    }
}
