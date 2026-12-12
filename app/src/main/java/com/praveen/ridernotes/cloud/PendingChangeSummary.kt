package com.praveen.ridernotes.cloud

import android.content.Context
import com.praveen.ridernotes.common.isPcTextNoteMarker
import com.praveen.ridernotes.common.topic.TopicFolderNode
import com.praveen.ridernotes.common.topic.TopicFolderTree
import com.praveen.ridernotes.common.topic.equivalentTopicPayload
import com.praveen.ridernotes.recording.SavedVoiceNote
import com.praveen.ridernotes.recording.SavedVoiceNoteRepository
import com.praveen.ridernotes.topics.TopicLibrary
import com.praveen.ridernotes.topics.TopicLibraryRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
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
    private const val LAST_APPLIED = "last_applied"
    private const val SHOW_LAST_APPLIED = "show_last_applied"
    private val mutableAppliedVersion = MutableStateFlow(0L)
    val appliedVersion = mutableAppliedVersion.asStateFlow()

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
        val changes = remoteEntries.filter { entry ->
            val incoming = entry.revision
            val existing = local[incoming.entityId]?.revision
            incoming.revisionId != existing?.revisionId &&
                incoming.revisionId !in existing?.ancestorRevisionIds.orEmpty() &&
                (incoming.operation != existing?.operation || incoming.sha256 != existing?.sha256 ||
                    incoming.relativePath != existing?.relativePath) &&
                !incoming.hasEquivalentInlineTopicPayload(existing)
        }
        val previousFolders by lazy { localEntries.mapNotNull(::folderNode) }
        val incomingFolders by lazy { remoteEntries.mapNotNull(::folderNode) }
        return changes.map { entry ->
            if (entry.summary != null) return@map entry
            val updated = folderNode(entry) ?: return@map entry
            val existing = local[entry.revision.entityId]
            val previous = existing?.let(::folderNode)
            val copiedFrom = entry.revision.payloadJson?.let(::json)?.folderValue("copiedFromPath")
            when {
                existing == null && copiedFrom != null -> entry.copy(
                    summary = "Folder copied from $copiedFrom to ${TopicFolderTree.path(incomingFolders, updated.id)}"
                )
                previous != null && previous.parentId != updated.parentId -> entry.copy(
                    summary = "Folder moved from ${TopicFolderTree.path(previousFolders, previous.id)} to " +
                        TopicFolderTree.path(incomingFolders, updated.id)
                )
                else -> entry
            }
        }
    }

    private fun DeltaEntityRevision.hasEquivalentInlineTopicPayload(existing: DeltaEntityRevision?): Boolean {
        if (existing == null || operation != DeltaOperation.UPSERT || existing.operation != operation ||
            !kind.hasInlineTopicPayload || kind != existing.kind || relativePath != null || existing.relativePath != null
        ) return false
        return equivalentTopicPayload(verifiedPayload(), existing.verifiedPayload())
    }

    private fun DeltaEntityRevision.verifiedPayload(): String? = payloadJson?.takeIf {
        it.toByteArray(Charsets.UTF_8).size.toLong() == sizeBytes && DeltaContentHash.sha256(it) == sha256
    }

    fun stagedChanges(context: Context, backup: File, merge: Boolean): List<DeltaChangeJournal.Entry> {
        return ZipFile(backup).use { archive ->
            val journal = archive.getEntry(DeltaChangeJournal.FILE_NAME) ?: return@use emptyList()
            val entries = archive.getInputStream(journal).bufferedReader().use {
                DeltaChangeJournal.decodeCloudIndex(it.readText())
            }
            val local = DeltaChangeJournal.entries(context)
            val changes = incomingEntries(local, entries)
            if (!merge) changes else changesAcceptedByMerge(
                changes,
                TopicLibraryRepository.load(context),
                DeltaChangeJournal.cloudMovedGroupIds(local, entries)
            ) { DeltaCloudTransport.localFile(context, it) != null }
        }
    }

    internal fun changesAcceptedByMerge(
        changes: List<DeltaChangeJournal.Entry>,
        library: TopicLibrary,
        cloudMoves: Set<String> = emptySet(),
        hasLocalFile: (DeltaEntityRevision) -> Boolean
    ): List<DeltaChangeJournal.Entry> {
        val groups = library.groups.mapTo(hashSetOf()) { it.id }
        val items = library.items.mapTo(hashSetOf()) { it.id }
        val placements = library.placements.mapTo(hashSetOf()) { it.id }
        return changes.filter { entry ->
            val revision = entry.revision
            if (revision.operation != DeltaOperation.UPSERT) return@filter false
            val id = revision.entityId.substringAfter(':')
            when (revision.kind) {
                DeltaEntityKind.TOPIC_GROUP -> id !in groups || id in cloudMoves
                DeltaEntityKind.TOPIC_ITEM -> id !in items
                DeltaEntityKind.TOPIC_PLACEMENT -> id !in placements
                DeltaEntityKind.TOPIC_LEGEND -> id !in library.colorLegend
                else -> revision.relativePath != null && !hasLocalFile(revision)
            }
        }
    }

    fun rememberApplied(context: Context, changes: List<DeltaChangeJournal.Entry>) {
        if (changes.isEmpty()) return
        val summary = summarize(context, changes, includeNavigation = true)
        if (summary.isEmpty) return
        preferences(context).edit()
            .putString(LAST_APPLIED, encodeApplied(summary))
            .putBoolean(SHOW_LAST_APPLIED, true)
            .apply()
        mutableAppliedVersion.update { it + 1 }
    }

    fun lastApplied(context: Context): PendingChangeSummary? = preferences(context)
        .getString(LAST_APPLIED, null)?.let(::decodeApplied)

    fun visibleApplied(context: Context): PendingChangeSummary? =
        if (preferences(context).getBoolean(SHOW_LAST_APPLIED, false)) lastApplied(context) else null

    fun hideApplied(context: Context) {
        val prefs = preferences(context)
        if (!prefs.getBoolean(SHOW_LAST_APPLIED, false)) return
        prefs.edit().remove(SHOW_LAST_APPLIED).apply()
        mutableAppliedVersion.update { it + 1 }
    }

    private fun preferences(context: Context) = context.getSharedPreferences("rider_change_review", Context.MODE_PRIVATE)

    internal fun encodeApplied(summary: PendingChangeSummary): String {
        fun encodeRows(rows: List<PendingChangeRow>) = JSONArray(rows.map { row ->
            JSONObject().put("id", row.entityId).put("label", row.label).apply {
                when (val target = row.target) {
                    is PendingChangeTarget.Note -> put("note", target.audioFileName).put("area", target.area.name)
                    is PendingChangeTarget.TopicPoint -> put("point", target.placementId)
                    null -> Unit
                }
            }
        })
        return JSONObject().put("notes", encodeRows(summary.noteRows)).put("topics", encodeRows(summary.topicRows)).toString()
    }

    internal fun decodeApplied(text: String): PendingChangeSummary? {
        val value = json(text) ?: return null
        fun entries(key: String) = value.optJSONArray(key)?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                when (val entry = array.opt(index)) {
                    is String -> PendingChangeRow("last-applied:$key:$index", entry)
                    is JSONObject -> {
                        val note = entry.optString("note").takeIf(String::isNotBlank)
                        val point = entry.optString("point").takeIf(String::isNotBlank)
                        val area = PendingChangeTarget.NoteArea.entries.firstOrNull { it.name == entry.optString("area") }
                        val target = when {
                            note != null && area != null -> PendingChangeTarget.Note(note, area)
                            point != null -> PendingChangeTarget.TopicPoint(point)
                            else -> null
                        }
                        PendingChangeRow(entry.optString("id"), entry.optString("label"), target)
                    }
                    else -> null
                }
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
                    val copiedFrom = json?.folderValue("copiedFromPath")
                    val label = entry.summary ?: when (revision.operation) {
                        DeltaOperation.DELETE -> "Folder deleted: ${id.take(8)}"
                        DeltaOperation.UPSERT -> if (revision.parentRevisionId == null) {
                            if (copiedFrom != null) "Folder copied: $copiedFrom → ${name ?: "Untitled"}"
                            else "Folder added: ${name ?: "Untitled"}"
                        } else {
                            "Folder updated: ${name ?: "Untitled"}"
                        }
                    }
                    addTopic(
                        if (isFolderTransfer(label)) {
                            "$label\nIncludes subfolders, points, and attachment links."
                        } else label
                    )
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
        val (folderTransfers, otherTopics) = topicChanges.values.partition {
            it.entityId.startsWith("topic-group:") && isFolderTransfer(it.label)
        }
        return PendingChangeSummary(noteChanges.values.toList(), folderTransfers + otherTopics)
    }

    private fun isFolderTransfer(label: String): Boolean =
        label.startsWith("Folder moved") || label.startsWith("Folder copied")

    private fun json(value: String): JSONObject? = runCatching { JSONObject(value) }.getOrNull()

    private fun folderNode(entry: DeltaChangeJournal.Entry): TopicFolderNode? {
        val revision = entry.revision
        if (revision.kind != DeltaEntityKind.TOPIC_GROUP || revision.operation != DeltaOperation.UPSERT) return null
        val payload = revision.payloadJson?.let(::json) ?: return null
        val id = payload.folderValue("id") ?: return null
        val name = payload.folderValue("name") ?: return null
        return TopicFolderNode(id, name, payload.folderValue("parentId"), payload.optInt("order"))
    }

    private fun JSONObject.folderValue(key: String): String? =
        optString(key).takeIf { !isNull(key) && it.isNotBlank() }

    private fun readableBase(base: String): String = base
        .replace('_', ' ')
        .replace(Regex("\\s+"), " ")
        .trim()
}
