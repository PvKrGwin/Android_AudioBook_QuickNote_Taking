package com.praveen.ridernotes.cloud

import com.praveen.ridernotes.common.isPcTextNoteMarker
import android.content.Context
import com.praveen.ridernotes.recording.SavedVoiceNoteRepository
import com.praveen.ridernotes.topics.TopicLibraryRepository
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

data class PendingChangeSummary(
    val notes: List<String>,
    val topics: List<String>
) {
    val isEmpty: Boolean get() = notes.isEmpty() && topics.isEmpty()
}

/** Brief, non-destructive preview of local changes waiting for an explicit upload. */
object PendingChangeSummaryBuilder {
    fun build(context: Context): PendingChangeSummary {
        return summarize(context, DeltaChangeJournal.pendingEntries(context))
    }

    fun incoming(context: Context, expectedRevision: String): PendingChangeSummary {
        val destination = CloudSyncManager.destinationDocument(context)
            ?: error("Cloud 1 is unavailable.")
        val revision = CloudSyncManager.remoteRevision(context)
        check(revision?.revisionId == expectedRevision) {
            "The cloud version changed. Check for the latest version again."
        }
        val remote = DeltaCloudTransport.readPublishedIndex(context, destination, revision)
            ?: throw CloudRevisionNotReady("The cloud change index is not available yet. Wait for Drive to finish, then refresh.")
        val changes = incomingEntries(DeltaChangeJournal.entries(context), remote)
        val objects = if (changes.any { it.revision.kind == DeltaEntityKind.RECORDING_METADATA }) {
            destination.findFile(DeltaCloudTransport.OBJECT_DIRECTORY)
        } else null
        val labels = if (objects == null) emptyMap() else changes.mapNotNull { entry ->
            val note = entry.revision
            if (note.kind != DeltaEntityKind.RECORDING_METADATA || note.operation != DeltaOperation.UPSERT) {
                return@mapNotNull null
            }
            val metadata = runCatching { DeltaCloudTransport.readPreviewMetadata(context, objects, note) }.getOrNull()
                ?: return@mapNotNull null
            val label = listOf(metadata.optString("sourceApp"), metadata.optString("title")).filter(String::isNotBlank)
            note.entityId.substringAfter(':') to label.joinToString(" · ")
        }.toMap()
        check(CloudSyncManager.remoteRevision(context) == revision) {
            "The cloud version changed while loading the preview."
        }
        return summarize(context, changes, labels)
    }

    internal fun incomingEntries(
        localEntries: List<DeltaChangeJournal.Entry>,
        remoteEntries: List<DeltaChangeJournal.Entry>
    ): List<DeltaChangeJournal.Entry> {
        val local = localEntries.associateBy { it.revision.entityId }
        return remoteEntries.filter { entry ->
            val incoming = entry.revision
            val existing = local[incoming.entityId]?.revision
            incoming.revisionId != existing?.revisionId &&
                incoming.revisionId !in existing?.ancestorRevisionIds.orEmpty() &&
                (incoming.operation != existing?.operation || incoming.sha256 != existing?.sha256 ||
                    incoming.relativePath != existing?.relativePath)
        }
    }

    fun fromStagedBackup(context: Context, backup: File): PendingChangeSummary? {
        return ZipFile(backup).use { archive ->
            val journal = archive.getEntry(DeltaChangeJournal.FILE_NAME) ?: return@use null
            val entries = archive.getInputStream(journal).bufferedReader().use {
                DeltaChangeJournal.decodeCloudIndex(it.readText())
            }
            val changes = incomingEntries(DeltaChangeJournal.entries(context), entries)
            summarize(context, changes)
        }
    }

    fun rememberApplied(context: Context, summary: PendingChangeSummary) {
        context.getSharedPreferences("rider_change_review", Context.MODE_PRIVATE).edit()
            .putString("last_applied", JSONObject()
                .put("notes", org.json.JSONArray(summary.notes))
                .put("topics", org.json.JSONArray(summary.topics)).toString()).apply()
    }

    fun lastApplied(context: Context): PendingChangeSummary? {
        val value = context.getSharedPreferences("rider_change_review", Context.MODE_PRIVATE)
            .getString("last_applied", null)?.let(::json) ?: return null
        fun entries(key: String) = value.optJSONArray(key)?.let { array ->
            (0 until array.length()).map(array::getString)
        }.orEmpty()
        return PendingChangeSummary(entries("notes"), entries("topics"))
    }

    private fun summarize(
        context: Context,
        pending: List<DeltaChangeJournal.Entry>,
        remoteNoteLabels: Map<String, String> = emptyMap()
    ): PendingChangeSummary {
        val notesByBase = SavedVoiceNoteRepository.load(context, includeTopicOnly = true)
            .associateBy { it.audioFile.nameWithoutExtension }
        val library = TopicLibraryRepository.load(context)
        val items = library.items.associateBy { it.id }
        val noteChanges = linkedMapOf<String, String>()
        val topicChanges = mutableListOf<String>()

        pending.forEach { entry ->
            val revision = entry.revision
            if (revision.kind == DeltaEntityKind.RECORDING_AUDIO &&
                isPcTextNoteMarker(revision.relativePath, revision.sizeBytes, revision.sha256)
            ) return@forEach
            when (revision.kind) {
                DeltaEntityKind.RECORDING_AUDIO,
                DeltaEntityKind.RECORDING_METADATA,
                DeltaEntityKind.TRANSCRIPT -> {
                    val base = revision.entityId.substringAfter(':')
                    val note = notesByBase[base]
                    val kind = when (revision.kind) {
                        DeltaEntityKind.RECORDING_AUDIO -> "Audio"
                        DeltaEntityKind.TRANSCRIPT -> "Transcript"
                        else -> "Note details"
                    }
                    noteChanges[revision.entityId] = entry.summary ?: when (revision.operation) {
                        DeltaOperation.DELETE -> "Deleted ${kind.lowercase()}: ${readableBase(base)}"
                        DeltaOperation.UPSERT -> {
                            val action = if (revision.parentRevisionId == null) "Added" else "Updated"
                            if (note != null) {
                                "$action ${kind.lowercase()} · ${note.sourceApp} · ${note.title} · ${note.recordedAtLabel}"
                            } else "$action ${kind.lowercase()}: ${remoteNoteLabels[base]?.takeIf(String::isNotBlank) ?: readableBase(base)}"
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
        return PendingChangeSummary(noteChanges.values.distinct(), topicChanges.distinct())
    }

    private fun json(value: String): JSONObject? = runCatching { JSONObject(value) }.getOrNull()

    private fun readableBase(base: String): String = base
        .replace('_', ' ')
        .replace(Regex("\\s+"), " ")
        .trim()
}
