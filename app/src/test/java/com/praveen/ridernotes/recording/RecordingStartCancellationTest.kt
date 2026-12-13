package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStartCancellationTest {
    private val first = ControlLease("first", ControlOwner.BLUETOOTH)
    private val next = ControlLease("next", ControlOwner.HANDS_FREE)

    @Test fun matchingStartConsumesThePendingStopOnlyOnce() {
        val cancellation = RecordingStartCancellation()
        cancellation.request(first, forCall = false)
        assertEquals(first, cancellation.takeForStart(first)?.lease)
        assertNull(cancellation.takeForStart(first))
    }

    @Test fun oldStopCannotCancelANewerOperation() {
        val cancellation = RecordingStartCancellation()
        cancellation.request(first, forCall = false)
        assertNull(cancellation.takeForStart(next))
        assertNull(cancellation.takeForStart(first))
    }

    @Test fun releasingOwnershipDiscardsAnUndeliveredStartCancellation() {
        val cancellation = RecordingStartCancellation()
        cancellation.request(first, forCall = false)
        cancellation.retainFor(null)
        assertNull(cancellation.takeForStart(first))
    }

    @Test fun aLaterManualStopDoesNotRemoveTheIncomingCallSafetyFlag() {
        val cancellation = RecordingStartCancellation()
        cancellation.request(first, forCall = true)
        cancellation.request(first, forCall = false)
        assertTrue(cancellation.takeForStart(first)?.forCall == true)
    }
}
