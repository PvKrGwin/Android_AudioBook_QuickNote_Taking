package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.topic.TopicFolderTree
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.io.File

sealed interface DesktopPendingChangeTarget {
    data class Note(val noteId: String, val area: NoteArea) : DesktopPendingChangeTarget
    data class TopicPoint(val placementId: String) : DesktopPendingChangeTarget

    enum class NoteArea { NOTE, TYPED_TEXT, TRANSCRIPT }
}

data class DesktopPendingChangeRow(
    val entityId: String,
    val label: String,
    val target: DesktopPendingChangeTarget? = null
)

data class DesktopChangeSummary(
    val noteRows: List<DesktopPendingChangeRow>,
    val topicRows: List<DesktopPendingChangeRow>
) {
    val notes: List<String> get() = noteRows.map(DesktopPendingChangeRow::label).distinct()
    val topics: List<String> get() = topicRows.map(DesktopPendingChangeRow::label).distinct()
    val isEmpty: Boolean get() = noteRows.isEmpty() && topicRows.isEmpty()
}

/** Human-readable preview of local work waiting for Sync now. */
object DesktopChangeSummaryBuilder {
    fun build(
        base: BackupSnapshot?,
        current: BackupSnapshot?,
        includeNavigation: Boolean = false
    ): DesktopChangeSummary {
        if (base == null || current == null) return DesktopChangeSummary(emptyList(), emptyList())
        val noteChanges = mutableListOf<DesktopPendingChangeRow>()
        val topicChanges = mutableListOf<DesktopPendingChangeRow>()
        val folderTransfers = mutableListOf<DesktopPendingChangeRow>()

        val oldGroups = base.groups.associateBy(DesktopTopicGroup::id)
        val newGroups = current.groups.associateBy(DesktopTopicGroup::id)
        val oldItems = base.items.associateBy(DesktopTopicItem::id)
        val newItems = current.items.associateBy(DesktopTopicItem::id)
        val oldPlacements = base.placements.associateBy(DesktopTopicPlacement::id)
        val newPlacements = current.placements.associateBy(DesktopTopicPlacement::id)
        val livePlacements = if (includeNavigation) {
            current.placements.filter { it.groupId in newGroups && it.itemId in newItems }
        } else emptyList()
        val livePlacementIds = livePlacements.mapTo(hashSetOf()) { it.id }
        val placementByItem = livePlacements.distinctBy { it.itemId }.associateBy { it.itemId }
        val placementByRecording = livePlacements.mapNotNull { placement ->
            newItems[placement.itemId]?.takeIf { it.type == "RECORDING" }?.target?.let {
                File(it).nameWithoutExtension to placement.id
            }
        }.distinctBy { it.first }.toMap()
        fun noteTarget(note: DesktopNote, area: DesktopPendingChangeTarget.NoteArea): DesktopPendingChangeTarget? = when {
            !includeNavigation -> null
            note.topicOnly -> placementByRecording[note.id]?.let { DesktopPendingChangeTarget.TopicPoint(it) }
            else -> DesktopPendingChangeTarget.Note(note.id, area)
        }
        fun itemTarget(itemId: String): DesktopPendingChangeTarget.TopicPoint? =
            placementByItem[itemId]?.let { DesktopPendingChangeTarget.TopicPoint(it.id) }
        fun addNote(id: String, label: String, target: DesktopPendingChangeTarget? = null) {
            noteChanges += DesktopPendingChangeRow("note:$id", label, target)
        }
        fun addTopic(id: String, label: String, target: DesktopPendingChangeTarget.TopicPoint? = null) {
            topicChanges += DesktopPendingChangeRow(id, label, target)
        }

        val oldNotes = base.notes.associateBy(DesktopNote::id)
        val newNotes = current.notes.associateBy(DesktopNote::id)
        (newNotes.keys - oldNotes.keys).sorted().forEach { id ->
            val note = newNotes.getValue(id)
            val area = if (note.textOnly) DesktopPendingChangeTarget.NoteArea.TYPED_TEXT
                else DesktopPendingChangeTarget.NoteArea.NOTE
            addNote(id, "Added ${note.label()}${note.typedNote?.let { "\n$it" }.orEmpty()}", noteTarget(note, area))
        }
        (oldNotes.keys - newNotes.keys).sorted().forEach { id ->
            addNote(id, "Deleted ${oldNotes.getValue(id).label()}")
        }
        (oldNotes.keys intersect newNotes.keys).sorted().forEach { id ->
            val old = oldNotes.getValue(id)
            val new = newNotes.getValue(id)
            val changedTranscript = old.transcript != new.transcript
            val changedTranscriptSegments = includeNavigation && old.transcriptSegments != new.transcriptSegments
            val removedFromNotes = !old.topicOnly && new.topicOnly
            val details = listOfNotNull(
                "Recording kept in Topics".takeIf { removedFromNotes },
                changed("Title", old.title, new.title), changed("Source", old.sourceApp, new.sourceApp),
                changed("Author", old.author, new.author), changed("Module", old.module, new.module),
                changed("Chapter", old.chapter, new.chapter), changed("Source link", old.sourceUrl, new.sourceUrl),
                changed("Media position (ms)", old.playbackPositionMs, new.playbackPositionMs),
                changed("Note text", old.typedNote, new.typedNote), changed("Transcript", old.transcript, new.transcript),
                "Transcript segments updated".takeIf { !changedTranscript && changedTranscriptSegments },
                changed("Transcription status", old.transcriptionStatus, new.transcriptionStatus),
                changed("Audio file", old.audioFile?.name, new.audioFile?.name)
            )
            if (details.isNotEmpty()) {
                val area = when {
                    new.textOnly && old.typedNote != new.typedNote -> DesktopPendingChangeTarget.NoteArea.TYPED_TEXT
                    changedTranscript || changedTranscriptSegments -> DesktopPendingChangeTarget.NoteArea.TRANSCRIPT
                    else -> DesktopPendingChangeTarget.NoteArea.NOTE
                }
                val action = if (removedFromNotes) "Removed from Notes" else "Updated"
                addNote(id, "$action ${new.label()}\n${details.joinToString("\n")}", noteTarget(new, area))
            }
        }

        val oldFolderNodes = base.groups.folderNodes()
        val newFolderNodes = current.groups.folderNodes()
        (newGroups.keys - oldGroups.keys).sorted().forEach { id ->
            val new = newGroups.getValue(id)
            val source = new.copiedFromPath
            if (source == null) {
                addTopic("topic-group:$id", "Folder added: ${new.name}")
            } else {
                folderTransfers += DesktopPendingChangeRow(
                    "topic-group:$id",
                    "Folder copied: $source → ${TopicFolderTree.path(newFolderNodes, id)}" +
                        "\nIncludes subfolders, points, and attachment links."
                )
            }
        }
        (oldGroups.keys - newGroups.keys).sorted().forEach { id ->
            addTopic("topic-group:$id", "Folder deleted: ${oldGroups.getValue(id).name}")
        }
        (oldGroups.keys intersect newGroups.keys).sorted().forEach { id ->
            val old = oldGroups.getValue(id)
            val new = newGroups.getValue(id)
            when {
                old.parentId != new.parentId -> folderTransfers += DesktopPendingChangeRow(
                    "topic-group:$id",
                    "Folder moved: ${TopicFolderTree.path(oldFolderNodes, id)} → ${TopicFolderTree.path(newFolderNodes, id)}" +
                        "\nIncludes subfolders, points, and attachment links."
                )
                old.name != new.name -> addTopic("topic-group:$id", "Folder renamed: ${old.name} → ${new.name}")
            }
        }

        (newItems.keys - oldItems.keys).sorted().forEach { id ->
            addTopic("topic-item:$id", "Point added: ${newItems.getValue(id).displayName()}", itemTarget(id))
        }
        (oldItems.keys - newItems.keys).sorted().forEach { id ->
            addTopic("topic-item:$id", "Point deleted: ${oldItems.getValue(id).displayName()}")
        }
        (oldItems.keys intersect newItems.keys).sorted().forEach { id ->
            val old = oldItems.getValue(id)
            val new = newItems.getValue(id)
            if (old != new) {
                val detail = listOfNotNull(
                    changed("Title", old.title, new.title), changed("Text", old.text, new.text),
                    changed("Target", old.target, new.target), changed("Notes", old.additionalNotes, new.additionalNotes)
                ).joinToString("\n")
                addTopic(
                    "topic-item:$id",
                    "Point updated: ${new.displayName()}${if (detail.isBlank()) "" else "\n$detail"}",
                    itemTarget(id)
                )
            }
        }

        fun placementTarget(id: String): DesktopPendingChangeTarget.TopicPoint? =
            id.takeIf { it in livePlacementIds }?.let { DesktopPendingChangeTarget.TopicPoint(it) }
        (newPlacements.keys - oldPlacements.keys).forEach { id ->
            val placement = newPlacements.getValue(id)
            if (placement.itemId in oldItems) addTopic(
                "topic-placement:$id",
                "Point linked: ${newItems[placement.itemId]?.displayName()} → ${newGroups[placement.groupId]?.name}",
                placementTarget(id)
            )
        }
        (oldPlacements.keys - newPlacements.keys).forEach { id ->
            val placement = oldPlacements.getValue(id)
            if (placement.itemId in newItems) addTopic(
                "topic-placement:$id",
                "Point unlinked: ${oldItems[placement.itemId]?.displayName()} ← ${oldGroups[placement.groupId]?.name}"
            )
        }
        // The serialized order is a tie-breaker, not the number displayed in a folder.
        fun numbers(snapshot: BackupSnapshot) = buildMap<String, Int> {
            snapshot.placementsByLatestEdit().groupBy { it.groupId }.values.forEach { siblings ->
                siblings.forEachIndexed { index, point -> put(point.id, index + 1) }
            }
        }
        val oldNumbers by lazy { numbers(base) }
        val newNumbers by lazy { numbers(current) }
        (oldPlacements.keys intersect newPlacements.keys).sorted().forEach { id ->
            val old = oldPlacements.getValue(id)
            val new = newPlacements.getValue(id)
            val itemName = newItems[new.itemId]?.displayName() ?: "Topic point"
            val target = placementTarget(id)
            if (old.important != new.important) addTopic(
                "topic-placement:$id:star", if (new.important) "Starred: $itemName" else "Unstarred: $itemName", target
            )
            if (old.color != new.color) addTopic(
                "topic-placement:$id:color", "Highlight changed: $itemName · ${old.color} → ${new.color}", target
            )
            if (old.groupId != new.groupId) addTopic(
                "topic-placement:$id:move",
                "Point moved: $itemName · ${oldGroups[old.groupId]?.name} → ${newGroups[new.groupId]?.name}", target
            )
            if ((old.order != new.order || old.position != new.position) && oldNumbers[id] != newNumbers[id]) {
                addTopic("topic-placement:$id:order",
                    "Point reordered: $itemName · ${oldNumbers[id]} → ${newNumbers[id]}", target)
            }
        }
        return DesktopChangeSummary(noteChanges, folderTransfers + topicChanges)
    }

    private fun changed(label: String, from: Any?, to: Any?): String? =
        if (from == to) null else "$label\nBefore: ${from ?: "—"}\nAfter: ${to ?: "—"}"

    private fun DesktopNote.label(): String {
        val whenRecorded = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
            .format(Date(recordedAtEpochMs))
        return "$sourceApp · $title · $whenRecorded"
    }

    private fun DesktopTopicItem.displayName(): String =
        title.takeIf(String::isNotBlank)
            ?: text?.take(60)?.takeIf(String::isNotBlank)
            ?: type.lowercase().replaceFirstChar(Char::uppercase)
}
