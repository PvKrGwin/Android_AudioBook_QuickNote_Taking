package com.praveen.ridernotes.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun ChangeDetails(notes: List<String>, topics: List<String>) {
    Column(
        Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (notes.isEmpty() && topics.isEmpty()) Text("No Notes or Topics changes found.")
        listOf("Notes" to notes, "Topics" to topics).forEach { (heading, changes) ->
            if (changes.isNotEmpty()) {
                Text(heading, fontWeight = FontWeight.SemiBold)
                changes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
