package com.praveen.ridernotes.desktop

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

data class DesktopChangeSummary(
    val notes: List<String>,
    val topics: List<String>
) {
    val isEmpty: Boolean get() = notes.isEmpty() && topics.isEmpty()
}

/** Human-readable preview of local work waiting for Sync now. */
object DesktopChangeSummaryBuilder {
    private val lastAppliedFile = File(System.getProperty("user.home"), "RiderNotesPC/last-applied-changes.json")

    fun rememberApplied(summary: DesktopChangeSummary) {
        runCatching {
            lastAppliedFile.parentFile.mkdirs()
            lastAppliedFile.writeText(JSONObject().put("notes", JSONArray(summary.notes))
                .put("topics", JSONArray(summary.topics)).toString())
        }
    }

    fun lastApplied(): DesktopChangeSummary? = runCatching {
        val json = JSONObject(lastAppliedFile.readText())
        fun entries(key: String) = json.getJSONArray(key).let { array -> (0 until array.length()).map(array::getString) }
        DesktopChangeSummary(entries("notes"), entries("topics"))
    }.getOrNull()
    fun build(base: BackupSnapshot?, current: BackupSnapshot?): DesktopChangeSummary {
        if (base == null || current == null) return DesktopChangeSummary(emptyList(), emptyList())
        val noteChanges = mutableListOf<String>()
        val topicChanges = mutableListOf<String>()

        val oldNotes = base.notes.associateBy(DesktopNote::id)
        val newNotes = current.notes.associateBy(DesktopNote::id)
        (newNotes.keys - oldNotes.keys).sorted().forEach { id ->
            newNotes[id]?.let { noteChanges += "Added ${it.label()}${it.typedNote?.let { text -> "\n$text" }.orEmpty()}" }
        }
        (oldNotes.keys - newNotes.keys).sorted().forEach { id ->
            oldNotes[id]?.let { noteChanges += "Deleted ${it.label()}" }
        }
        (oldNotes.keys intersect newNotes.keys).sorted().forEach { id ->
            val old = oldNotes.getValue(id)
            val new = newNotes.getValue(id)
            val details = listOfNotNull(
                changed("Title", old.title, new.title), changed("Source", old.sourceApp, new.sourceApp),
                changed("Author", old.author, new.author), changed("Module", old.module, new.module),
                changed("Chapter", old.chapter, new.chapter), changed("Source link", old.sourceUrl, new.sourceUrl),
                changed("Media position (ms)", old.playbackPositionMs, new.playbackPositionMs),
                changed("Note text", old.typedNote, new.typedNote), changed("Transcript", old.transcript, new.transcript),
                changed("Transcription status", old.transcriptionStatus, new.transcriptionStatus),
                changed("Audio file", old.audioFile?.name, new.audioFile?.name)
            )
            if (details.isNotEmpty()) noteChanges += "Updated ${new.label()}\n${details.joinToString("\n")}"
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
            if (old != new) {
                val detail = listOfNotNull(
                    changed("Title", old.title, new.title), changed("Text", old.text, new.text),
                    changed("Target", old.target, new.target), changed("Notes", old.additionalNotes, new.additionalNotes)
                ).joinToString("\n")
                topicChanges += "Point updated: ${new.displayName()}${if (detail.isBlank()) "" else "\n$detail"}"
            }
        }

        val oldPlacements = base.placements.associateBy(DesktopTopicPlacement::id)
        val newPlacements = current.placements.associateBy(DesktopTopicPlacement::id)
        (newPlacements.keys - oldPlacements.keys).forEach { id ->
            val placement = newPlacements.getValue(id)
            if (placement.itemId in oldItems) topicChanges +=
                "Point linked: ${newItems[placement.itemId]?.displayName()} → ${newGroups[placement.groupId]?.name}"
        }
        (oldPlacements.keys - newPlacements.keys).forEach { id ->
            val placement = oldPlacements.getValue(id)
            if (placement.itemId in newItems) topicChanges +=
                "Point unlinked: ${oldItems[placement.itemId]?.displayName()} ← ${oldGroups[placement.groupId]?.name}"
        }
        (oldPlacements.keys intersect newPlacements.keys).sorted().forEach { id ->
            val old = oldPlacements.getValue(id)
            val new = newPlacements.getValue(id)
            val itemName = newItems[new.itemId]?.displayName() ?: "Topic point"
            if (old.important != new.important) topicChanges +=
                if (new.important) "Starred: $itemName" else "Unstarred: $itemName"
            if (old.color != new.color) topicChanges += "Highlight changed: $itemName · ${old.color} → ${new.color}"
            if (old.groupId != new.groupId) topicChanges +=
                "Point moved: $itemName · ${oldGroups[old.groupId]?.name} → ${newGroups[new.groupId]?.name}"
            if (old.order != new.order) topicChanges += "Point reordered: $itemName · ${old.order + 1} → ${new.order + 1}"
        }
        return DesktopChangeSummary(noteChanges.distinct(), topicChanges.distinct())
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
