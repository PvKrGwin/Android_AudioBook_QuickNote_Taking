package com.praveen.ridernotes.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.praveen.ridernotes.appearance.TactileButton
import com.praveen.ridernotes.appearance.TactileTextButton
import com.praveen.ridernotes.recording.HandsFreeSession

@Composable
internal fun HandsFreeListeningSettings(
    state: HandsFreeSession.State,
    microphoneEnabled: Boolean,
    canStart: Boolean,
    onStart: () -> String?,
    onEnd: () -> Unit,
    onRequestMicrophone: () -> Unit
) {
    val context = LocalContext.current
    var startError by remember { mutableStateOf<String?>(null) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Hands-free listening", fontWeight = FontWeight.Bold)
            if (state.isActive) {
                Text(
                    state.message ?: "Hands-free session active",
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Text("Say “Rider Notes, Record” to start a note or “Rider Notes, Stop” to save it.")
                if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                    Text(
                        "To end listening, return to this screen.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                TactileTextButton(onClick = onEnd, playTapSound = false) { Text("End listening") }
            } else {
                Text(
                    "Start before locking the phone. The phone mic checks for commands on this device. " +
                        "Audio is saved when you start a note."
                )
                Text(
                    "Listening ends when you stop the session or the battery drops below 15%. " +
                        "One reminder plays after 30 minutes, once any active command or recording finishes."
                )
                if (microphoneEnabled) {
                    TactileButton(onClick = { startError = onStart() }, enabled = canStart) {
                        Text("Start hands-free listening")
                    }
                } else {
                    TactileButton(onClick = onRequestMicrophone) { Text("Enable microphone") }
                }
                (startError ?: state.message)?.let {
                    Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
