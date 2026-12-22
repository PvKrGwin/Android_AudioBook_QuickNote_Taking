package com.praveen.ridernotes.recording

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class WakeLogFilterTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val today = LocalDate.of(2026, 3, 29)

    private fun event(
        id: String,
        label: WakeLabel = WakeLabel.TP,
        output: String? = "phone_speaker",
        time: String = "2026-03-29T10:00:00Z"
    ) = WakeEntry(
        JSONObject().put("id", id).put("timeUtcMs", Instant.parse(time).toEpochMilli())
            .put("output", output).put("fields", JSONObject().put("wakeInput", "PHONE")),
        WakeReview(label)
    )

    @Test fun labelChoicesCombineWithExactPlaybackRouteAndDateWhilePreservingOrder() {
        val entries = listOf(
            event("one", WakeLabel.FN, "bluetooth"),
            event("two", WakeLabel.FP),
            event("three", WakeLabel.TP, "bluetooth"),
            event("four", WakeLabel.FP, "bluetooth"),
            event("five", WakeLabel.PENDING, null),
            event("six", WakeLabel.FP, "other_or_mixed"),
            event("seven", WakeLabel.FN, "unknown"),
            event("eight", WakeLabel.FN, "bluetooth", "2026-03-28T15:00:00Z")
        )
        assertEquals(entries, WakeLogFilter().apply(entries))
        val filter = WakeLogFilter(setOf(WakeLabel.FP, WakeLabel.FN), WakeOutputFilter.BLUETOOTH, WakeDateFilter.TODAY)
        assertEquals(listOf("one", "four"), filter.apply(entries, berlin, today).map { it.id })
        val speakers = filter.copy(output = WakeOutputFilter.SPEAKER)
        assertEquals(listOf("two"), speakers.apply(entries, berlin, today).map { it.id })
        for (label in WakeLabel.entries) {
            val only = WakeLogFilter(labels = setOf(label))
            assertEquals(entries.filter { it.review.label == label }, only.apply(entries))
        }
    }

    @Test fun noLabelsAndIncompleteOrReversedRangesFailClosed() {
        val custom = WakeLogFilter(date = WakeDateFilter.CUSTOM)
        val entries = listOf(event("one"))
        for (filter in listOf(
            WakeLogFilter(labels = emptySet()), custom, custom.copy(from = today), custom.copy(through = today),
            custom.copy(from = today.plusDays(1), through = today)
        )) {
            assertFalse(filter.valid)
            assertTrue(filter.apply(entries, berlin, today).isEmpty())
        }
        assertTrue(custom.copy(from = today, through = today).valid)
        assertTrue(WakeLogFilter().apply(emptyList()).isEmpty())
    }

    @Test fun todayFollowsLocalMidnightAcrossTheShortDayInMarch() {
        val entries = listOf(
            event("before", time = "2026-03-28T22:59:59.999Z"),
            event("first", time = "2026-03-28T23:00:00Z"),
            event("last", time = "2026-03-29T21:59:59.999Z"),
            event("after", time = "2026-03-29T22:00:00Z")
        )
        val filter = WakeLogFilter(date = WakeDateFilter.TODAY)
        assertEquals(listOf("first", "last"), filter.apply(entries, berlin, today).map { it.id })
        assertEquals(listOf("last", "after"), filter.apply(entries, ZoneId.of("UTC"), today).map { it.id })
    }

    @Test fun customRangeIncludesBothLocalEndpointsAndBothOccurrencesOfTheRepeatedHour() {
        val firstDay = LocalDate.of(2026, 10, 24)
        val lastDay = firstDay.plusDays(1)
        val entries = listOf(
            event("before", time = "2026-10-23T21:59:59.999Z"),
            event("first", time = "2026-10-23T22:00:00Z"),
            event("summer", time = "2026-10-25T00:30:00Z"),
            event("winter", time = "2026-10-25T01:30:00Z"),
            event("last", time = "2026-10-25T22:59:59.999Z"),
            event("after", time = "2026-10-25T23:00:00Z")
        )
        val filter = WakeLogFilter(date = WakeDateFilter.CUSTOM, from = firstDay, through = lastDay)
        assertEquals(listOf("first", "summer", "winter", "last"), filter.apply(entries, berlin).map { it.id })
        val singleDay = filter.copy(from = lastDay)
        assertEquals(listOf("summer", "winter", "last"), singleDay.apply(entries, berlin).map { it.id })
    }

    @Test fun selectionKeepsCheckedIdsAcrossPagesAndExcludesHiddenExpiredOrNewEvents() {
        val entries = (1..15).map { event(it.toString()) } + event("hidden", WakeLabel.FP)
        val checked = setOf("2", "7", "14", "hidden", "removed")
        val matches = WakeLogFilter(labels = setOf(WakeLabel.TP)).apply(entries)
        assertEquals(setOf("2", "7", "14"), matches.selectedWakeIds(checked))
        assertTrue(matches.selectedWakeIds(emptySet()).isEmpty())
        assertTrue(matches.selectedWakeIds(setOf("removed", "hidden")).isEmpty())
        assertTrue(emptyList<WakeEntry>().selectedWakeIds(checked).isEmpty())
    }
}
