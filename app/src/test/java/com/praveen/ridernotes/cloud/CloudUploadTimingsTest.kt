package com.praveen.ridernotes.cloud

import org.junit.Assert.*
import org.junit.Test

class CloudUploadTimingsTest {
    @Test fun lateReportIsHiddenIfEitherDestinationChangedBeforeThePreferenceWrite() {
        val original = CloudUploadTimingScope("cloud1-old", "cloud2-old")
        // Model the race where cancellation cleared timings, then an old worker
        // completed its preference write after the user chose different folders.
        val lateWrite = ScopedUploadTiming(original, "Total: 12.5 s")
        assertNull(lateWrite.visibleFor(original.copy(primaryUri = "cloud1-new")))
        assertNull(lateWrite.visibleFor(original.copy(secondaryUri = "cloud2-new")))
        assertNull(lateWrite.visibleFor(original.copy(secondaryUri = null)))
        assertNull(lateWrite.visibleFor(CloudUploadTimingScope(null, null)))
    }

    @Test fun failedAttemptReportRemainsVisibleForItsSameDestinations() {
        val original = CloudUploadTimingScope("cloud1", null)
        val failedAttempt = ScopedUploadTiming(original, "Verifying: 7.0 s\nTotal: 12.5 s")
        assertEquals(failedAttempt.summary, failedAttempt.visibleFor(original))
    }

    @Test fun providerWritesAndReadbackHaveSeparateElapsedTotalsIncludingFailures() {
        var now = 0L
        val phases = mutableListOf<CloudUploadTimings.Phase>()
        val timing = CloudUploadTimings({ now }) { phases += it }
        timing.measure(CloudUploadTimings.Phase.PREPARING) { now += 1_500L }
        repeat(2) { timing.measure(CloudUploadTimings.Phase.SENDING) { now += 2_000L } }
        assertThrows(IllegalStateException::class.java) {
            timing.measure(CloudUploadTimings.Phase.VERIFYING) { now += 7_000L; error("provider read failed") }
        }
        assertEquals(4_000L, timing.elapsed(CloudUploadTimings.Phase.SENDING))
        assertEquals(7_000L, timing.elapsed(CloudUploadTimings.Phase.VERIFYING))
        assertTrue(timing.summary().contains("Total: 12.5 s"))
        assertTrue(timing.summary(3_000L).contains("Waiting to start: 3.0 s"))
        assertTrue(timing.summary(3_000L).contains("Total: 15.5 s"))
        assertEquals(CloudUploadTimings.Phase.VERIFYING, phases.last())
    }
}
