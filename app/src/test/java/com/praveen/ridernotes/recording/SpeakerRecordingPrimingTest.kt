package com.praveen.ridernotes.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerRecordingPrimingTest {
    private val gate = SpeakerRecordingPriming()
    private val silent = ShortArray(640)
    private val quiet = ShortArray(640) { if (it % 2 == 0) 1 else -1 }

    @Test fun emptyOrAllZeroReadsCannotAnnounceReadiness() {
        assertFalse(gate.observe(quiet, 0, 0L))
        repeat(30) { assertFalse(gate.observe(silent, 640, it * 40L)) }
        assertFalse(gate.beginSaving(1_200L))
        assertFalse(gate.saving)
    }

    @Test fun evenVerySoftInputWorksAndCallbackIsOneShot() {
        assertFalse(gate.observe(quiet, 640, 40L))
        assertFalse(gate.beginSaving(40L))
        assertTrue(gate.observe(quiet, 640, 80L))
        // Incoming announcement and beep PCM do not open the file or re-fire readiness.
        repeat(50) { assertFalse(gate.observe(quiet, 640, 120L + 40L * it)) }
        assertFalse(gate.saving)
        assertTrue(gate.beginSaving(2_100L))
        assertTrue(gate.saving)
        assertFalse(gate.beginSaving(2_101L))
    }

    @Test fun onlyValidSamplesInContiguousReadsQualify() {
        val tail = ShortArray(640).apply { this[639] = 1 }
        assertFalse(gate.observe(quiet, 640, 40L))
        assertFalse(gate.observe(tail, 639, 80L))
        assertFalse(gate.observe(quiet, 640, 120L))
        assertFalse(gate.observe(quiet, 640, 560L))
        assertFalse(gate.observe(quiet, 320, 580L))
        assertTrue(gate.observe(quiet, 320, 600L))
    }

    @Test fun lostInputOrSilencingDuringAnnouncementPreventsSaving() {
        assertFalse(gate.observe(quiet, 640, 40L))
        assertTrue(gate.observe(quiet, 640, 80L))
        assertFalse(gate.beginSaving(400L))
        repeat(20) { assertFalse(gate.observe(silent, 640, 440L + 40L * it)) }
        assertFalse(gate.beginSaving(1_200L))
        assertFalse(gate.saving)
    }

    @Test fun anInFlightReadCannotReopenAfterCancellation() {
        assertFalse(gate.observe(quiet, 640, 40L))
        assertTrue(gate.observe(quiet, 640, 80L))
        gate.close()
        assertFalse(gate.observe(quiet, 640, 120L))
        assertFalse(gate.beginSaving(120L))
        assertFalse(gate.saving)
    }
}
