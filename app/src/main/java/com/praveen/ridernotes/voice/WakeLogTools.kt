@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.praveen.ridernotes.voice

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.praveen.ridernotes.appearance.TactileButton
import com.praveen.ridernotes.appearance.TactileTextButton
import com.praveen.ridernotes.appearance.ToggleChoice
import com.praveen.ridernotes.cloud.CloudSyncManager
import com.praveen.ridernotes.recording.WakeDateFilter
import com.praveen.ridernotes.recording.WakeEntry
import com.praveen.ridernotes.recording.WakeLabel
import com.praveen.ridernotes.recording.WakeLogExport
import com.praveen.ridernotes.recording.WakeLogFilter
import com.praveen.ridernotes.recording.WakeLogSelection
import com.praveen.ridernotes.recording.WakeOutputFilter
import com.praveen.ridernotes.recording.WakeZipRequest
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date

internal val wakeFilterSaver = listSaver<WakeLogFilter, String>(
    save = { filter ->
        listOf(filter.output.name, filter.date.name, filter.from?.toString().orEmpty(),
            filter.through?.toString().orEmpty()) + filter.labels.map { it.name }
    },
    restore = { values ->
        WakeLogFilter(values.drop(4).map { WakeLabel.valueOf(it) }.toSet(),
            WakeOutputFilter.valueOf(values[0]), WakeDateFilter.valueOf(values[1]),
            values[2].takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) },
            values[3].takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) })
    }
)

private fun WakeLabel.title() = if (this == WakeLabel.PENDING) "Unreviewed" else name

private fun WakeLogFilter.summary() = listOf(
    if (labels.size == WakeLabel.entries.size) "All labels" else labels.joinToString(" + ") { it.title() },
    if (output == WakeOutputFilter.ALL) "All outputs" else output.title,
    when (date) {
        WakeDateFilter.ALL -> "All dates"
        WakeDateFilter.TODAY -> "Today"
        WakeDateFilter.CUSTOM -> "$from to $through"
    }
).joinToString(" · ")

@Composable
private fun Hint(value: String) = Text(value, style = MaterialTheme.typography.bodySmall)

@Composable
private fun Option(value: String, active: Boolean, click: () -> Unit) =
    FilterChip(selected = active, onClick = click, label = { Text(value) })

@Composable
internal fun WakeFilters(filter: WakeLogFilter, entries: List<WakeEntry>, onApply: (WakeLogFilter) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TactileTextButton(onClick = { open = true }, playTapSound = false) { Text("Filter events") }
        if (filter != WakeLogFilter()) {
            TactileTextButton(onClick = { onApply(WakeLogFilter()) }, playTapSound = false) { Text("Reset filters") }
        }
    }
    Hint(filter.summary())
    if (!open) return
    var draft by rememberSaveable(stateSaver = wakeFilterSaver) { mutableStateOf(filter) }
    var calendar by rememberSaveable { mutableStateOf<String?>(null) }
    val count = draft.apply(entries).size
    val all = draft.labels.size == WakeLabel.entries.size
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Filter wake events") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("Wake result", fontWeight = FontWeight.SemiBold)
                Hint("Choose one or more labels. FN means the wake itself was missed.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Option("All", all) { draft = draft.copy(labels = WakeLabel.entries.toSet()) }
                    for (label in listOf(WakeLabel.TP, WakeLabel.FP, WakeLabel.FN, WakeLabel.PENDING)) {
                        Option(label.title(), !all && label in draft.labels) {
                            draft = draft.copy(labels = when {
                                all -> setOf(label)
                                label in draft.labels -> draft.labels - label
                                else -> draft.labels + label
                            })
                        }
                    }
                }
                Text("Audio output", fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (value in WakeOutputFilter.entries)
                        Option(value.title, draft.output == value) { draft = draft.copy(output = value) }
                }
                Hint("All includes other and unknown outputs. Bluetooth playback can use the phone microphone.")
                Text("Date on this phone", fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (value in WakeDateFilter.entries) {
                        Option(value.title, draft.date == value) {
                            draft = if (value == WakeDateFilter.CUSTOM)
                                draft.copy(date = value, from = draft.from ?: LocalDate.now(), through = draft.through ?: LocalDate.now())
                            else draft.copy(date = value, from = null, through = null)
                        }
                    }
                }
                if (draft.date == WakeDateFilter.CUSTOM) {
                    TactileTextButton(onClick = { calendar = "from" }, playTapSound = false) { Text("From   ${draft.from}") }
                    TactileTextButton(onClick = { calendar = "through" }, playTapSound = false) { Text("Through   ${draft.through}") }
                    Hint("Includes both dates.")
                }
                when {
                    draft.labels.isEmpty() -> Text("Choose at least one result.", color = MaterialTheme.colorScheme.error)
                    !draft.valid -> Text("Choose an end date on or after the start.", color = MaterialTheme.colorScheme.error)
                    else -> Hint("Changing filters clears the checkmarks on every page.")
                }
            }
        },
        confirmButton = {
            TactileTextButton(enabled = draft.valid, onClick = { onApply(draft); open = false }, playTapSound = false) {
                Text("Show $count")
            }
        },
        dismissButton = { TactileTextButton(onClick = { open = false }, playTapSound = false) { Text("Cancel") } }
    )
    calendar?.let { which ->
        val context = LocalContext.current
        DisposableEffect(which, context) {
            val initial = (if (which == "from") draft.from else draft.through) ?: LocalDate.now()
            val picker = DatePickerDialog(context, { _, year, month, day ->
                val date = LocalDate.of(year, month + 1, day)
                draft = if (which == "from") draft.copy(from = date) else draft.copy(through = date)
            }, initial.year, initial.monthValue - 1, initial.dayOfMonth)
            picker.setOnDismissListener { calendar = null }
            picker.show()
            onDispose { picker.setOnDismissListener(null); picker.dismiss() }
        }
    }
}

internal enum class WakeDestination { DOCUMENT, FOLDER, SHARE, CLOUD }

@Composable
internal fun WakeBatchDialog(
    selection: WakeLogSelection,
    deleting: Boolean,
    entries: List<WakeEntry>,
    ready: Boolean,
    onClose: () -> Unit,
    onDelete: () -> Unit,
    onExport: (WakeZipRequest, WakeDestination) -> Unit
) {
    val context = LocalContext.current
    val rows = entries.filter { it.id in selection.ids }
    val count = selection.ids.size
    val title = if (count == 1) "1 event" else "$count events"
    val active = ready && rows.size == count
    val audio = rows.count { it.clips }
    val references = rows.any { it.data.has("referenceId") }
    var withClips by rememberSaveable { mutableStateOf(false) }
    var withReferences by rememberSaveable { mutableStateOf(false) }
    var expand by rememberSaveable { mutableStateOf(false) }
    fun export(target: WakeDestination) {
        if (active) onExport(WakeZipRequest(selection, audio > 0 && withClips, references && withReferences), target)
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (deleting) "Delete $title from this phone?" else "Export $title") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!active) {
                    Text(WakeLogExport.STALE, color = MaterialTheme.colorScheme.error)
                } else {
                    Text(rows.groupingBy { it.review.label }.eachCount().entries.joinToString(" · ") {
                        "${it.value} ${it.key.title()}"
                    }, fontWeight = FontWeight.SemiBold)
                    Hint(rows.groupingBy { it.output }.eachCount().entries.joinToString(" · ") {
                        "${it.value} ${it.key.replace('_', ' ')}"
                    })
                    if (rows.size > 3) TactileTextButton(onClick = { expand = !expand }, playTapSound = false) {
                        Text(if (expand) "Hide list" else "Review included events")
                    }
                    if (rows.size <= 3 || expand) {
                        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                        rows.forEach { Hint(fmt.format(Date(it.time)) + " · " + it.phrase + " · " + it.review.label.title()) }
                    }
                    if (deleting) {
                        Text("This permanently removes these local entries and their saved clips. You can’t undo it.")
                        Hint("Your notes, voice enrollment and previously exported or shared ZIPs stay unchanged.")
                    } else {
                        Hint("The ZIP is unencrypted. It includes transcripts, reviews, device settings, measurements and any collected media titles.")
                        if (audio > 0) {
                            ToggleChoice("Include saved voice clips in ZIP", withClips) { withClips = it }
                            Hint("Events with audio · $audio of $count. Check for nearby voices before sharing.")
                        } else Hint("These events have no saved audio.")
                        if (references) {
                            ToggleChoice("Include enrolled phrase statistics", withReferences) { withReferences = it }
                            Hint("Adds summaries of all saved phrases in the linked profiles and available voice comparisons.")
                        } else Hint("No enrollment summaries are available.")
                        Text("Destination", fontWeight = FontWeight.SemiBold)
                        TactileButton(modifier = Modifier.fillMaxWidth(), onClick = { export(WakeDestination.DOCUMENT) }) {
                            Text("Save ZIP to phone")
                        }
                        TactileButton(modifier = Modifier.fillMaxWidth(), onClick = { export(WakeDestination.SHARE) }) {
                            Text("Share ZIP")
                        }
                        val linked = CloudSyncManager.destinationUri(context) != null
                        TactileButton(modifier = Modifier.fillMaxWidth(), enabled = linked,
                            onClick = { export(WakeDestination.CLOUD) }) { Text("Send to Cloud 1") }
                        if (!linked) Hint("Connect Cloud 1 to enable this destination.")
                        TactileTextButton(onClick = { export(WakeDestination.FOLDER) }, playTapSound = false) {
                            Text("Choose another parent folder")
                        }
                        Hint("Cloud 1 and folder exports go into ${WakeLogExport.FOLDER}. No automatic upload or deletion.")
                    }
                }
            }
        },
        confirmButton = {
            if (deleting && active) TactileTextButton(
                onClick = onDelete, playTapSound = false,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) { Text("Delete $count") }
        },
        dismissButton = { TactileTextButton(onClick = onClose, playTapSound = false) { Text("Cancel") } }
    )
}
