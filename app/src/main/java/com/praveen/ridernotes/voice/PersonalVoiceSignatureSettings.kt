package com.praveen.ridernotes.voice

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.praveen.ridernotes.appearance.ToggleChoice
import kotlin.math.roundToInt

@Composable
internal fun PersonalVoiceSignatureSettings(
    options: WakeListeningPreferences.Options,
    onOptions: (WakeListeningPreferences.Options) -> Unit,
    canEnroll: Boolean
) {
    var show by remember { mutableStateOf(false) }
    Text("Personal Voice Signature (experimental)", fontWeight = FontWeight.SemiBold)
    ToggleChoice("Enhance wake phrases and commands with my voice", options.personalVoiceEnabled) {
        onOptions(options.copy(personalVoiceEnabled = it))
    }
    Text("Save five samples of a phrase for the microphone you use. Saved phrases use speaker checks. With higher sensitivity on, Rider Notes can also retry a soft interruption between Hey and Notes. Commands during a recording keep their usual recognition.",
        style = MaterialTheme.typography.bodySmall)
    if (options.personalVoiceEnabled) {
        Text("M17.4 compares wake phrases only on the phone microphone. Bluetooth keeps its usual voice checks. In Wake log, enable “Log hands-free wake events” and “Compare M17.4 wake detection” to try it. This comparison cannot wake the app or run commands.",
            style = MaterialTheme.typography.bodySmall)
        ToggleChoice("Only my saved wake phrases", options.savedWakesOnly) {
            onOptions(options.copy(savedWakesOnly = it))
        }
        Text("Enable after saving your wake phrase. Only matching voices on the enrolled microphone can wake the app. A microphone with no saved wakes will stay idle. This turns off the one-step Back shortcut. After the beep you can still say Back and a number.",
            style = MaterialTheme.typography.bodySmall)
    }
    Text("Voice similarity: ${options.personalVoiceThreshold / 100.0}")
    Slider(
        value = options.personalVoiceThreshold.toFloat(),
        onValueChange = { onOptions(options.copy(personalVoiceThreshold = it.roundToInt())) },
        valueRange = VOICE_SIGNATURE_MIN_THRESHOLD.toFloat()..VOICE_SIGNATURE_MAX_THRESHOLD.toFloat(),
        steps = VOICE_SIGNATURE_MAX_THRESHOLD - VOICE_SIGNATURE_MIN_THRESHOLD - 1,
        enabled = options.personalVoiceEnabled
    )
    Text("Higher is stricter. For a close match on a known wake phrase or an exact one-word command, the app can also compare your voice with the average of all five samples. Both methods use this threshold. Spectral similarity alone cannot confirm a speaker. Samples stay encrypted on this phone. Raw enrollment audio is never saved or synced.",
        style = MaterialTheme.typography.bodySmall)
    Button(onClick = { show = true }, enabled = canEnroll) { Text("Enroll / test my phrases") }
    if (show) VoiceSignatureEnrollmentDialog(options.personalVoiceThreshold) { show = false }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceSignatureEnrollmentDialog(threshold: Int, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var state by remember { mutableStateOf(VoiceSignatureEnrollment.State()) }
    var controller by remember { mutableStateOf<VoiceSignatureEnrollment?>(null) }
    var confirmation by remember { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable { mutableStateOf(VoiceSignatureCatalog.phrases.first().id) }
    var showCatalog by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(context, lifecycle) {
        val enrollment = VoiceSignatureEnrollment(context) { state = it }
        controller = enrollment
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                enrollment.close()
                onDismiss()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            enrollment.close()
            controller = null
        }
    }

    val profile = state.profile
    val phoneMic = state.route == VoiceSignatureRoute.PHONE
    val phrases = VoiceSignatureCatalog.phrases
    val selected = phrases.firstOrNull { it.id == selectedId } ?: phrases.first()
    val draft = profile?.draft?.get(selected.id).orEmpty().size
    val saved = profile?.saved?.get(selected.id).orEmpty().size == VOICE_SIGNATURE_SAMPLES
    val canEdit = profile != null && !state.busy
    val next = VoiceSignatureEnrollmentGuide.nextIncomplete(selected.id, profile)
    val dismiss = {
        controller?.cancelCapture()
        onDismiss()
    }

    // One scrollable, large-screen-friendly enrollment surface, rather than a
    // cramped scrolling list inside a small AlertDialog. The focused card makes
    // the required utterance and the actual sample state unambiguous.
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(.95f).padding(horizontal = 8.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Personal Voice Signature", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = dismiss) { Text("Close") }
                }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item("overview") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Choose your microphone", style = MaterialTheme.typography.titleSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                VoiceSignatureRoute.entries.forEach { route ->
                                    FilterChip(
                                        selected = state.route == route,
                                        onClick = { controller?.select(route) },
                                        enabled = !state.busy,
                                        label = { Text(if (route == VoiceSignatureRoute.PHONE) "Phone mic" else "Earphone mic") }
                                    )
                                }
                            }
                            Text("Saved phrases: ${profile?.saved?.size ?: 0} / ${phrases.size}",
                                fontWeight = FontWeight.Medium)
                            val savedFraction = (profile?.saved?.size ?: 0).toFloat() / phrases.size
                            Box(Modifier.fillMaxWidth().height(8.dp)
                                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))) {
                                Box(Modifier.fillMaxWidth(savedFraction.coerceIn(0f, 1f)).height(8.dp)
                                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp)))
                            }
                            Text("${profile?.completedDraftCount() ?: 0} phrases have five draft samples ready to save.",
                                style = MaterialTheme.typography.bodySmall)
                            if (phoneMic) Text("Existing voice checks still work. For optional wake comparisons, save five new samples of each wake phrase you use on the phone mic. Timing patterns stay encrypted here and are excluded from exports.",
                                style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { confirmation = "refresh" }, enabled = canEdit) {
                                    Text("Refresh all words")
                                }
                                Button(onClick = { controller?.saveCompleted() },
                                    enabled = canEdit && (profile?.completedDraftCount() ?: 0) > 0) {
                                    Text("Save completed")
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = !showCatalog, onClick = { showCatalog = false },
                                    enabled = !state.busy, label = { Text("Practice") })
                                FilterChip(selected = showCatalog, onClick = { showCatalog = true },
                                    enabled = !state.busy, label = { Text("All words · ${phrases.size}") })
                            }
                        }
                    }
                    if (!showCatalog) {
                        item("selected") {
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                                Column(Modifier.fillMaxWidth().padding(16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Word ${phrases.indexOf(selected) + 1} of ${phrases.size} · ${state.route.displayName}",
                                        style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                                    Text(selected.spoken, style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                                    key(state.route, selected.id) {
                                        VoiceprintEnrollmentProgress(draft)
                                    }
                                    Text("$draft / $VOICE_SIGNATURE_SAMPLES samples verified",
                                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                    SampleProgressSegments(draft, Modifier.fillMaxWidth())
                                    Text(
                                        when {
                                            state.recording && state.readyForSpeech -> "Speak now"
                                            state.recording -> "Preparing microphone"
                                            state.validating -> "Measuring voice and capturing decoder text"
                                            state.review != null -> "Confirm your sample"
                                            state.busy -> "Processing"
                                            draft == VOICE_SIGNATURE_SAMPLES -> "Word complete"
                                            else -> "Sample ${draft + 1} of $VOICE_SIGNATURE_SAMPLES"
                                        },
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(state.message, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                                    if (!state.busy) Text(
                                        if (draft == VOICE_SIGNATURE_SAMPLES)
                                            "Save completed to activate these references. You can also test the previously saved voice."
                                        else VoiceSignatureEnrollmentGuide.hint(draft),
                                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center
                                    )
                                    if (saved) Text("Saved voice reference available",
                                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                                    if (phoneMic && selected.isWake && profile != null && !state.busy) {
                                        val ready = profile.savedWakeTrajectories(selected.id).isNotEmpty()
                                        val patterns = profile.draftObservations[selected.id].orEmpty().count { it.trajectory != null }
                                        val guidance = when {
                                            patterns < draft -> "An earlier sample has no timing pattern. Choose “Retry this word” to record five new samples for comparison."
                                            ready -> "Wake comparison ready on this microphone."
                                            patterns == VOICE_SIGNATURE_SAMPLES -> "Choose “Save completed” to enable comparison for this phrase."
                                            else -> "Wake timing patterns in draft · $patterns / $VOICE_SIGNATURE_SAMPLES"
                                        }
                                        Text(guidance, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                                    }
                                    if (state.review != null) {
                                        val review = state.review!!
                                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            VoiceObservationDetails(review.observation, phoneMic)
                                            if (selected.collectsWakeTiming(state.route, review.testing) && review.observation.trajectory == null) {
                                                Text("Only the voice reference is available. Record again for a wake timing pattern.",
                                                    style = MaterialTheme.typography.bodySmall)
                                            }
                                            review.scribStatus?.let { Text("Scrib: $it", style = MaterialTheme.typography.bodySmall) }
                                            Text("Did you say '${review.intended}'? The recognizers do not have to spell it correctly. Confirm only if this was your voice and the requested phrase.",
                                                style = MaterialTheme.typography.bodyMedium)
                                            Button(onClick = { controller?.confirmSample() }, modifier = Modifier.fillMaxWidth()) {
                                                Text(if (review.testing) "Yes · test my voice" else "Yes · keep this sample")
                                            }
                                            OutlinedButton(onClick = { controller?.cancelCapture() }, modifier = Modifier.fillMaxWidth()) {
                                                Text("No · record again")
                                            }
                                        }
                                    } else if (state.recording || state.validating) {
                                        OutlinedButton(onClick = { controller?.cancelCapture() }, modifier = Modifier.fillMaxWidth()) {
                                            Text("Cancel sample")
                                        }
                                    } else if (draft < VOICE_SIGNATURE_SAMPLES) {
                                        Button(onClick = { controller?.capture(selected, false, threshold) },
                                            enabled = canEdit, modifier = Modifier.fillMaxWidth()) {
                                            Text(if (state.busy) "Please wait" else "Record sample ${draft + 1}")
                                        }
                                    } else {
                                        Button(onClick = {
                                            if (next != null) selectedId = next.id else showCatalog = true
                                        }, enabled = canEdit, modifier = Modifier.fillMaxWidth()) {
                                            Text(if (next != null) "Next unfinished word" else "View all words")
                                        }
                                    }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = { confirmation = "retry" },
                                            enabled = canEdit && (draft > 0 || saved)) { Text("Retry this word") }
                                        OutlinedButton(onClick = { controller?.capture(selected, true, threshold) },
                                            enabled = canEdit && saved) { Text("Test saved voice") }
                                    }
                                    TextButton(onClick = { showCatalog = true }, enabled = !state.busy) {
                                        Text("Choose another word")
                                    }
                                }
                            }
                        }
                        item("sample-details") {
                            val draftRows = profile?.draftObservations?.get(selected.id).orEmpty()
                            val savedRows = profile?.savedObservations?.get(selected.id).orEmpty()
                            if (draftRows.isNotEmpty() || savedRows.isNotEmpty()) {
                                var expanded by rememberSaveable(selected.id, state.route) { mutableStateOf(false) }
                                TextButton(onClick = { expanded = !expanded }) {
                                    Text(if (expanded) "Hide captured sample details" else "Show captured sample details")
                                }
                                if (expanded) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    listOf("Draft" to draftRows, "Saved" to savedRows).forEach { (label, rows) ->
                                        rows.forEachIndexed { index, observation ->
                                            Text("$label sample ${index + 1}", fontWeight = FontWeight.SemiBold)
                                            VoiceObservationDetails(observation, phoneMic)
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        item("catalog-title") {
                            Text("All enrollment phrases", style = MaterialTheme.typography.titleMedium)
                            Text("Tap any word to practice, retry or test it. Saved references are not erased by retry.",
                                style = MaterialTheme.typography.bodySmall)
                            Text(state.message, style = MaterialTheme.typography.bodySmall)
                        }
                        items(phrases, key = { it.id }) { phrase ->
                            val count = profile?.draft?.get(phrase.id).orEmpty().size
                            val hasSaved = profile?.saved?.get(phrase.id).orEmpty().size == VOICE_SIGNATURE_SAMPLES
                            val current = phrase.id == selected.id
                            Card(colors = CardDefaults.cardColors(
                                containerColor = if (current) MaterialTheme.colorScheme.secondaryContainer
                                    else MaterialTheme.colorScheme.surfaceVariant),
                                modifier = Modifier.fillMaxWidth().clickable(enabled = !state.busy) {
                                    selectedId = phrase.id
                                    showCatalog = false
                                }) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(phrase.spoken, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                        Text("$count / $VOICE_SIGNATURE_SAMPLES",
                                            style = MaterialTheme.typography.labelLarge)
                                    }
                                    SampleProgressSegments(count, Modifier.fillMaxWidth())
                                    Text(if (hasSaved) "Saved profile" else if (count == VOICE_SIGNATURE_SAMPLES) "Ready to save" else "Not saved",
                                        style = MaterialTheme.typography.bodySmall)
                                    if (phoneMic && phrase.isWake && hasSaved) Text(
                                        if (profile?.savedWakeTrajectories(phrase.id).isNullOrEmpty())
                                            "Wake comparison needs five new samples" else "Wake comparison ready",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    item("help") {
                        Text("Each ring fills only after a quality-screened, user-confirmed sample passes the existing voice consistency checks. Both the local decoder and approved offline Scrib are tried for every sample. Differences are saved rather than rejected. No enrollment recording is created or synced.",
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { confirmation = "delete" }, enabled = !state.busy) {
                            Text("Delete this microphone profile", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }

    confirmation?.let { action ->
        val title = when (action) {
            "refresh" -> "Refresh all words?"
            "retry" -> "Retry ${selected.spoken}?"
            else -> "Delete voice profile?"
        }
        val message = when (action) {
            "refresh" -> "Restart every draft phrase for this microphone. Your saved references remain active until you save replacement samples."
            "retry" -> "Restart only this word's five draft samples. Its saved reference and all other words remain unchanged."
            else -> "Delete all saved and draft voice templates for this microphone from the phone."
        }
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = {
                    confirmation = null
                    when (action) {
                        "refresh" -> controller?.refreshAll()
                        "retry" -> controller?.retry(selected)
                        else -> controller?.delete()
                    }
                }) { Text(if (action == "delete") "Delete" else if (action == "retry") "Retry word" else "Refresh") }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } }
        )
    }
}

/** A stylized voiceprint, not a displayed real fingerprint or biometric map. */
@Composable
private fun VoiceprintEnrollmentProgress(accepted: Int) {
    val count = accepted.coerceIn(0, VOICE_SIGNATURE_SAMPLES)
    val progress by animateFloatAsState(
        targetValue = count.toFloat(),
        animationSpec = tween(450),
        label = "Accepted voice samples"
    )
    val activeColor = MaterialTheme.colorScheme.primary
    val inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .24f)
    Canvas(Modifier.size(132.dp).semantics {
        contentDescription = "$count of $VOICE_SIGNATURE_SAMPLES verified voice samples"
    }) {
        val side = size.minDimension
        val stroke = Stroke(width = side * .045f, cap = StrokeCap.Round)
        for (i in 0 until VOICE_SIGNATURE_SAMPLES) {
            val width = side * (.18f + i * .17f)
            val height = side * (.28f + i * .16f)
            val topLeft = Offset((size.width - width) / 2f, (size.height - height) / 2f)
            val bounds = Size(width, height)
            drawArc(inactiveColor, 135f, 270f, false, topLeft, bounds, style = stroke)
            val fraction = (progress - i).coerceIn(0f, 1f)
            if (fraction > 0f) drawArc(activeColor, 135f, 270f * fraction, false,
                topLeft, bounds, style = stroke)
        }
    }
}

@Composable
private fun SampleProgressSegments(accepted: Int, modifier: Modifier = Modifier) {
    val count = accepted.coerceIn(0, VOICE_SIGNATURE_SAMPLES)
    Row(modifier.semantics { contentDescription = "$count of $VOICE_SIGNATURE_SAMPLES draft samples" },
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(VOICE_SIGNATURE_SAMPLES) { index ->
            Box(Modifier.weight(1f).height(7.dp).background(
                if (index < count) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .18f),
                RoundedCornerShape(5.dp)
            ))
        }
    }
}


@Composable
private fun VoiceObservationDetails(observation: VoiceSignatureObservation, phoneMic: Boolean) {
    fun shown(text: String?): String = when {
        text == null -> "Unavailable"
        text.isBlank() -> "No words decoded"
        else -> text
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Internal: ${shown(observation.local)}", style = MaterialTheme.typography.bodySmall)
        Text("Scrib: ${shown(observation.scrib)}", style = MaterialTheme.typography.bodySmall)
        if (phoneMic && observation.trajectory != null) {
            Text("Wake timing pattern captured", style = MaterialTheme.typography.bodySmall)
        }
        observation.acoustics?.let { a ->
            Text("Measured voice features", fontWeight = FontWeight.Medium)
            val pitch = a.pitchHz?.let { "${it[0].roundToInt()}–${it[2].roundToInt()} Hz (median ${it[1].roundToInt()} Hz)" }
                ?: "Not reliably voiced"
            Text("Pitch: $pitch", style = MaterialTheme.typography.bodySmall)
            Text("Duration: ${a.durationMs.roundToInt()} ms · RMS: ${a.rmsDbfs.roundToInt()} dBFS · Peak: ${a.peakDbfs.roundToInt()} dBFS",
                style = MaterialTheme.typography.bodySmall)
            Text("Spectral centroid: ${a.centroidHz.roundToInt()} Hz · 85% energy below ${a.rolloffHz.roundToInt()} Hz",
                style = MaterialTheme.typography.bodySmall)
            Text("Relative spectrum (timbre)", style = MaterialTheme.typography.labelMedium)
            val labels = listOf("0–250", "250–500", "500–1000", "1–2k", "2–4k", "4–8k")
            labels.zip(a.bandFractions).forEach { (label, fraction) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("$label Hz", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                    Box(Modifier.weight(2f).height(6.dp)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .14f), RoundedCornerShape(4.dp))) {
                        Box(Modifier.fillMaxWidth(fraction.toFloat().coerceIn(0f, 1f)).height(6.dp)
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)))
                    }
                    Text("${(fraction * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
