package com.praveen.ridernotes.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.praveen.ridernotes.common.ClickEffectTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun DeviceStorageWarning(modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Text(DeviceStorage.warning, Modifier.padding(10.dp), color = MaterialTheme.colorScheme.onErrorContainer)
    }
}

@Composable
fun DeviceStorageDialog(body: @Composable (String) -> Unit = { Text(it) }) {
    val message by DeviceStorageAlerts.message.collectAsState()
    message?.let {
        AlertDialog(
            onDismissRequest = DeviceStorageAlerts::clear,
            title = { Text("Device storage") },
            text = { body(it) },
            confirmButton = { TextButton(onClick = DeviceStorageAlerts::clear) { Text("OK") } }
        )
    }
}
