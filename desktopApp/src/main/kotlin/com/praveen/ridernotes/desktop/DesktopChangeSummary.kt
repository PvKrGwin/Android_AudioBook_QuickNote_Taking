package com.praveen.ridernotes.desktop

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DesktopChangeSummary(
    val notes: List<String>,
    val topics: List<String>
) {
    val isEmpty: Boolean get() = notes.isEmpty() && topics.isEmpty()
}

/** Human-readable preview of local work waiting for Sync now. */
object DesktopChangeSummaryBuilder {
    fun build(base: BackupSnapshot?, current: BackupSnapshot?): DesktopChangeSummary {
        if (base == null || current == null) return DesktopChangeSummary(emptyList(), emptyList())
        val noteChanges = mutableListOf<String>()
        val topicChanges = mutableListOf<String>()

        val oldNotes = base.notes.associateBy(DesktopNote::id)
        val newNotes = current.notes.associateBy(DesktopNote::id)
        (newNotes.keys - oldNotes.keys).sorted().forEach { id ->
            newNotes[id]?.let { noteChanges += "Added ${note.label()}" }
        }
        (oldNotes.keys - newNotes.keys).sorted().forEach { id ->
            oldNotes[id]?.let { noteChanges += "Deleted ${it.label()}" }
        }
        (oldNotes.keys intersect newNotes.keys).sorted().forEach { id ->
            val old = oldNotes.getValue(id)
            val new = newNotes.getValue(id)
            if (old != new) noteChanges += "Updated ${new.label()}"
        }

        val oldGroups = base.groups.associateBy(DesktopTopicGroup::id)
        val newGroups = current.groups.associateBy(DesktopTopicGroup::id)
        (newGroups.keys - oldGroups.keys).sorted().forEach { id ->
            newGroups[id]?.let { topicChanges += "Folder added: ${it.name}" }
        }
        (oldGroups.keys - newGroups.keys).sorted().forEach { id ->
            oldGroups[id]?.let { topicChanges += "Folder deleted: ${it.name}" }
        }
        (oldGroups.keys intersect newGroups.keys).sorted().forEach { id ->
            val old = oldGroups.getValue(id)
            val new = newGroups.getValue(id)
            when {
                old.name != new.name -> topicChanges += "Folder renamed: ${old.name} → ${new.name}"
                old.parentId != new.parentId -> topicChanges += "Folder moved: ${new.name}"
            }
        }

        val oldItems = base.items.associateBy(DesktopTopicItem::id)
        val newItems = current.items.associateBy(DesktopTopicItem::id)
        (newItems.keys - oldItems.keys).sorted().forEach { id ->
            newItems[id]?.let { topicChanges += "Point added: ${it.displayName()}" }
        }
        (oldItems.keys - newItems.keys).sorted().forEach { id ->
            oldItems[id]?.let { topicChanges += "Point deleted: ${it.displayName()}" }
        }
        (oldItems.keys intersect newItems.keys).sorted().forEach { id ->
            val old = oldItems.getValue(id)
            val new = newItems.getValue(id)
            if (old != new) topicChanges += "Point updated: ${new.displayName()}"
        }

        val oldPlacements = base.placements.associateBy(DesktopTopicPlacement::id)
        val newPlacements = current.placements.associateBy(DesktopTopicPlacement::id)
        (oldPlacements.keys intersect newPlacements.keys).sorted().forEach { id ->
            val old = oldPlacements.getValue(id)
            val new = newPlacements.getValue(id)
            val itemName = newItems[new.itemId]?.displayName() ?: "Topic point"
            when {
                old.important != new.important -> topicChanges +=
                    if (new.important) "Starred: $itemName" else "Unstarred: $itemName"
                old.color != new.color -> topicChanges += "Highlight changed: $itemName → ${new.color}"
                old.groupId != new.groupId -> topicChanges += "Point moved: $itemName"
                old.order != new.order -> topicChanges += "Point reordered: $itemName"
            }
        }
        return DesktopChangeSummary(noteChanges.distinct(), topicChanges.distinct())
    }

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
