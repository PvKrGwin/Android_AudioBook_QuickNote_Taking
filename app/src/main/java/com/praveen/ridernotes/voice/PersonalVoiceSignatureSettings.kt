package com.praveen.ridernotes.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
    ToggleChoice("Verify my wake phrases and commands", options.personalVoiceEnabled) {
        onOptions(options.copy(personalVoiceEnabled = it))
    }
    Text("Optional, off by default. Verifies enrolled phrases before note recording, including the wake phrase, command and Back shortcut. Commands during an ongoing note are not yet protected. An untrained phrase or unavailable profile is rejected when enabled; enroll the phone and headset microphones you use.",
        style = MaterialTheme.typography.bodySmall)
    Text("Voice similarity: ${options.personalVoiceThreshold / 100.0}")
    Slider(
        value = options.personalVoiceThreshold.toFloat(),
        onValueChange = { onOptions(options.copy(personalVoiceThreshold = it.roundToInt())) },
        valueRange = VOICE_SIGNATURE_MIN_THRESHOLD.toFloat()..VOICE_SIGNATURE_MAX_THRESHOLD.toFloat(),
        steps = VOICE_SIGNATURE_MAX_THRESHOLD - VOICE_SIGNATURE_MIN_THRESHOLD - 1,
        enabled = options.personalVoiceEnabled
    )
    Text("Higher is stricter. Similarity is not a probability, and this feature does not authenticate live speech or remove simultaneous voices. All templates stay encrypted on this phone; no raw enrollment audio is saved or synced.",
        style = MaterialTheme.typography.bodySmall)
    Button(onClick = { show = true }, enabled = canEnroll) { Text("Enroll / test my phrases") }
    if (show) VoiceSignatureEnrollmentDialog(options.personalVoiceThreshold) { show = false }
}

@Composable
private fun VoiceSignatureEnrollmentDialog(threshold: Int, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var state by remember { mutableStateOf(VoiceSignatureEnrollment.State()) }
    var controller by remember { mutableStateOf<VoiceSignatureEnrollment?>(null) }
    var confirmation by remember { mutableStateOf<String?>(null) }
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
    AlertDialog(
        onDismissRequest = {
            controller?.cancelCapture()
            onDismiss()
        },
        title = { Text("Personal Voice Signature") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Choose the actual microphone. Say each phrase once per sample at a normal, clear speaking level, varying speed and intonation slightly. Pause other media. Five accepted samples are required per phrase.",
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    VoiceSignatureRoute.entries.forEach { route ->
                        TextButton(onClick = { controller?.select(route) }, enabled = !state.busy && state.route != route) {
                            Text(if (route == VoiceSignatureRoute.PHONE) "Phone mic" else "Earphone mic")
                        }
                    }
                }
                Text(state.route.displayName, fontWeight = FontWeight.SemiBold)
                Text(state.message, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface)
                Text("Saved phrases: ${profile?.saved?.size ?: 0} / ${VoiceSignatureCatalog.phrases.size} · Draft ready: ${profile?.completedDraftCount() ?: 0}")
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { confirmation = "refresh" }, enabled = profile != null && !state.busy) {
                        Text("Refresh all words")
                    }
                    TextButton(onClick = { controller?.saveCompleted() }, enabled = !state.busy && (profile?.completedDraftCount() ?: 0) > 0) {
                        Text("Save completed")
                    }
                }
                Text("If the internal recognizer misses the phrase, its short audio sample is checked by your approved offline Scrib app. Rider Notes does not create an enrollment recording or sync it.",
                    style = MaterialTheme.typography.bodySmall)
                if (state.recording || state.validating) TextButton(onClick = { controller?.cancelCapture() }) { Text("Cancel sample") }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    items(VoiceSignatureCatalog.phrases, key = { it.id }) { phrase ->
                        val draft = profile?.draft?.get(phrase.id).orEmpty().size
                        val saved = profile?.saved?.get(phrase.id).orEmpty().size == VOICE_SIGNATURE_SAMPLES
                        Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            Text(phrase.spoken, fontWeight = FontWeight.Medium)
                            Text("Draft: $draft / $VOICE_SIGNATURE_SAMPLES · ${if (saved) "Saved profile" else "Not saved"}",
                                style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                TextButton(
                                    onClick = { controller?.capture(phrase, false, threshold) },
                                    enabled = profile != null && !state.busy && draft < VOICE_SIGNATURE_SAMPLES
                                ) { Text("Record") }
                                TextButton(
                                    onClick = { controller?.retry(phrase) },
                                    enabled = profile != null && !state.busy && draft > 0
                                ) { Text("Retry") }
                                TextButton(
                                    onClick = { controller?.capture(phrase, true, threshold) },
                                    enabled = !state.busy && saved
                                ) { Text("Test") }
                            }
                        }
                    }
                }
                TextButton(onClick = { confirmation = "delete" }, enabled = !state.busy) {
                    Text("Delete this microphone profile", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = { controller?.cancelCapture(); onDismiss() }) { Text("Close") } }
    )
    confirmation?.let { action ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(if (action == "refresh") "Refresh all words?" else "Delete voice profile?") },
            text = { Text(if (action == "refresh")
                "Restart every draft phrase for this microphone. Your saved references remain active until you save replacement samples."
                else "Delete all saved and draft voice templates for this microphone from the phone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmation = null
                    if (action == "refresh") controller?.refreshAll() else controller?.delete()
                }) { Text(if (action == "refresh") "Refresh" else "Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } }
        )
    }
}
