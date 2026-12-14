package com.praveen.ridernotes.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.praveen.ridernotes.appearance.TactileTextButton
import com.praveen.ridernotes.appearance.RecordingStopControl
import com.praveen.ridernotes.recording.ControlOperation
import com.praveen.ridernotes.recording.ControlOwnership
import com.praveen.ridernotes.recording.ControlPhase

@Composable
internal fun VoiceCommandStatus(
    listening: Boolean,
    recording: Boolean,
    message: String?,
    onCancel: () -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit
) {
    val control by ControlOwnership.state.collectAsState()
    if (!listening && !recording && message == null) return
    if (recording && control.operation == ControlOperation.RECORDING) {
        when (control.phase) {
            ControlPhase.PREPARING, ControlPhase.ACTIVE -> RecordingStopControl(
                recordingInProgress = control.phase == ControlPhase.ACTIVE,
                onStop = onStop
            )
            ControlPhase.FINISHING -> Text(
                "Saving recording…",
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            else -> Unit
        }
        return
    }
    if (!listening && message == null) return
    val label = when {
        listening -> message?.takeIf { it.isNotBlank() } ?: "Listening · say your wake phrase + Record"
        else -> message.orEmpty()
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        when {
            listening -> TactileTextButton(onClick = onCancel, playTapSound = false) { Text("Cancel") }
            else -> TactileTextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

