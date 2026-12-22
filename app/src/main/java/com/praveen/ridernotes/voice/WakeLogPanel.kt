@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.praveen.ridernotes.voice

import android.Manifest
import android.media.MediaPlayer
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.praveen.ridernotes.recording.CommandReview
import com.praveen.ridernotes.recording.HandsFreeSession
import com.praveen.ridernotes.recording.WakeEntry
import com.praveen.ridernotes.recording.WakeEnvironment
import com.praveen.ridernotes.recording.WakeLabel
import com.praveen.ridernotes.recording.WakeLogExport
import com.praveen.ridernotes.recording.WakeLogFiles
import com.praveen.ridernotes.recording.WakeLogQueue
import com.praveen.ridernotes.recording.WakeLogSettings
import com.praveen.ridernotes.recording.WakeReview
import com.praveen.ridernotes.recording.WakeReviewNotice
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.withContext

private fun WakeEntry.caption(): String {
    val whenText = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(time))
    return whenText + " · " + output.replace('_', ' ') + if (data.optBoolean("inNote")) " · during note" else ""
}

private fun WakeEntry.heading(): String {
    if (review.label == WakeLabel.FN) {
        return if (phrase == "Missed wake") phrase else "Missed wake · $phrase"
    }
    return phrase + " · " + command.ifBlank { outcome.replace('_', ' ') }
}

@Composable
private fun Small(text: String) = Text(text, style = MaterialTheme.typography.bodySmall)

@Composable
private fun Action(text: String, enabled: Boolean = true, click: () -> Unit) {
    TactileTextButton(onClick = click, enabled = enabled, playTapSound = false) { Text(text) }
}

@Composable
private fun Rate(entry: WakeEntry, later: (() -> Unit)? = null) {
    val app = LocalContext.current.applicationContext
    fun label(value: WakeLabel) {
        WakeLogQueue.submit { WakeLogQueue.rate(app, entry.id) { it.copy(label = value) } }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Action("Yes · TP") { label(WakeLabel.TP) }
        Action("No · FP") { label(WakeLabel.FP) }
        if (later != null) Action("Later", click = later)
    }
}

@Composable
internal fun WakeQuestion(started: Long) {
    val latest by WakeLogQueue.latest.collectAsState()
    val warning by WakeLogQueue.warning.collectAsState()
    warning?.let { Small(it) }
    val event = latest ?: return
    if (event.review.label != WakeLabel.PENDING) return
    var deferred by rememberSaveable(event.id) { mutableStateOf(false) }
    if (deferred || event.time < System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - started) - 1000L) return
    Text("Did you mean to wake Rider Notes?", fontWeight = FontWeight.SemiBold)
    Small(event.phrase + " · " + event.command.ifBlank { "No command" })
    Rate(event) { deferred = true }
}

@Composable
internal fun WakeLogPanel() {
    val app = LocalContext.current.applicationContext
    var config by remember { mutableStateOf(WakeLogSettings.read(app)) }
    val warning by WakeLogQueue.warning.collectAsState()
    val revision by WakeLogQueue.revision.collectAsState()
    val export by WakeLogExport.status.collectAsState()
    var entries by remember { mutableStateOf<List<WakeEntry>>(emptyList()) }
    var loadError by remember { mutableStateOf(false) }
    var permission by remember { mutableStateOf(WakeReviewNotice.allowed(app)) }
    var reviewFilter by rememberSaveable { mutableStateOf<WakeLabel?>(null) }
    var page by rememberSaveable { mutableStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    var withClips by rememberSaveable { mutableStateOf(false) }
    val askNotices = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission = WakeReviewNotice.allowed(app)
    }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) WakeLogExport.start(app, uri, withClips)
    }
    LaunchedEffect(revision) {
        val result = withContext(WakeLogQueue.dispatcher) { runCatching { WakeLogQueue.files(app).entries() } }
        loadError = result.isFailure
        entries = result.getOrDefault(emptyList())
    }
    fun set(next: WakeLogSettings) {
        val saved = runCatching {
            WakeLogSettings.write(app, next)
            WakeLogSettings.read(app)
        }.getOrNull()
        if (saved == null || saved != next) {
            WakeLogQueue.warning.value = "Could not save the logging choice. Check device storage."
            config = WakeLogSettings.read(app)
        } else {
            config = saved
            if (!saved.enabled || !saved.notifications) WakeReviewNotice.dismissAll(app)
        }
    }

    Text("Wake log", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Small("Off by default. Each accepted wake saves device and audio settings, mic levels, media app, recognition results and saved phrase statistics, including transcripts. Review when convenient. Nothing uploads automatically.")
    ToggleChoice("Log hands-free wake events", config.enabled) { enabled ->
        set(if (enabled) WakeLogSettings(enabled = true) else WakeLogSettings())
        if (config.enabled && !permission && Build.VERSION.SDK_INT >= 33)
            askNotices.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    if (config.enabled) {
        ToggleChoice("Keep audio for detected wakes", config.audio) { set(config.copy(audio = it)) }
        Small("Optional clips include up to 3.5 seconds around a detected wake and up to 3 seconds of command audio. They may include nearby voices or playback. During a note only command results and measurements are logged. No note audio is copied.")
        ToggleChoice("Save missed wakes (FN)", config.missed) { set(config.copy(missed = it)) }
        Small("While waiting for a wake phrase, this keeps up to 5 seconds of microphone audio in memory. If the app misses your phrase, tap Missed wake right away in the listening notification or hands-free banner. This saves the clip even when audio for detected wakes is off.")
        Small("Clips may include nearby voices or media. The notification action may be available on the lock screen. You can’t save a missed wake during a note. Nothing uploads automatically.")
        ToggleChoice("Include media titles", config.titles) { set(config.copy(titles = it)) }
        ToggleChoice("Ask by silent notification after each wake", config.notifications) {
            set(config.copy(notifications = it))
            if (it && !permission && Build.VERSION.SDK_INT >= 33) askNotices.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (config.notifications && !permission) Small("Notifications are unavailable. Review pending events here or enable Wake reviews in Android notification settings.")
    }
    Small("Local only until exported. Logging stops saving new events at 500 events, 96 MiB or low storage. Turning it off keeps earlier events.")
    warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (loadError) Text("Could not read all events. The local log has been preserved.", color = MaterialTheme.colorScheme.error)
    val tp = entries.count { it.review.label == WakeLabel.TP }
    val fp = entries.count { it.review.label == WakeLabel.FP }
    val fn = entries.count { it.review.label == WakeLabel.FN }
    val pending = entries.count { it.review.label == WakeLabel.PENDING }
    Text("${entries.size} events · ${tp + fp + pending} detected · $fn missed (FN)", fontWeight = FontWeight.SemiBold)
    Small("$tp intended (TP) · $fp accidental (FP) · $pending pending")
    Small("A wake you meant to trigger is a TP even if the command went wrong. Rate the command separately in Details. For a missed wake (FN), select the phrase you said.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TactileButton(enabled = entries.isNotEmpty() && !export.busy, onClick = {
            withClips = false
            exporting = true
        }) { Text("Export all events") }
        Action("Clear local log", (entries.isNotEmpty() || loadError) && !export.busy) { remove = "all" }
    }
    if (export.message.isNotBlank()) Small(export.message)
    if (entries.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((value, title) in listOf(null to "All", WakeLabel.PENDING to "Pending", WakeLabel.FN to "Missed (FN)")) {
                Action((if (reviewFilter == value) "✓ " else "") + title) {
                    page = 0
                    reviewFilter = value
                }
            }
        }
        val visible = reviewFilter?.let { label -> entries.filter { it.review.label == label } } ?: entries
        val last = (visible.size - 1).coerceAtLeast(0) / 5
        val current = page.coerceIn(0, last)
        if (visible.isEmpty()) Small(if (reviewFilter == WakeLabel.FN) "No missed wakes saved." else "No pending reviews.")
        for (entry in visible.drop(current * 5).take(5)) key(entry.id) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Small(entry.caption())
                    Text(entry.heading(), fontWeight = FontWeight.SemiBold)
                    Small("Media " + entry.media + " · " + entry.review.label.name +
                        (if (entry.clips) " · Audio" else ""))
                    if (entry.review.label == WakeLabel.PENDING) {
                        Small("Did you mean to wake Rider Notes?")
                        Rate(entry)
                    }
                    Action("Details and review") { selected = entry.id }
                }
            }
        }
        if (last > 0) FlowRow {
            Action("Newer", current > 0) { page = current - 1 }
            Action("Older", current < last) { page = current + 1 }
        }
    }
    entries.firstOrNull { it.id == selected }?.let { entry ->
        key(entry.id) {
            WakeDetail(entry, onDismiss = { selected = null }, onRemove = {
                selected = null
                remove = entry.id
            }) { review ->
                selected = null
                WakeLogQueue.submit { WakeLogQueue.rate(app, entry.id) { review } }
            }
        }
    }
    if (exporting) AlertDialog(
        onDismissRequest = { exporting = false },
        title = { Text("Export all ${entries.size} events?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("One unencrypted ZIP includes detected and missed wakes, reviews, transcripts, device settings, saved phrase summaries and any collected media titles. Share it only with people you trust.")
                Small("A dedicated ${WakeLogExport.FOLDER} subfolder keeps this ZIP separate from note backups. No automatic mirror or email.")
                if (entries.any { it.clips }) {
                    ToggleChoice("Include saved voice clips in ZIP", withClips) { withClips = it }
                    if (fn > 0) Small("This includes any saved missed-wake clips. Leave it off to export measurements and reviews without audio.")
                }
                Action("Choose another parent folder") { exporting = false; choose.launch(null) }
            }
        },
        confirmButton = {
            Action("Send to Cloud 1", CloudSyncManager.destinationUri(app) != null && !export.busy) {
                exporting = false
                WakeLogExport.start(app, null, withClips)
            }
        },
        dismissButton = { Action("Cancel") { exporting = false } }
    )
    remove?.let { id ->
        AlertDialog(onDismissRequest = { remove = null },
            title = { Text(if (id == "all") "Delete all local wake events?" else "Delete this event?") },
            text = { Text("This removes local diagnostic data and associated clips. Notes, enrolled phrases and previously exported ZIPs are unchanged.") },
            confirmButton = {
                Action("Delete", !export.busy) {
                    remove = null
                    WakeLogQueue.submit {
                        val files = WakeLogQueue.files(app)
                        if (id == "all") {
                            files.clear()
                            WakeReviewNotice.dismissAll(app)
                        } else {
                            files.delete(id)
                            WakeReviewNotice.dismiss(app, id)
                        }
                        if (id == "all" || WakeLogQueue.latest.value?.id == id) WakeLogQueue.latest.value = null
                        WakeLogQueue.warning.value = null
                        WakeLogQueue.changed()
                    }
                }
            },
            dismissButton = { Action("Cancel") { remove = null } })
    }
}

@Composable
private fun WakeDetail(entry: WakeEntry, onDismiss: () -> Unit, onRemove: () -> Unit, save: (WakeReview) -> Unit) {
    var review by remember(entry.review) { mutableStateOf(entry.review) }
    var expanded by remember { mutableStateOf(false) }
    val data = entry.data
    val missed = entry.review.label == WakeLabel.FN
    val app = LocalContext.current.applicationContext
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var audioError by remember { mutableStateOf(false) }
    fun stop() { player?.release(); player = null }
    DisposableEffect(entry.id) { onDispose { stop() } }
    fun play(wake: Boolean) {
        stop()
        if (HandsFreeSession.state.value.isActive) return
        audioError = false
        runCatching {
            val p = MediaPlayer()
            player = p
            p.setDataSource(WakeLogQueue.files(app).clip(entry.id, wake).absolutePath)
            p.setOnPreparedListener { if (player === it) it.start() }
            p.setOnCompletionListener { if (player === it) stop() }
            p.setOnErrorListener { source, _, _ ->
                if (source === player) { audioError = true; stop() }
                true
            }
            p.prepareAsync()
        }.onFailure { audioError = true; stop() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (missed) "Review missed wake (FN)" else "Review wake") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Small(entry.caption())
                if (missed) Small("Time and media reflect when you tapped Missed wake.")
                else Text(entry.heading(), fontWeight = FontWeight.Bold)
                val media = data.optJSONObject("media")
                Small(listOfNotNull("Media " + entry.media, media?.optString("package")?.ifBlank { null },
                    media?.optString("title")?.ifBlank { null }).joinToString(" · "))
                val signal = data.optJSONObject("wakeSignal")
                val floor = signal?.optDouble("noiseFloorDbfs")?.takeIf { it.isFinite() }
                if (floor != null) Small("Estimated background " + String.format(Locale.ROOT, "%.1f dBFS", floor))
                val transcript = data.optJSONArray("transcripts")
                if (transcript != null) for (i in 0 until transcript.length()) {
                    val line = transcript.getJSONObject(i)
                    val words = if (line.isNull("text")) "Unavailable" else line.optString("text").ifBlank { "Blank" }
                    Small(line.optString("engine").replace('_', ' ') + " · " + words)
                }
                if (entry.clips) FlowRow {
                    if (data.optBoolean("wakeClip")) {
                        val durationMs = data.optLong("clipDurationMs")
                        val duration = when {
                            durationMs <= 0L -> ""
                            durationMs < 1_000L -> " · $durationMs ms"
                            else -> String.format(Locale.ROOT, " · %.1f s", durationMs / 1000.0)
                        }
                        Action(if (missed) "Play clip$duration" else "Play wake") { play(true) }
                    }
                    if (!missed && data.optBoolean("commandClip")) Action("Play command") { play(false) }
                    if (player != null) Action("Stop") { stop() }
                }
                if (audioError) Small("Could not play this clip.")
                if (missed) {
                    Text("Which wake phrase did you say?", fontWeight = FontWeight.SemiBold)
                    FlowRow {
                        for (phrase in listOf("") + VoiceWakeAddress.entries.map { it.displayName }) {
                            Action((if (review.intendedPhrase == phrase) "✓ " else "") + phrase.ifBlank { "Unknown" }) {
                                review = review.copy(intendedPhrase = phrase)
                            }
                        }
                    }
                } else {
                    Text("Was the wake intentional?", fontWeight = FontWeight.SemiBold)
                    FlowRow {
                        for ((label, title) in listOf(WakeLabel.TP to "Yes · TP", WakeLabel.FP to "No · FP", WakeLabel.PENDING to "Unsure"))
                            Action((if (label == review.label) "✓ " else "") + title) { review = review.copy(label = label) }
                    }
                    Text("Command result", fontWeight = FontWeight.SemiBold)
                    FlowRow {
                        for (result in CommandReview.entries)
                            Action((if (result == review.command) "✓ " else "") + result.title) { review = review.copy(command = result) }
                    }
                }
                Text("Environment", fontWeight = FontWeight.SemiBold)
                FlowRow {
                    for (env in WakeEnvironment.entries)
                        Action((if (env == review.environment) "✓ " else "") + env.title) { review = review.copy(environment = env) }
                }
                OutlinedTextField(review.expected, { review = review.copy(expected = it.take(180)) },
                    label = { Text("What did you say or hear?") }, maxLines = 3)
                Action(if (expanded) "Hide event data" else "Show event data") { expanded = !expanded }
                if (expanded) Small(data.toString(2))
                Action("Delete event", click = onRemove)
            }
        },
        confirmButton = { Action("Save review") { save(review) } },
        dismissButton = { Action("Cancel", click = onDismiss) }
    )
}
