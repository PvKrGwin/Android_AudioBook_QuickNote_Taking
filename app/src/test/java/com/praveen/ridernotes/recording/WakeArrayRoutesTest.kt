package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.WakeArrayRoutes.Attempt
import com.praveen.ridernotes.recording.WakeArrayRoutes.Port
import org.junit.Assert.*
import org.junit.Test

class WakeArrayRoutesTest {
    private val triple = Port(listOf(1, 2, 3), listOf(16_000, 48_000), listOf(7))

    @Test fun anAdvertisedThreeChannelInputStillRequestsOnlyTwoSlots() {
        assertEquals(5, triple.pairMask())
        assertEquals(5, triple.copy(indexMasks = emptyList()).pairMask())
        assertEquals(6, triple.copy(indexMasks = listOf(7, 6)).pairMask())
        assertEquals(9, triple.copy(indexMasks = listOf(13)).pairMask())
        assertNull(Port(listOf(1)).pairMask())
        assertNull(Port(listOf(1, 2), indexMasks = listOf(0, 1, 2)).pairMask())
    }

    @Test fun oneFailedTrialCannotLoopOrLoseTheOriginalRecognitionFallback() {
        val plan = WakeArrayRoutes(listOf(triple), true, 3, 1)
        val expected = listOf(Attempt(0, true, 5), Attempt(0, true),
            Attempt(0, false, 5), Attempt(0, false))
        for (next in expected) {
            assertEquals(next, plan.next(idlePhone = true, needsFilters = false))
            // Return from a command to the same working choice.
            assertNull(plan.next(idlePhone = false, needsFilters = false))
            assertEquals(next, plan.next(idlePhone = true, needsFilters = false))
            plan.reject(next, "unverified")
        }
        assertNull(plan.next(idlePhone = true, needsFilters = false))
        assertEquals(4, plan.failureCount)
        assertEquals("unverified", plan.reason)
        assertTrue(expected.last().legacy)
    }

    @Test fun loudspeakerProtectionSkipsRawWithoutDisablingItForLaterIdleUse() {
        val plan = WakeArrayRoutes(listOf(triple), true, 3, 3)
        val standard = plan.next(true, true)!!
        assertFalse(standard.raw)
        plan.reject(standard, "processed")
        assertTrue(plan.next(true, true)!!.legacy)
        assertTrue(plan.next(true, false)!!.raw)
        assertNull(plan.next(false, true))
        assertNull(plan.next(false, false))
    }

    @Test fun preferAWiderInputAndKeepTheOriginalPortAvailable() {
        val plan = WakeArrayRoutes(listOf(Port(listOf(1), listOf(16_000)),
            triple.copy(rates = listOf(48_000))), false, 3, 0)
        for (trial in listOf(Attempt(1, false, 5), Attempt(1, false), Attempt(0, false))) {
            assertEquals(trial, plan.next(true, false))
            plan.reject(trial, "mapping unavailable")
        }
        assertNull(plan.next(true, false))
        assertTrue(plan.summary.contains("Built-in mics 3 · positions 0"))
        assertTrue(plan.summary.contains("1/2/3 ch"))
        assertTrue(plan.summary.contains("16000/48000 Hz"))
        assertTrue(plan.summary.contains("unconfirmed"))
    }

    @Test fun missingCapabilitiesDoNotCreateImaginaryInputsOrUnboundedDiagnostics() {
        val noPorts = WakeArrayRoutes(emptyList(), true, 3, 0)
        assertNull(noPorts.next(true, false))
        val unknown = WakeArrayRoutes(listOf(Port()), false, null, null)
        assertTrue(unknown.next(true, false)!!.legacy)
        assertTrue(unknown.summary.contains("Built-in mics ? · positions ?"))
        val rates = (1..96).map { it * 1000 }
        val summary = WakeArrayRoutes(listOf(Port(rates = rates)), true, 3, 2).summary
        assertTrue(summary.contains("16000"))
        assertTrue(summary.contains("48000"))
        assertTrue(summary.length < 150)
    }
}
