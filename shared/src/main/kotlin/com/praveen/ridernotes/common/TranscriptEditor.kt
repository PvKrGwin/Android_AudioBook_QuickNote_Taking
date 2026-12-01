package com.praveen.ridernotes.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

data class TranscriptLine(val startMs: Long?, val endMs: Long?, val text: String)

object TranscriptEdits {
    fun lines(json: JSONObject, edited: Boolean = true): List<TranscriptLine> {
        val keys = if (edited && json.has("editedTranscript")) {
            "editedTranscript" to "editedTranscriptSegments"
        } else "transcript" to "transcriptSegments"
        val segments = json.optJSONArray(keys.second)
        val lines = (0 until (segments?.length() ?: 0)).mapNotNull { index ->
            val segment = segments?.optJSONObject(index) ?: return@mapNotNull null
            val start = segment.optLong("startMs", -1)
            val end = segment.optLong("endMs", -1)
            val text = segment.optString("text").trim()
            if (start >= 0 && end > start && text.isNotEmpty()) TranscriptLine(start, end, text) else null
        }
        return lines.ifEmpty {
            listOfNotNull(json.optString(keys.first, "").trim().takeIf(String::isNotBlank)?.let {
                TranscriptLine(null, null, it)
            })
        }
    }

    @Synchronized
    fun save(file: File, expected: List<TranscriptLine>, replacement: List<String>?) {
        val json = JSONObject(file.readText())
        check(lines(json) == expected) { "This transcript changed. Reopen the editor and try again." }
        if (replacement == null) {
            json.remove("editedTranscript")
            json.remove("editedTranscriptSegments")
        } else {
            require(replacement.size == expected.size && replacement.all(String::isNotBlank))
            val newText = replacement.map(String::trim)
            json.put("editedTranscript", newText.joinToString(" "))
            val segments = JSONArray()
            expected.zip(newText).forEach { (line, value) ->
                if (line.startMs != null && line.endMs != null) {
                    segments.put(JSONObject().put("startMs", line.startMs).put("endMs", line.endMs).put("text", value))
                }
            }
            json.put("editedTranscriptSegments", segments)
        }
        val staged = File.createTempFile("transcript-edit-", ".tmp", file.parentFile)
        try {
            staged.writeText(json.toString(2))
            Files.move(staged.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            staged.delete()
        }
    }
}

@Composable
fun TranscriptEditor(
    current: List<TranscriptLine>,
    original: List<TranscriptLine>,
    edited: Boolean,
    onSave: (List<String>?) -> String?,
    onDismiss: () -> Unit
) {
    var values by remember(current) { mutableStateOf(current.map(TranscriptLine::text)) }
    var showOriginal by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun save(text: List<String>?) {
        error = onSave(text)
        if (error == null) onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (showOriginal) "Original transcript" else "Edit transcript") },
        text = {
            Column(
                Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Correct the words in each segment. Playback timestamps stay the same.",
                    style = MaterialTheme.typography.bodySmall)
                if (edited) TextButton(onClick = { showOriginal = !showOriginal }) {
                    Text(if (showOriginal) "Back to edits" else "View original")
                }
                if (showOriginal) {
                    original.forEach { line -> Text("${line.label()}  ${line.text}") }
                } else {
                    current.forEachIndexed { index, line ->
                        OutlinedTextField(
                            value = values[index],
                            onValueChange = { value -> values = values.toMutableList().apply { set(index, value) } },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(line.label()) }
                        )
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (showOriginal) TextButton(onClick = { save(null) }) { Text("Restore original") }
            else TextButton(enabled = values.all(String::isNotBlank) && values != current.map(TranscriptLine::text),
                onClick = { save(values) }) { Text("Save edits") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

private fun TranscriptLine.label(): String =
    startMs?.let { "${formatTranscriptTime(it)} – ${formatTranscriptTime(endMs ?: it)}" } ?: "Transcript"

private fun formatTranscriptTime(ms: Long): String =
    String.format(Locale.ROOT, "%02d:%02d", ms / 60_000L, ms / 1_000L % 60L)
