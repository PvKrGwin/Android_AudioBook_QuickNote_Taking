package com.praveen.ridernotes.recording

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal enum class WakeOutputFilter(val title: String) {
    ALL("All"), SPEAKER("Loudspeaker"), BLUETOOTH("Bluetooth")
}

internal enum class WakeDateFilter(val title: String) {
    ALL("All"), TODAY("Today"), CUSTOM("Custom")
}

internal data class WakeLogFilter(
    val labels: Set<WakeLabel> = WakeLabel.entries.toSet(),
    val output: WakeOutputFilter = WakeOutputFilter.ALL,
    val date: WakeDateFilter = WakeDateFilter.ALL,
    val from: LocalDate? = null,
    val through: LocalDate? = null
) {
    val valid: Boolean get() = labels.isNotEmpty() &&
        (date != WakeDateFilter.CUSTOM || (from != null && through != null && from <= through))

    fun apply(
        entries: List<WakeEntry>,
        zone: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = LocalDate.now(zone)
    ): List<WakeEntry> {
        if (!valid) return emptyList()
        return entries.filter { event ->
            if (event.review.label !in labels) return@filter false
            // Bluetooth playback can still use the phone mic for wake detection.
            if (output == WakeOutputFilter.SPEAKER && event.output != "phone_speaker") return@filter false
            if (output == WakeOutputFilter.BLUETOOTH && event.output != "bluetooth") return@filter false
            if (date == WakeDateFilter.ALL) return@filter true
            // Both dates are inclusive, including 23- and 25-hour local days.
            val day = Instant.ofEpochMilli(event.time).atZone(zone).toLocalDate()
            if (date == WakeDateFilter.TODAY) day == today else day in checkNotNull(from)..checkNotNull(through)
        }
    }
}

/** Call on all filtered results before pagination. New arrivals stay unselected. */
internal fun List<WakeEntry>.selectedWakeIds(selected: Set<String>): Set<String> =
    mapNotNullTo(linkedSetOf()) { it.id.takeIf(selected::contains) }
