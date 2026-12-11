package com.praveen.ridernotes.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal val LocalDesktopMotionFeedback = compositionLocalOf { true }

@Composable
internal fun DesktopInteractionSettingsDialog(onDismiss: () -> Unit) {
    val preferences = LocalPcReading.current
    var soundsEnabled by remember { mutableStateOf(DesktopInteractionSounds.enabled) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Interaction feedback") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FeedbackSwitch("Interface sounds", soundsEnabled) { enabled ->
                    DesktopInteractionSounds.enabled = enabled
                    soundsEnabled = enabled
                    if (enabled) DesktopInteractionSounds.playClick()
                }
                FeedbackSwitch("Press animations and shimmer", preferences.settings.motionFeedback) { enabled ->
                    preferences.update { it.copy(motionFeedback = enabled) }
                    DesktopInteractionSounds.playClick()
                }
            }
        },
        confirmButton = { DesktopTextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun FeedbackSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}
