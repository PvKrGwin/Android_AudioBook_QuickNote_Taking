package com.praveen.ridernotes.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchLoadingBarTest {
    @Test fun fastLaunchTakesTwoAndAHalfSecondsFromTheFirstFrame() {
        val scan = LaunchScan()
        assertEquals(0f, scan.fill(0, true, true), 0f)
        assertEquals(.5f, scan.fill(1_250, true, true), 0f)
        assertTrue(scan.fill(2_499, true, true) < 1f)
        assertEquals(1f, scan.fill(2_500, true, true), 0f)
    }

    @Test fun slowReadDrivesThePipeAndFinishesAsSoonAsTheListIsPublished() {
        val scan = LaunchScan()
        scan.fileRead(1, 4)
        val first = scan.fill(2_500, false, true)
        assertTrue(first > 0f)
        assertEquals(first, scan.fill(3_000, false, true), 0f)
        scan.fileRead(3, 4)
        val later = scan.fill(3_500, false, true)
        assertTrue(later > first)
        scan.fileRead(4, 4)
        val sortedPending = scan.fill(3_900, false, true)
        assertTrue(sortedPending > later && sortedPending < 1f)
        assertEquals(1f, scan.fill(4_000, true, true), 0f)
    }

    @Test fun wallpaperOrFallbackMustBeReadyEvenOnAVerySlowDevice() {
        val scan = LaunchScan()
        assertTrue(scan.fill(12_000, true, false) < 1f)
        assertEquals(1f, scan.fill(12_001, true, true), 0f)
    }

    @Test fun emptyLibraryNeedsNoFileCallbacks() {
        val scan = LaunchScan()
        assertTrue(scan.fill(500, false, true) < 1f)
        assertEquals(1f, scan.fill(2_500, true, true), 0f)
    }

    @Test fun supersededScanCannotReverseTheScooterOrFinishEarly() {
        val scan = LaunchScan()
        scan.fileRead(90, 100)
        val high = scan.fill(2_800, false, true)
        scan.fileRead(1, 120)
        assertEquals(high, scan.fill(3_000, false, true), 0f)
        assertEquals(high, scan.fill(3_100, false, false), 0f)
        scan.fileRead(120, 120)
        assertTrue(scan.fill(3_200, false, true) < 1f)
        assertEquals(1f, scan.fill(3_300, true, true), 0f)
    }

    @Test fun bothReadinessSignalsAndTheMinimumAreRequiredInEveryOrder() {
        for (notesAt in listOf(0, 1_000, 3_000, 6_000)) {
            for (artAt in listOf(0, 1_500, 4_000, 6_000)) {
                val scan = LaunchScan()
                var previous = 0f
                for (ms in 0..6_000 step 10) {
                    if (ms < notesAt) scan.fileRead(ms, notesAt)
                    val current = scan.fill(ms.toLong(), ms >= notesAt, ms >= artAt)
                    assertTrue(current in previous..1f)
                    assertEquals(ms >= maxOf(2_500, notesAt, artAt), current == 1f)
                    previous = current
                }
            }
        }
    }
}
