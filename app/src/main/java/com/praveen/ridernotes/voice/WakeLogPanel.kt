@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.praveen.ridernotes.voice

import android.Manifest
import android.media.MediaPlayer
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.praveen.ridernotes.recording.WakeLogFilter
import com.praveen.ridernotes.recording.WakeLogSelection
import com.praveen.ridernotes.recording.WakeZipRequest
import com.praveen.ridernotes.recording.selectedWakeIds
import kotlinx.coroutines.launch
import com.praveen.ridernotes.recording.CommandReview
import com.praveen.ridernotes.recording.HandsFreeSession
import com.praveen.ridernotes.recording.WakeDistance
import com.praveen.ridernotes.recording.WakeEntry
import com.praveen.ridernotes.recording.WakeEnvironment
import com.praveen.ridernotes.recording.WakeLabel
import com.praveen.ridernotes.recording.WakeLogExport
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
        return "Missed wake (FN)" + review.intendedPhrase.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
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
    val missed by WakeLogQueue.latestMissed.collectAsState()
    val firstTime = System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - started) - 1000L
    var deferredMiss by rememberSaveable(started) { mutableStateOf<String?>(null) }
    val prompt = missed
    if (prompt != null && prompt.time >= firstTime && prompt.id != deferredMiss) {
        key(prompt.id) { MissedWakePrompt(prompt) { deferredMiss = prompt.id } }
        return
    }
    val event = latest ?: return
    if (event.review.label != WakeLabel.PENDING) return
    var deferred by rememberSaveable(event.id) { mutableStateOf(false) }
    if (deferred || event.time < firstTime) return
    Text("Did you mean to wake Rider Notes?", fontWeight = FontWeight.SemiBold)
    Small(event.phrase + " · " + event.command.ifBlank { "No command" })
    Rate(event) { deferred = true }
}

@Composable
internal fun MissedWakeTitleCard() {
    val app = LocalContext.current.applicationContext
    val revision by WakeLogQueue.revision.collectAsState()
    var missed by remember { mutableStateOf<WakeEntry?>(null) }
    var deferred by rememberSaveable { mutableStateOf<String?>(null) }
    // Only the inactive Home card looks on disk. The live banner uses the saved event directly.
    LaunchedEffect(revision) {
        missed = withContext(WakeLogQueue.dispatcher) {
            runCatching { WakeLogQueue.files(app).newestUntitledMiss() }.getOrNull()
        }
    }
    val event = missed ?: return
    if (event.id != deferred) key(event.id) { MissedWakePrompt(event) { deferred = event.id } }
}

@Composable
private fun MissedWakePrompt(event: WakeEntry, later: () -> Unit) {
    Text("Missed wake (FN)", fontWeight = FontWeight.Bold)
    Small(event.caption())
    MissedWakeTitle(event)
    Action("Later", click = later)
}

@Composable
private fun MissedWakeTitle(event: WakeEntry) {
    val app = LocalContext.current.applicationContext
    ReviewDropdown(event.review.intendedPhrase, missedWakeTitles, { it.ifBlank { "Choose FN title" } }) { title ->
        WakeLogQueue.submit {
            WakeLogQueue.rate(app, event.id) { current ->
                // Keep the latest distance, environment and other review fields.
                if (current.label == WakeLabel.FN && current.intendedPhrase == event.review.intendedPhrase)
                    current.copy(intendedPhrase = title) else current
            }
        }
    }
}

@Composable
internal fun WakeLogPanel(onAddFnTile: () -> Unit, fnTileStatus: String) {
    val app = LocalContext.current.applicationContext
    var config by remember { mutableStateOf(WakeLogSettings.read(app)) }
    val warning by WakeLogQueue.warning.collectAsState()
    val revision by WakeLogQueue.revision.collectAsState()
    var entries by remember { mutableStateOf<List<WakeEntry>>(emptyList()) }
    var loadError by remember { mutableStateOf(false) }
    var permission by remember { mutableStateOf(WakeReviewNotice.allowed(app)) }
    var loadedRevision by remember { mutableStateOf(-1L) }
    val askNotices = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission = WakeReviewNotice.allowed(app)
    }
    LaunchedEffect(revision) {
        val requested = revision
        val result = withContext(WakeLogQueue.dispatcher) { runCatching { WakeLogQueue.files(app).entries() } }
        if (requested != revision) return@LaunchedEffect
        loadedRevision = requested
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
    TactileButton(onClick = onAddFnTile) { Text("Add Rider FN tile") }
    if (fnTileStatus.isNotBlank()) Small(fnTileStatus)
    if (!config.allowMissed) Small("To use Rider FN, enable Log hands-free wake events and Save missed wakes (FN) before starting listening.")
    if (config.enabled) {
        ToggleChoice("Compare M17.4 wake detection", config.compareWake) { set(config.copy(compareWake = it)) }
        Small("Only the phone microphone runs this comparison, even when playback uses Bluetooth. The headset mic keeps M17.3 recognition. Phone comparison adds battery use and cannot trigger actions. For personalized timing, turn on personal voice and save five phone mic samples per wake phrase. Check Wake comparison ready. Enable speaker lowering to measure playback interference. Include enrolled phrase statistics to export comparison details.")
        ToggleChoice("Keep audio for detected wakes", config.audio) { set(config.copy(audio = it)) }
        Small("Optional clips include up to 3.5 seconds around a detected wake and up to 3 seconds of command audio. They may include nearby voices or playback. During a note only command results and measurements are logged. No note audio is copied.")
        ToggleChoice("Save missed wakes (FN)", config.missed) { set(config.copy(missed = it)) }
        Small("While waiting for a wake phrase, this keeps up to 5 seconds of microphone audio in memory. Tap Rider FN in Quick Settings or Missed wake (FN) in the notification or banner right after a miss. This saves the clip even when audio for detected wakes is off.")
        Small("Clips may include nearby voices or media. The tile and notification action may be available on the lock screen. You can’t save a missed wake during a note. Nothing uploads automatically.")
        ToggleChoice("Include media titles", config.titles) { set(config.copy(titles = it)) }
        ToggleChoice("Ask by silent notification after each wake", config.notifications) {
            set(config.copy(notifications = it))
            if (it && !permission && Build.VERSION.SDK_INT >= 33) askNotices.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (config.notifications && !permission) Small("Notifications are unavailable. Review pending events here or enable Wake reviews in Android notification settings.")
    }
    Small("Local only until exported. Logging stops saving new events at 500 events, 96 MiB or low storage. Turning it off keeps earlier events.")
    warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    WakeEventBrowser(entries, loadedRevision, loadError)
}

@Composable
private fun WakeEventBrowser(entries: List<WakeEntry>, loadedRevision: Long, loadError: Boolean) {
    val context = LocalContext.current
    val app = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val revision by WakeLogQueue.revision.collectAsState()
    val status by WakeLogExport.status.collectAsState()
    var filter by rememberSaveable(stateSaver = wakeFilterSaver) { mutableStateOf(WakeLogFilter()) }
    var checked by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var page by rememberSaveable { mutableStateOf(0) }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    var batch by rememberSaveable { mutableStateOf<WakeLogSelection?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var pendingDocument by rememberSaveable { mutableStateOf<WakeZipRequest?>(null) }
    var pendingFolder by rememberSaveable { mutableStateOf<WakeZipRequest?>(null) }
    var clearUnreadable by remember { mutableStateOf(false) }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val request = pendingDocument
        pendingDocument = null
        if (uri != null && request != null) WakeLogExport.save(app, request, uri)
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val request = pendingFolder
        pendingFolder = null
        if (uri != null && request != null) WakeLogExport.upload(app, request, uri)
    }
    val ready = !status.busy && !loadError && loadedRevision == revision &&
        pendingDocument == null && pendingFolder == null
    fun confirm(ids: Collection<String>, delete: Boolean) {
        if (!ready || ids.isEmpty()) return
        deleting = delete
        batch = WakeLogSelection(ids, loadedRevision)
    }
    fun deliver(request: WakeZipRequest, target: WakeDestination) {
        batch = null
        try {
            when (target) {
                WakeDestination.DOCUMENT -> {
                    pendingDocument = request
                    document.launch(WakeLogExport.name())
                }
                WakeDestination.FOLDER -> {
                    pendingFolder = request
                    folder.launch(null)
                }
                WakeDestination.CLOUD -> WakeLogExport.upload(app, request)
                WakeDestination.SHARE -> scope.launch {
                    WakeLogExport.share(app, request) { chooser ->
                        check(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                        context.startActivity(chooser)
                    }
                }
            }
        } catch (_: RuntimeException) {
            pendingFolder = null
            pendingDocument = null
            WakeLogExport.status.value = WakeLogExport.Status(message = "Could not open the file picker. Try another destination.")
        }
    }

    if (status.message.isNotBlank()) Small(status.message)
    if (loadError) {
        Text("Could not read all events. The local log has been preserved.", color = MaterialTheme.colorScheme.error)
        Action("Clear local log", !status.busy && loadedRevision == revision) { clearUnreadable = true }
        if (clearUnreadable) AlertDialog(
            onDismissRequest = { clearUnreadable = false },
            title = { Text("Delete the entire local wake log?") },
            text = { Text("This permanently removes all local events and clips, including entries that couldn’t be read. Notes and existing exports stay unchanged.") },
            confirmButton = {
                Action("Delete entire log", !status.busy && loadedRevision == revision) {
                    clearUnreadable = false
                    WakeLogQueue.submit {
                        if (WakeLogQueue.revision.value != loadedRevision || HandsFreeSession.state.value.isActive) return@submit
                        WakeLogQueue.files(app).clear()
                        WakeReviewNotice.dismissAll(app)
                        WakeLogQueue.latest.value = null
                        WakeLogQueue.latestMissed.value = null
                        WakeLogQueue.warning.value = null
                        WakeLogQueue.changed()
                    }
                }
            },
            dismissButton = { Action("Cancel") { clearUnreadable = false } })
        return
    }

    val tp = entries.count { it.review.label == WakeLabel.TP }
    val fp = entries.count { it.review.label == WakeLabel.FP }
    val fn = entries.count { it.review.label == WakeLabel.FN }
    val pending = entries.count { it.review.label == WakeLabel.PENDING }
    Text("${entries.size} events · ${tp + fp + pending} detected · $fn missed (FN)", fontWeight = FontWeight.SemiBold)
    Small("$tp intended (TP) · $fp accidental (FP) · $pending pending")
    Small("A wake you meant to trigger is a TP even if the command went wrong. Rate the command separately in Details. For a missed wake (FN), select the phrase you said.")
    if (entries.isNotEmpty()) {
        WakeFilters(filter, entries) { next ->
            if (next != filter) {
                filter = next
                checked = arrayListOf()
                page = 0
            }
        }
        val visible = filter.apply(entries)
        val chosen = visible.selectedWakeIds(checked.toSet())
        val filtered = filter != WakeLogFilter()
        val last = (visible.size - 1).coerceAtLeast(0) / 5
        val current = page.coerceIn(0, last)
        LaunchedEffect(loadedRevision, filter) {
            if (loadedRevision == revision) checked = ArrayList(chosen)
        }
        Text("${visible.size} matching · ${chosen.size} selected", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Action("Select all matches", ready && visible.size > chosen.size) {
                checked = visible.mapTo(arrayListOf()) { it.id }
            }
            if (chosen.isNotEmpty()) Action("Clear selection", ready) { checked = arrayListOf() }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (chosen.isNotEmpty()) {
                TactileButton(enabled = ready, onClick = { confirm(chosen, false) }) {
                    Text("Export selected (${chosen.size})")
                }
                Action("Delete selected (${chosen.size})", ready) { confirm(chosen, true) }
            } else {
                TactileButton(enabled = ready && visible.isNotEmpty(), onClick = { confirm(visible.map { it.id }, false) }) {
                    Text(if (filtered) "Export matches (${visible.size})" else "Export all events")
                }
                if (!filtered) Action("Clear local log", ready) { confirm(entries.map { it.id }, true) }
            }
        }
        if (visible.isEmpty()) Small("No matching events. Change or reset the filters.")
        else Small("Check individual events across pages or select all matches. Exporting keeps the originals.")
        for (entry in visible.drop(current * 5).take(5)) key(entry.id) {
            val marked = entry.id in chosen
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        Modifier.fillMaxWidth().toggleable(value = marked, enabled = ready, role = Role.Checkbox) {
                            checked = ArrayList(if (it) chosen + entry.id else chosen - entry.id)
                        }.padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = marked, onCheckedChange = null, enabled = ready)
                        Column {
                            Small(entry.caption())
                            Text(entry.heading(), fontWeight = FontWeight.SemiBold)
                            Small("Media " + entry.media + " · " + entry.review.label.name +
                                (if (entry.clips) " · Audio" else "") +
                                (if (entry.review.distance == WakeDistance.UNKNOWN) "" else " · " + entry.review.distance.title))
                        }
                    }
                    if (entry.review.label == WakeLabel.FN && ready) {
                        Small("FN title · Select the phrase you said to save it")
                        MissedWakeTitle(entry)
                    }
                    if (entry.review.label == WakeLabel.PENDING && ready) {
                        Small("Did you mean to wake Rider Notes?")
                        Rate(entry)
                    }
                    Action("Details and review", ready) { detail = entry.id }
                }
            }
        }
        if (last > 0) FlowRow(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Action("Newer", current > 0) { page = current - 1 }
            Text("Page ${current + 1} of ${last + 1}", Modifier.padding(vertical = 12.dp))
            Action("Older", current < last) { page = current + 1 }
        }
    }
    entries.firstOrNull { it.id == detail }?.let { entry ->
        key(entry.id) {
            WakeDetail(entry, onDismiss = { detail = null }, onRemove = {
                detail = null
                confirm(listOf(entry.id), true)
            }) { review, selectedDistance ->
                detail = null
                WakeLogQueue.submit {
                    WakeLogQueue.rate(app, entry.id, rememberDistance = selectedDistance != null) { current ->
                        review.copy(distance = selectedDistance ?: current.distance)
                    }
                }
            }
        }
    }
    batch?.let { selection ->
        WakeBatchDialog(selection, deleting, entries, ready && selection.current(revision),
            onClose = { batch = null },
            onDelete = {
                batch = null
                WakeLogExport.delete(app, selection)
            },
            onExport = ::deliver)
    }
}

private val missedWakeTitles = VoiceWakeAddress.entries.map { it.displayName }

@Composable
private fun <T> ReviewDropdown(
    value: T, options: List<T>, title: (T) -> String, select: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(title(value) + "  ▾")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (option in options) {
                DropdownMenuItem(
                    text = { Text((if (option == value) "✓ " else "") + title(option)) },
                    onClick = {
                        open = false
                        select(option)
                    }
                )
            }
        }
    }
}

@Composable
private fun DistancePicker(value: WakeDistance, last: WakeDistance, select: (WakeDistance) -> Unit) {
    Text("Distance to phone (optional)", fontWeight = FontWeight.SemiBold)
    Small("About how far was your mouth from the phone at the time? Estimate in cm.")
    ReviewDropdown(value, WakeDistance.entries, { it.title }, select)
    if (last != WakeDistance.UNKNOWN && last != value) {
        Action("Use last · " + last.title) { select(last) }
    }
}

@Composable
private fun WakeDetail(entry: WakeEntry, onDismiss: () -> Unit, onRemove: () -> Unit,
                       save: (WakeReview, WakeDistance?) -> Unit) {
    var review by remember(entry.review) { mutableStateOf(entry.review) }
    // Null means untouched. Choosing Unknown explicitly clears the remembered range.
    var selectedDistance by rememberSaveable(entry.id) { mutableStateOf<WakeDistance?>(null) }
    var lastDistance by remember(entry.id) { mutableStateOf(WakeDistance.UNKNOWN) }
    var expanded by remember { mutableStateOf(false) }
    val data = entry.data
    val missed = entry.review.label == WakeLabel.FN
    val app = LocalContext.current.applicationContext
    LaunchedEffect(entry.id) {
        lastDistance = withContext(WakeLogQueue.dispatcher) { WakeLogQueue.files(app).lastDistance() }
    }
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
                if (missed) {
                    Text("Missed wake phrase (FN)", fontWeight = FontWeight.SemiBold)
                    ReviewDropdown(review.intendedPhrase, missedWakeTitles, { it.ifBlank { "Choose wake phrase" } }) {
                        review = review.copy(intendedPhrase = it)
                    }
                    if (review.intendedPhrase.isNotBlank()) {
                        Action("Clear phrase") { review = review.copy(intendedPhrase = "") }
                    }
                    Small("Your choice becomes the event title. Time and media reflect when you tapped Missed wake.")
                } else Text(entry.heading(), fontWeight = FontWeight.Bold)
                val media = data.optJSONObject("media")
                Small(listOfNotNull("Media " + entry.media, media?.optString("package")?.ifBlank { null },
                    media?.optString("title")?.ifBlank { null }).joinToString(" · "))
                val signal = data.optJSONObject("wakeSignal")
                val floor = signal?.optDouble("noiseFloorDbfs")?.takeIf { it.isFinite() }
                if (floor != null) Small("Estimated background " + String.format(Locale.ROOT, "%.1f dBFS", floor))
                val fields = data.optJSONObject("fields")
                if (fields != null && fields.has("wakeAudioSource")) {
                    for (part in listOf("wake", "command")) {
                        val source = fields.optString(part + "AudioSource", "")
                        if (source.isEmpty()) continue
                        val confirmed = if (fields.optBoolean(part + "SourceConfirmed")) "" else " (requested)"
                        val level = fields.optDouble(part + "ClipPeak20Dbfs").takeIf { it.isFinite() }
                            ?.let { String.format(Locale.ROOT, " · %.1f dBFS", it) }.orEmpty()
                        Small(part.replaceFirstChar { it.uppercase() } + " · " + source + confirmed +
                            " · " + fields.optInt(part + "Channels") + " ch" + level)
                    }
                    if (fields.has("speakerMediaAtCommand")) {
                        Small("Media at command start · " + fields.optString("speakerMediaAtCommand").lowercase(Locale.ROOT))
                        if (fields.optBoolean("speakerPlayingDuringCommand")) {
                            Small("The player reported playback during the command window.")
                        }
                    }
                }
                val replay = data.optJSONObject("wakeComparison")
                if (replay != null) {
                    Text("M17.4 comparison only", fontWeight = FontWeight.SemiBold)
                    val decision = replay.optString("decision").replace('_', ' ')
                    val phrase = replay.optString("phrase", "")
                    val stamp = if (replay.has("firstTokenMs"))
                        " · ${replay.optInt("firstTokenMs")}–${replay.optInt("lastTokenMs")} ms" else ""
                    Small(listOf(phrase, decision).filter { it.isNotBlank() }.joinToString(" · ") + stamp)
                    val trials = replay.optJSONArray("windows")
                    if (replay.optInt("revision") >= 9) {
                        Small("Saved mono replay · " + replay.optLong("elapsedMs") + " ms")
                        val recent = replay.optJSONArray("recentPhoneWindows")
                        Small("Live phone windows · " + replay.optInt("liveProcessed") + " checked · " +
                            replay.optInt("liveSkipped") + " skipped")
                        val dip = replay.optJSONObject("dipObservation")?.optString("status") ?: "unavailable"
                        Small("Speaker reduction · " + dip.replace('_', ' '))
                        if (recent != null && recent.length() > 0) {
                            var showLive by remember(entry.id) { mutableStateOf(false) }
                            Action(if (showLive) "Hide recent live checks" else "Show recent live checks") {
                                showLive = !showLive
                            }
                            if (showLive) {
                                Small("Overlapping windows before the event. They may include other sounds.")
                                for (i in recent.length() - 1 downTo 0) {
                                    val item = recent.optJSONObject(i) ?: continue
                                    val window = item.optJSONObject("window") ?: continue
                                    val detail = window.optJSONObject("result") ?: continue
                                    Small(item.optLong("ageMs").toString() + " ms earlier · " +
                                        window.optString("source") + " · " + window.optString("phrase", "") + " " +
                                        detail.optString("decision").replace('_', ' ') + " · " +
                                        detail.optString("sourceContinuity", "source untested").replace('_', ' ') +
                                        " · dip " + detail.optString("dipStatus", "unavailable").replace('_', ' ') +
                                        (if (detail.has("dipBands")) " · " + detail.optInt("dipBands") + " bands" else ""))
                                }
                            }
                        }
                    }
                    if (trials != null && trials.length() > 0) {
                        val selected = trials.optJSONObject(replay.optInt("selectedWindowIndex", -1))
                                ?: (0 until trials.length()).map { trials.getJSONObject(it) }
                            .firstOrNull { it.optInt("windowStartSample") == replay.optInt("selectedWindowStartSample", -1) }
                        if (selected != null) {
                            val db = selected.optDouble("preVadGainDb", 0.0)
                            val score = selected.optDouble("alignmentScore")
                            Small(String.format(Locale.ROOT, "Speech check gain +%.1f dB", db) +
                                (if (score.isFinite()) String.format(Locale.ROOT, " · Timing match %.3f", score) else "") +
                                (if (selected.optBoolean("personalMask")) " · Selective gain" else ""))
                            if (selected.has("speakerCheck")) Small(selected.optString("speakerCheck"))
                            val motion = selected.optJSONObject("motion")
                            if (motion != null) {
                                Small("Before speech detection · " + motion.optString("status").replace('_', ' ') +
                                    (if (selected.optBoolean("motionRescue")) " · rescued for decoding" else ""))
                                if (motion.has("phrase")) {
                                    Small(String.format(Locale.ROOT, "%s · name %.2f · ending %.2f · duration ×%.2f",
                                        motion.optString("phrase"), motion.optJSONArray("scores")?.optJSONObject(0)?.optDouble("prefix"),
                                        motion.optJSONArray("scores")?.optJSONObject(0)?.optDouble("suffix"), motion.optDouble("durationRatio")))
                                }
                            }
                            selected.optJSONObject("gainPlan")?.let { plan ->
                                val level = plan.optDouble("activeRmsDbfs")
                                Small("Gain · " + plan.optString("reason").replace('_', ' ') +
                                    (if (level.isFinite()) String.format(Locale.ROOT, " · active %.1f dBFS", level) else "") +
                                    " · " + plan.optInt("activeMs") + " ms")
                            }
                            if (selected.has("rawCheck")) {
                                Small("Original · " + selected.optString("rawCheck").replace('_', ' ') +
                                    " · processed · " + selected.optString("processedCheck", "unchanged").replace('_', ' '))
                                if (selected.has("shiftAgrees")) Small("Repeat at +80 ms · " +
                                    (if (selected.optBoolean("shiftAgrees")) "agrees" else "no agreement") +
                                    " · both paths · " + (if (selected.optBoolean("bothPaths")) "agree" else "no agreement"))
                            }
                            if (selected.has("sourceContinuity")) Small("Mono source check · " +
                                selected.optString("sourceContinuity").replace('_', ' '))
                            if (selected.has("score")) Small(String.format(Locale.ROOT,
                                "Evidence %.2f · minimum %.2f · speaker and source checks still apply",
                                selected.optDouble("score"), selected.optDouble("scoreFloor")))
                        }
                        if (replay.optInt("trajectoryPhrases") == 0) Small("No personalized timing patterns on this input. The regular voice profile is unchanged.")
                    }
                }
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
                if (!missed) {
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
                DistancePicker(selectedDistance ?: review.distance, lastDistance) { selectedDistance = it }
                OutlinedTextField(review.expected, { review = review.copy(expected = it.take(180)) },
                    label = { Text("What did you say or hear?") }, maxLines = 3)
                Action(if (expanded) "Hide event data" else "Show event data") { expanded = !expanded }
                if (expanded) Small(data.toString(2))
                Action("Delete event", click = onRemove)
            }
        },
        confirmButton = { Action("Save review") { save(review, selectedDistance) } },
        dismissButton = { Action("Cancel", click = onDismiss) }
    )
}
