package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class WakeTraceTest {
    @Test fun loggingRequiresConsentAndAudioIsIndependent() {
        val settings = WakeLogSettings()
        assertFalse(settings.enabled)
        assertFalse(settings.copy(enabled = true).audio)
        assertFalse(settings.copy(enabled = true).titles)
    }

    @Test fun multipleEnginesAndOneOutcomeRemainBoundToTheSameTurn() {
        val trace = WakeTrace(10_000L)
        trace.add("wakeDbfs" to -44.25, "missing" to Double.NaN, "mic" to "headset 2a:AA:01:02:ff:FF",
            "template" to floatArrayOf(.2f))
        trace.transcript("wake_native", "hey notes", "accepted", 9_950L)
        trace.transcript("command_local", "", "no match", 12_500L)
        trace.transcript("command_scrib", "record", "accepted", 12_700L)
        assertTrue(trace.finish("command", "Record", 12_701L))
        trace.add("wakeDbfs" to 0)
        trace.transcript("command_google", "play", "stale", 13_500L)
        assertFalse(trace.finish("cancelled", null, 14_000L))
        assertEquals(2701L, trace.durationMs)
        assertEquals("Record", trace.command)
        assertEquals(-44.25, trace.fields.getDouble("wakeDbfs"), 0.0)
        assertEquals("headset [address]", trace.fields.getString("mic"))
        assertTrue(trace.fields.isNull("missing"))
        assertTrue(trace.fields.isNull("template"))
        assertEquals(3, trace.transcripts.length())
        assertEquals(0L, trace.transcripts.getJSONObject(0).getLong("afterWakeMs"))
        assertEquals("", trace.transcripts.getJSONObject(1).getString("text"))
        assertEquals(2700L, trace.transcripts.getJSONObject(2).getLong("afterWakeMs"))
    }

    @Test fun excessiveOrUnknownTranscriptsAreBoundedAndNeverSupplyACommand() {
        val trace = WakeTrace(0L)
        trace.transcript("command_scrib", null, "unavailable", 1L)
        repeat(46) { trace.transcript("command_local", "x".repeat(4_000), null, 2L) }
        assertTrue(trace.finish("no_command", null, 4_000L))
        assertTrue(trace.transcripts.getJSONObject(0).isNull("text"))
        assertEquals(320, trace.transcripts.getJSONObject(1).getString("text").length)
        assertEquals(40, trace.transcripts.length())
        assertTrue(trace.fields.getBoolean("transcriptsTruncated"))
        assertNull(trace.command)
    }
}
