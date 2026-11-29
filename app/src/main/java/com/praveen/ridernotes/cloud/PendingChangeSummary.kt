package com.praveen.ridernotes.cloud

import android.content.Context
import com.praveen.ridernotes.recording.SavedVoiceNoteRepository
import com.praveen.ridernotes.topics.TopicLibraryRepository
import org.json.JSONObject

data class PendingChangeSummary(
    val notes: List<String>,
    val topics: List<String>
) {
    val isEmpty: Boolean get() = notes.isEmpty() && topics.isEmpty()
}

/** Brief, non-destructive preview of local changes waiting for an explicit upload. */
object PendingChangeSummaryBuilder {
    fun build(context: Context): PendingChangeSummary {
        val pending = DeltaChangeJournal.pendingEntries(context)
        val notesByBase = SavedVoiceNoteRepository.load(context, includeTopicOnly = true)
            .associateBy { it.audioFile.nameWithoutExtension }
        val library = TopicLibraryRepository.load(context)
        val items = library.items.associateBy { it.id }
        val noteChanges = linkedMapOf<String, String>()
        val topicChanges = mutableListOf<String>()

        pending.forEach { entry ->
            val revision = entry.revision
            when (revision.kind) {
                DeltaEntityKind.RECORDING_AUDIO,
                DeltaEntityKind.RECORDING_METADATA,
                DeltaEntityKind.TRANSCRIPT -> {
                    val base = revision.entityId.substringAfter(':')
                    val note = notesByBase[base]
                    noteChanges[base] = entry.summary ?: when (revision.operation) {
                        DeltaOperation.DELETE -> "Deleted recording: ${readableBase(base)}"
                        DeltaOperation.UPSERT -> {
                            val action = if (revision.parentRevisionId == null) "Added" else "Updated"
                            if (note != null) {
                                "$action ${note.sourceApp} · ${note.title} · ${note.recordedAtLabel}"
                            } else {
                                "$action recording: ${readableBase(base)}"
                            }
                        }
                    }
                }
                DeltaEntityKind.TOPIC_GROUP -> {
                    val json = revision.payloadJson?.let(::json)
                    val name = json?.optString("name")?.takeIf(String::isNotBlank)
                    topicChanges += entry.summary ?: when (revision.operation) {
                        DeltaOperation.DELETE -> "Folder deleted: ${revision.entityId.substringAfter(':').take(8)}"
                        DeltaOperation.UPSERT -> if (revision.parentRevisionId == null) {
                            "Folder added: ${name ?: "Untitled"}"
                        } else {
                            "Folder updated: ${name ?: "Untitled"}"
                        }
                    }
                }
                DeltaEntityKind.TOPIC_ITEM -> {
                    val json = revision.payloadJson?.let(::json)
                    val name = json?.optString("title")?.takeIf(String::isNotBlank)
                        ?: items[revision.entityId.substringAfter(':')]?.title
                        ?: "Topic point"
                    topicChanges += entry.summary ?: when (revision.operation) {
                        DeltaOperation.DELETE -> "Point deleted: $name"
                        DeltaOperation.UPSERT -> if (revision.parentRevisionId == null) {
                            "Point added: $name"
                        } else {
                            "Point updated: $name"
                        }
                    }
                }
                DeltaEntityKind.TOPIC_PLACEMENT -> {
                    val json = revision.payloadJson?.let(::json)
                    val itemName = json?.optString("itemId")?.let { items[it]?.title } ?: "Topic point"
                    val detail = when {
                        revision.operation == DeltaOperation.DELETE -> "Placement deleted: $itemName"
                        json?.optBoolean("important") == true -> "Starred or moved: $itemName"
                        !json?.optString("color").isNullOrBlank() && json?.optString("color") != "WHITE" ->
                            "Highlight changed: $itemName → ${json?.optString("color")}"
                        else -> "Unstarred, moved or reordered: $itemName"
                    }
                    topicChanges += entry.summary ?: detail
                }
                DeltaEntityKind.TOPIC_LEGEND -> topicChanges +=
                    entry.summary ?: "Topic colour legend updated"
                DeltaEntityKind.ATTACHMENT -> topicChanges += entry.summary ?:
                    if (revision.operation == DeltaOperation.DELETE) "Attachment deleted" else "Attachment added or updated"
            }
        }
        return PendingChangeSummary(noteChanges.values.toList(), topicChanges.distinct())
    }

    private fun json(value: String): JSONObject? = runCatching { JSONObject(value) }.getOrNull()

    private fun readableBase(base: String): String = base
        .replace('_', ' ')
        .replace(Regex("\\s+"), " ")
        .trim()
}
