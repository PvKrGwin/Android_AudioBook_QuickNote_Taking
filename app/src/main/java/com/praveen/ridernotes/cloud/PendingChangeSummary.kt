package com.praveen.ridernotes.cloud

import android.content.Context
import com.praveen.ridernotes.common.isPcTextNoteMarker
import com.praveen.ridernotes.recording.SavedVoiceNote
import com.praveen.ridernotes.recording.SavedVoiceNoteRepository
import com.praveen.ridernotes.topics.TopicLibrary
import com.praveen.ridernotes.topics.TopicLibraryRepository
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

sealed interface PendingChangeTarget {
    data class Note(val audioFileName: String, val area: NoteArea) : PendingChangeTarget
    data class TopicPoint(val placementId: String) : PendingChangeTarget

    enum class NoteArea { NOTE, TYPED_TEXT, TRANSCRIPT }
}

data class PendingChangeRow(
    val entityId: String,
    val label: String,
    val target: PendingChangeTarget? = null
)

data class PendingChangeSummary(
    val noteRows: List<PendingChangeRow>,
    val topicRows: List<PendingChangeRow>
) {
    val notes: List<String> get() = noteRows.map(PendingChangeRow::label).distinct()
    val topics: List<String> get() = topicRows.map(PendingChangeRow::label).distinct()
    val isEmpty: Boolean get() = noteRows.isEmpty() && topicRows.isEmpty()
}

/** Brief, non-destructive preview of local changes waiting for an explicit upload. */
object PendingChangeSummaryBuilder {
    fun build(context: Context): PendingChangeSummary {
        return summarize(context, DeltaChangeJournal.pendingEntries(context), includeNavigation = true)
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
            (0 until array.length()).map { index ->
                PendingChangeRow("last-applied:$key:$index", array.getString(index))
            }
        }.orEmpty()
        return PendingChangeSummary(entries("notes"), entries("topics"))
    }

    private fun summarize(
        context: Context,
        pending: List<DeltaChangeJournal.Entry>,
        remoteNoteLabels: Map<String, String> = emptyMap(),
        includeNavigation: Boolean = false
    ): PendingChangeSummary = summarizeEntries(
        pending = pending,
        notes = SavedVoiceNoteRepository.load(context, includeTopicOnly = true),
        library = TopicLibraryRepository.load(context),
        remoteNoteLabels = remoteNoteLabels,
        includeNavigation = includeNavigation
    )

    internal fun summarizeEntries(
        pending: List<DeltaChangeJournal.Entry>,
        notes: List<SavedVoiceNote>,
        library: TopicLibrary,
        remoteNoteLabels: Map<String, String> = emptyMap(),
        includeNavigation: Boolean = false
    ): PendingChangeSummary {
        val notesByBase = notes.groupBy { it.audioFile.nameWithoutExtension }
        val items = library.items.associateBy { it.id }
        val groups = library.groups.mapTo(hashSetOf()) { it.id }
        val livePlacements = if (includeNavigation) {
            library.placements.filter { it.groupId in groups && it.itemId in items }
        } else emptyList()
        val placementsById = livePlacements.associateBy { it.id }
        val placementsByItem = livePlacements.distinctBy { it.itemId }.associateBy { it.itemId }
        val placementByRecording = livePlacements.mapNotNull { placement ->
            items[placement.itemId]?.takeIf { it.type == TopicLibraryRepository.TYPE_RECORDING }
                ?.target?.let { it to placement.id }
        }.distinctBy { it.first }.toMap()
        val noteChanges = linkedMapOf<String, PendingChangeRow>()
        val topicChanges = linkedMapOf<String, PendingChangeRow>()

        pending.forEach { entry ->
            val revision = entry.revision
            if (revision.kind == DeltaEntityKind.RECORDING_AUDIO &&
                isPcTextNoteMarker(revision.relativePath, revision.sizeBytes, revision.sha256)
            ) return@forEach
            val id = revision.entityId.substringAfter(':')
            val canNavigate = includeNavigation && revision.operation == DeltaOperation.UPSERT
            fun addTopic(label: String, target: PendingChangeTarget.TopicPoint? = null) {
                topicChanges[revision.entityId] = PendingChangeRow(revision.entityId, label, target)
            }
            when (revision.kind) {
                DeltaEntityKind.RECORDING_AUDIO,
                DeltaEntityKind.RECORDING_METADATA,
                DeltaEntityKind.TRANSCRIPT -> {
                    val matchingNotes = notesByBase[id].orEmpty()
                    val audioName = revision.relativePath?.substringAfterLast('/')
                    val exactNote = if (revision.kind == DeltaEntityKind.RECORDING_AUDIO && audioName != null) {
                        matchingNotes.firstOrNull { it.audioFile.name == audioName }
                    } else matchingNotes.singleOrNull()
                    val note = exactNote ?: matchingNotes.lastOrNull()
                    val kind = when (revision.kind) {
                        DeltaEntityKind.RECORDING_AUDIO -> "Audio"
                        DeltaEntityKind.TRANSCRIPT -> "Transcript"
                        else -> "Note details"
                    }
                    val label = entry.summary ?: when (revision.operation) {
                        DeltaOperation.DELETE -> "Deleted ${kind.lowercase()}: ${readableBase(id)}"
                        DeltaOperation.UPSERT -> {
                            val action = if (revision.parentRevisionId == null) "Added" else "Updated"
                            if (note != null) {
                                "$action ${kind.lowercase()} · ${note.sourceApp} · ${note.title} · ${note.recordedAtLabel}"
                            } else "$action ${kind.lowercase()}: ${remoteNoteLabels[id]?.takeIf(String::isNotBlank) ?: readableBase(id)}"
                        }
                    }
                    val target = when {
                        !canNavigate || exactNote == null -> null
                        exactNote.topicOnly -> placementByRecording[exactNote.audioFile.name]
                            ?.let { PendingChangeTarget.TopicPoint(it) }
                        else -> PendingChangeTarget.Note(
                            exactNote.audioFile.name,
                            when {
                                revision.kind == DeltaEntityKind.TRANSCRIPT ||
                                    (revision.kind == DeltaEntityKind.RECORDING_METADATA &&
                                        entry.summary?.startsWith("Transcript corrected · ") == true) ->
                                    PendingChangeTarget.NoteArea.TRANSCRIPT
                                exactNote.textOnly -> PendingChangeTarget.NoteArea.TYPED_TEXT
                                else -> PendingChangeTarget.NoteArea.NOTE
                            }
                        )
                    }
                    noteChanges[revision.entityId] = PendingChangeRow(revision.entityId, label, target)
                }
                DeltaEntityKind.TOPIC_GROUP -> {
                    val json = revision.payloadJson?.let(::json)
                    val name = json?.optString("name")?.takeIf(String::isNotBlank)
                    addTopic(entry.summary ?: when (revision.operation) {
                        DeltaOperation.DELETE -> "Folder deleted: ${id.take(8)}"
                        DeltaOperation.UPSERT -> if (revision.parentRevisionId == null) {
                            "Folder added: ${name ?: "Untitled"}"
                        } else {
                            "Folder updated: ${name ?: "Untitled"}"
                        }
                    })
                }
                DeltaEntityKind.TOPIC_ITEM -> {
                    val json = revision.payloadJson?.let(::json)
                    val name = json?.optString("title")?.takeIf(String::isNotBlank)
                        ?: items[id]?.title
                        ?: "Topic point"
                    val label = entry.summary ?: when (revision.operation) {
                        DeltaOperation.DELETE -> "Point deleted: $name"
                        DeltaOperation.UPSERT -> if (revision.parentRevisionId == null) {
                            "Point added: $name"
                        } else {
                            "Point updated: $name"
                        }
                    }
                    val target = if (canNavigate) placementsByItem[id]?.let { PendingChangeTarget.TopicPoint(it.id) } else null
                    addTopic(label, target)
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
                    val target = if (canNavigate) placementsById[id]?.let { PendingChangeTarget.TopicPoint(it.id) } else null
                    addTopic(entry.summary ?: detail, target)
                }
                DeltaEntityKind.TOPIC_LEGEND -> addTopic(entry.summary ?: "Topic colour legend updated")
                DeltaEntityKind.ATTACHMENT -> {
                    val label = entry.summary ?:
                        if (revision.operation == DeltaOperation.DELETE) "Attachment deleted" else "Attachment added or updated"
                    val target = if (canNavigate) placementsByItem[id]?.let { PendingChangeTarget.TopicPoint(it.id) } else null
                    addTopic(label, target)
                }
            }
        }
        return PendingChangeSummary(noteChanges.values.toList(), topicChanges.values.toList())
    }

    private fun json(value: String): JSONObject? = runCatching { JSONObject(value) }.getOrNull()

    private fun readableBase(base: String): String = base
        .replace('_', ' ')
        .replace(Regex("\\s+"), " ")
        .trim()
}
