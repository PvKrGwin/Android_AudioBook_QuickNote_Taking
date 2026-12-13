package com.praveen.ridernotes.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import com.praveen.ridernotes.common.ClickEffectOutlinedButton as OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import com.praveen.ridernotes.common.ClickEffectTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class MediaRetentionSettings(
    val enabled: Boolean = false,
    val days: Int = 7,
    val dailyTime: LocalTime = LocalTime.MIDNIGHT,
    val unmeteredOnly: Boolean = true
) {
    fun cutoffDate(): LocalDate = LocalDate.now().minusDays(days.toLong())
    fun cutoffMillis(): Long = cutoffDate().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
}

fun storageSize(bytes: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return if (unit == 0) "$bytes B" else String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
}

@Composable
fun MediaStorageDialog(
    settings: MediaRetentionSettings,
    statistics: List<String>,
    status: String,
    busy: Boolean,
    unmeteredLabel: String,
    anyNetworkLabel: String,
    onSave: (MediaRetentionSettings) -> Unit,
    onRun: () -> Unit,
    onDownloadAll: () -> Unit,
    onDismiss: () -> Unit,
    onVerifyCloudDownload: (() -> Unit)? = null,
    scrollSecondaryActions: Boolean = false
) {
    var draft by remember(settings) { mutableStateOf(settings) }
    val timeFormat = remember { DateTimeFormatter.ofPattern("HH:mm") }
    var time by remember(settings) { mutableStateOf(settings.dailyTime.format(timeFormat)) }
    val parsed = remember(time) {
        time.takeIf { it.matches(Regex("(?:[01]\\d|2[0-3]):[0-5]\\d")) }
            ?.let { LocalTime.parse(it) }
    }
    val retentionControls: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Free up space on this device")
                Text("Notes, transcripts and Topic links stay visible.", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = draft.enabled, onCheckedChange = { draft = draft.copy(enabled = it) })
        }
        if (draft.enabled) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Keep media for", Modifier.weight(1f))
                OutlinedButton(enabled = draft.days > 1, onClick = { draft = draft.copy(days = draft.days - 1) }) { Text("−") }
                Text("${draft.days} ${if (draft.days == 1) "day" else "days"}")
                OutlinedButton(enabled = draft.days < 7, onClick = { draft = draft.copy(days = draft.days + 1) }) { Text("+") }
            }
            Text(
                "Eligible media was saved before ${draft.cutoffDate().format(DateTimeFormatter.ofPattern("d MMM yyyy"))}.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
    val storageDetails: @Composable () -> Unit = {
        if (draft.enabled) {
            Text("Pending changes sync before cleanup.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(time, { time = it }, singleLine = true,
                label = { Text("Daily cleanup time (24-hour)") },
                supportingText = { Text("00:00 is midnight.") },
                isError = parsed == null)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (draft.unmeteredOnly) unmeteredLabel else anyNetworkLabel, Modifier.weight(1f))
                Switch(checked = draft.unmeteredOnly, onCheckedChange = { draft = draft.copy(unmeteredOnly = it) })
            }
        }
        statistics.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text(status)
    }
    val secondaryActions: @Composable () -> Unit = {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OutlinedButton(onClick = onRun, enabled = settings.enabled && !busy) {
                Text("Check and free space now")
            }
            if (onVerifyCloudDownload != null) {
                OutlinedButton(onClick = onVerifyCloudDownload, enabled = !busy) {
                    Text("Verify Cloud 1 download…")
                }
            }
            OutlinedButton(onClick = onDownloadAll, enabled = !busy) {
                Text("Download all media")
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Media storage") },
        text = {
            if (scrollSecondaryActions) {
                DialogScrollColumn("Media storage scrollbar", Modifier.heightIn(max = 490.dp), Arrangement.spacedBy(10.dp)) {
                    retentionControls()
                    storageDetails()
                    secondaryActions()
                }
            } else {
                Column(Modifier.heightIn(max = 490.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    retentionControls()
                    DialogScrollColumn("Media storage scrollbar", Modifier.weight(1f, fill = false), Arrangement.spacedBy(10.dp)) {
                        storageDetails()
                    }
                }
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth()) {
                if (!scrollSecondaryActions) secondaryActions()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Close") }
                    TextButton(enabled = !draft.enabled || parsed != null, onClick = {
                        onSave(draft.copy(dailyTime = parsed ?: settings.dailyTime))
                    }) { Text("Save") }
                }
            }
        }
    )
}
