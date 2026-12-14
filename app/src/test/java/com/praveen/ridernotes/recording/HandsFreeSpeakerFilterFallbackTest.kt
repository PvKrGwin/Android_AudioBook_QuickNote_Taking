package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class HandsFreeSpeakerFilterFallbackTest {
    @Test fun anAttachedFilterStartFailureAllowsOnlyOneUnfilteredRetry() {
        val fallback = HandsFreeSpeakerFilterFallback()
        assertFalse(fallback.disabled)

        assertTrue(fallback.onStartFailure(filtersAttached = true))
        assertTrue(fallback.disabled)
        assertFalse(fallback.onStartFailure(filtersAttached = false))
        assertFalse(fallback.onStartFailure(filtersAttached = true))
        assertTrue(fallback.disabled)
    }

    @Test fun disabledOptionAndBluetoothFailuresDoNotStartAnUnfilteredRetry() {
        val scenarios = listOf(
            useHandsFreeSpeakerFilters(echoCancelled = false, externalOutput = false),
            useHandsFreeSpeakerFilters(echoCancelled = true, externalOutput = true),
            useHandsFreeSpeakerFilters(echoCancelled = true, externalOutput = false,
                bluetoothCommand = true)
        )
        for (filtersAttached in scenarios) {
            val fallback = HandsFreeSpeakerFilterFallback()
            assertFalse(filtersAttached)
            assertFalse(fallback.onStartFailure(filtersAttached))
            assertFalse(fallback.disabled)
        }
    }

    @Test fun unavailableOrRejectedEffectsCannotHideAnUnrelatedStartFailure() {
        val fallback = HandsFreeSpeakerFilterFallback()
        assertTrue(useHandsFreeSpeakerFilters(echoCancelled = true, externalOutput = false))
        // Requesting filters is insufficient: at least one must actually attach.
        assertFalse(fallback.onStartFailure(filtersAttached = false))
        assertFalse(fallback.disabled)
    }

    @Test fun returningFromBluetoothToSpeakerDoesNotResetTheFallback() {
        val fallback = HandsFreeSpeakerFilterFallback()
        assertTrue(fallback.onStartFailure(filtersAttached = true))
        for (externalOutput in listOf(true, false, true, false)) {
            val useFilters = useHandsFreeSpeakerFilters(
                echoCancelled = true, externalOutput = externalOutput
            ) && !fallback.disabled
            assertFalse(useFilters)
            assertFalse(fallback.onStartFailure(filtersAttached = useFilters))
        }
        assertTrue(fallback.disabled)
    }

    @Test fun startingANewCaptureGetsItsOwnSingleFallbackBudget() {
        val earlierCapture = HandsFreeSpeakerFilterFallback()
        assertTrue(earlierCapture.onStartFailure(filtersAttached = true))
        assertTrue(earlierCapture.disabled)

        val newCapture = HandsFreeSpeakerFilterFallback()
        assertFalse(newCapture.disabled)
        assertTrue(newCapture.onStartFailure(filtersAttached = true))
        assertFalse(newCapture.onStartFailure(filtersAttached = true))
        assertTrue(earlierCapture.disabled)
    }
}
