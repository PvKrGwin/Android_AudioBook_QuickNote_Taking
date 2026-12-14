package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.topic.TopicFolderTree

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class CapturedMedia(
    val sourceApp: String,
    val sourcePackage: String?,
    val title: String,
    val author: String?,
    val playbackPositionMs: Long?,
    val module: String? = null,
    val chapter: String? = null,
    val sourceUrl: String? = null,
    val pausedSessionTitle: String? = null
)

internal enum class TopicFolderTransferMode { MOVE, COPY }

object BackupEditor {
    fun deleteNotes(snapshot: BackupSnapshot, noteIds: Set<String>): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        val existingIds = snapshot.notes.mapTo(mutableSetOf()) { it.id }
        val targets = noteIds.intersect(existingIds)
        if (targets.isEmpty()) return snapshot
        val placedIds = snapshot.placements.mapTo(hashSetOf()) { it.itemId }
        val retainedRecordingIds = snapshot.items.asSequence()
            .filter { it.type == "RECORDING" && it.id in placedIds }
            .mapNotNull { it.target?.let { path -> File(path).nameWithoutExtension } }
            .filter { it in targets }
            .toSet()
        prepareDeletion(snapshot)
        if (retainedRecordingIds.isNotEmpty()) {
            snapshot.extractedRoot.walkTopDown()
                .filter { it.isFile && it.extension.equals("json", true) && it.nameWithoutExtension in retainedRecordingIds }
                .toList()
                .forEach { metadata ->
                    val json = JSONObject(metadata.readText())
                    if (!json.has("recordedAtEpochMs") && !json.has("sourceApp")) return@forEach
                    val data = json.put("topicOnly", true).toString(2).toByteArray(Charsets.UTF_8)
                    DeviceStorage.writeAtomically(metadata, data.size.toLong(), keepReserve = false) { it.write(data) }
                }
        }
        deleteRecordingFiles(snapshot, targets - retainedRecordingIds)
        return BackupImporter.reload(snapshot)
    }

    fun addTypedMediaNote(
        snapshot: BackupSnapshot,
        media: CapturedMedia,
        noteText: String
    ): BackupSnapshot = addMediaNote(snapshot, media, noteText, null)

    fun addRecordedMediaNote(
        snapshot: BackupSnapshot,
        media: CapturedMedia,
        audio: File,
        noteText: String
    ): BackupSnapshot {
        require(audio.isFile && audio.extension.equals("wav", true) && audio.length() > 44L) {
            "The microphone did not produce a usable recording."
        }
        return addMediaNote(snapshot, media, noteText, audio)
    }

    private fun addMediaNote(
        snapshot: BackupSnapshot,
        media: CapturedMedia,
        noteText: String,
        audio: File?
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        require(audio != null || noteText.isNotBlank()) { "The note is empty" }
        DesktopUndoStore.capture(snapshot)
        val inheritedUrl = DesktopYouTubeLinks.canonicalUrl(media.sourceApp, media.sourceUrl)
            ?: snapshot.notes.asSequence()
                .filter { DesktopYouTubeLinks.sameIdentity(it, media) }
                .mapNotNull { DesktopYouTubeLinks.canonicalUrl(it.sourceApp, it.sourceUrl) }
                .firstOrNull()
        val recordedAt = System.currentTimeMillis()
        val prefix = if (audio == null) "RiderTextNote" else "RiderPCRecording"
        val base = "${prefix}_${recordedAt}_${UUID.randomUUID().toString().take(8)}"
        val recordings = File(snapshot.extractedRoot, "recordings").apply { mkdirs() }
        val metadata = JSONObject()
            .put("metadataVersion", 5)
            .put("recordedAtEpochMs", recordedAt)
            .put("type", if (audio == null) "MEDIA_LINKED_TEXT" else "MEDIA_LINKED")
            .put("noteKind", if (audio == null) "TEXT" else "AUDIO")
            .put("textOnly", audio == null)
            .put("topicOnly", false)
            .put("title", media.title.ifBlank { "Typed media note" })
            .put("sourcePackage", media.sourcePackage ?: JSONObject.NULL)
            .put("sourceApp", media.sourceApp.ifBlank { "Windows media" })
            .put("module", media.module ?: JSONObject.NULL)
            .put("subtitleOrChapter", media.chapter ?: JSONObject.NULL)
            .put("author", media.author ?: JSONObject.NULL)
            .put("playbackPositionMs", media.playbackPositionMs ?: JSONObject.NULL)
            .put("sourceUrl", inheritedUrl ?: media.sourceUrl ?: JSONObject.NULL)
            .put("transcriptionStatus", if (audio == null) "NOT_REQUESTED" else "PENDING")
            .put("typedNote", noteText.trim())
            .put("originDeviceId", DesktopDeviceIdentity.id())
            .put("originDeviceName", DesktopDeviceIdentity.name())
            .put("originDeviceType", "WINDOWS_PC")
        val metadataFile = File(recordings, "$base.json")
        val audioFile = File(recordings, if (audio == null) "$base.m4a" else "$base.wav")
        val textFile = File(recordings, "$base.txt")
        try {
            // Text-only markers retain compatibility with earlier versions of Rider Notes.
            if (audio == null) audioFile.writeBytes(byteArrayOf()) else DeviceStorage.copy(audio, audioFile)
            if (audio == null) textFile.writeText(
                buildString {
                    appendLine("TITLE: ${media.title}")
                    appendLine("SOURCE: ${media.sourceApp}")
                    media.module?.let { appendLine("MODULE: $it") }
                    media.chapter?.let { appendLine("CHAPTER / EPISODE: $it") }
                    media.author?.let { appendLine("AUTHOR / CHANNEL: $it") }
                    media.playbackPositionMs?.let { appendLine("MEDIA POSITION MS: $it") }
                    appendLine()
                    appendLine("NOTE")
                    appendLine(noteText.trim())
                }
            )
            metadataFile.writeText(metadata.toString(2))
        } catch (error: Exception) {
            listOf(metadataFile, audioFile, textFile).forEach(File::delete)
            throw error
        }
        val reloaded = BackupImporter.reload(snapshot)
        check(reloaded.notes.any { it.id == base }) { "The saved note could not be opened." }
        return inheritedUrl?.let { applyYouTubeLinkToMatchingNotes(reloaded, media, it) }
            ?: reloaded
    }

    /**
     * Backfill a verified YouTube/YouTube Music URL across notes representing
     * the same service, title and channel. Playback positions remain per-note.
     */
    internal fun applyYouTubeLinkToMatchingNotes(
        snapshot: BackupSnapshot,
        media: CapturedMedia,
        sourceUrl: String
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        val canonical = DesktopYouTubeLinks.canonicalUrl(media.sourceApp, sourceUrl)
            ?: return snapshot
        val matchingIds = snapshot.notes.asSequence()
            .filter { DesktopYouTubeLinks.sameIdentity(it, media) }
            .mapTo(mutableSetOf()) { it.id }
        if (matchingIds.isEmpty()) return snapshot

        var changed = false
        snapshot.extractedRoot.walkTopDown()
            .filter { it.isFile && it.extension.equals("json", ignoreCase = true) }
            .filter { it.nameWithoutExtension in matchingIds }
            .forEach { metadataFile ->
                runCatching {
                    val json = JSONObject(metadataFile.readText())
                    if (json.optString("sourceUrl") != canonical) {
                        json.put("sourceUrl", canonical)
                        metadataFile.writeText(json.toString(2))
                        changed = true
                    }
                }
            }
        return if (changed) BackupImporter.reload(snapshot) else snapshot
    }

    fun createGroup(snapshot: BackupSnapshot, name: String, parentId: String?): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        val trimmedName = name.trim()
        require(trimmedName.isNotBlank()) { "Folder name is empty" }
        require(isGroupNameAvailable(snapshot, trimmedName, parentId)) {
            "A folder with this name already exists here"
        }
        DesktopUndoStore.capture(snapshot)
        val siblings = snapshot.groups.filter { it.parentId == parentId }
        val updated = snapshot.groups + DesktopTopicGroup(
            id = id(),
            name = trimmedName,
            parentId = parentId,
            order = siblings.size
        )
        return saveLibrary(snapshot, groups = updated)
    }

    fun renameGroup(snapshot: BackupSnapshot, groupId: String, name: String): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        val trimmedName = name.trim()
        require(trimmedName.isNotBlank()) { "Folder name is empty" }
        val existing = snapshot.groups.firstOrNull { it.id == groupId } ?: return snapshot
        require(isGroupNameAvailable(snapshot, trimmedName, existing.parentId, groupId)) {
            "A folder with this name already exists here"
        }
        DesktopUndoStore.capture(snapshot)
        return saveLibrary(
            snapshot,
            groups = snapshot.groups.map { group ->
                if (group.id == groupId) group.copy(name = trimmedName) else group
            }
        )
    }

    internal fun folderTransferProblem(
        snapshot: BackupSnapshot,
        groupId: String,
        destinationId: String?,
        mode: TopicFolderTransferMode
    ): String? = TopicFolderTree.destinationError(
        snapshot.groups.folderNodes(), groupId, destinationId, copy = mode == TopicFolderTransferMode.COPY
    )

    internal fun transferGroup(
        snapshot: BackupSnapshot,
        groupId: String,
        destinationId: String?,
        mode: TopicFolderTransferMode
    ): Pair<BackupSnapshot, String?> {
        DesktopWriteGate.allow(snapshot) ?: return snapshot to null
        val transfer = TopicFolderTree.transfer(
            snapshot.groups.folderNodes(),
            groupId,
            destinationId,
            copy = mode == TopicFolderTransferMode.COPY,
            newId = ::id
        )
        val originalGroups = snapshot.groups.associateBy { it.id }
        val groups = transfer.folders.map { folder ->
            DesktopTopicGroup(
                folder.id, folder.name, folder.parentId, folder.order,
                copiedFromPath = if (mode == TopicFolderTransferMode.COPY && folder.id == transfer.resultFolderId) {
                    transfer.sourcePath
                } else {
                    originalGroups[folder.id]?.copiedFromPath
                }
            )
        }
        val copiedPlacements = snapshot.placements.filter { it.groupId in transfer.copiedFolderIds }
        val copiedItemIds = copiedPlacements.mapTo(hashSetOf()) { it.itemId }
        val copiedAt = now()
        val copiedItems = snapshot.items
            .filter { it.id in copiedItemIds && (it.type == "TEXT" || it.type == "LINK") }
            .associate { it.id to it.copy(id = id(), updatedAt = maxOf(copiedAt, it.updatedAt, it.createdAt)) }
        val placements = snapshot.placements + copiedPlacements.map { placement ->
            placement.copy(
                id = id(),
                groupId = transfer.copiedFolderIds.getValue(placement.groupId),
                itemId = copiedItems[placement.itemId]?.id ?: placement.itemId,
                updatedAt = maxOf(copiedAt, placement.updatedAt)
            )
        }
        DesktopUndoStore.capture(snapshot)
        val updated = saveLibrary(snapshot, groups, snapshot.items + copiedItems.values, placements)
        return updated to transfer.resultFolderId
    }

    fun isGroupNameAvailable(
        snapshot: BackupSnapshot,
        name: String,
        parentId: String?,
        excludingGroupId: String? = null
    ): Boolean {
        val normalized = name.trim()
        if (normalized.isBlank()) return false
        return snapshot.groups.none { group ->
            group.id != excludingGroupId &&
                group.parentId == parentId &&
                group.name.trim().equals(normalized, ignoreCase = true)
        }
    }

    fun deleteGroup(snapshot: BackupSnapshot, groupId: String): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        prepareDeletion(snapshot)
        val ids = mutableSetOf(groupId)
        do {
            val before = ids.size
            snapshot.groups.filter { it.parentId in ids }.forEach { ids += it.id }
        } while (ids.size != before)
        val placements = snapshot.placements.filterNot { it.groupId in ids }
        val usedItemIds = placements.mapTo(mutableSetOf()) { it.itemId }
        deleteOrphanFiles(snapshot, usedItemIds)
        return saveLibrary(
            snapshot,
            groups = snapshot.groups.filterNot { it.id in ids },
            items = snapshot.items.filter { it.id in usedItemIds },
            placements = placements
        )
    }

    fun addTextPoint(
        snapshot: BackupSnapshot,
        groupId: String,
        title: String,
        text: String,
        richText: String? = null
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        DesktopUndoStore.capture(snapshot)
        return addPoint(
            snapshot,
            groupId,
            DesktopTopicItem(
                id(), "TEXT", title.ifBlank { "Text note" }, text, null, now(),
                richText = richText
            )
        )
    }

    fun addLinkPoint(
        snapshot: BackupSnapshot,
        groupId: String,
        title: String,
        url: String,
        notes: String? = null
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        DesktopUndoStore.capture(snapshot)
        return addPoint(
            snapshot,
            groupId,
            DesktopTopicItem(
                id(), "LINK", title.ifBlank { url }, null, url, now(),
                notes?.trim()?.takeIf { it.isNotBlank() }
            )
        )
    }

    fun addAttachment(
        snapshot: BackupSnapshot,
        groupId: String,
        source: File,
        notes: String? = null
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        require(source.isFile) { "Attachment was not found" }
        DeviceStorage.requireSpace(snapshot.libraryRoot, source.length())
        DesktopUndoStore.capture(snapshot)
        val itemId = id()
        val safeName = source.name.replace(Regex("[^A-Za-z0-9._ -]"), "_")
        val relative = "assets/${itemId}_$safeName"
        val target = File(snapshot.libraryRoot, relative).apply { parentFile?.mkdirs() }
        DeviceStorage.copy(source, target)
        return try {
            addPoint(
                snapshot,
                groupId,
                DesktopTopicItem(
                    itemId, "ATTACHMENT", source.name, null, relative, now(),
                    notes?.trim()?.takeIf { it.isNotBlank() }
                )
            )
        } catch (error: Exception) {
            if (BackupImporter.reload(snapshot).items.none { it.target == relative }) target.delete()
            throw error
        }
    }

    fun addRecordingPoint(
        snapshot: BackupSnapshot,
        groupId: String,
        note: DesktopNote
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        DesktopUndoStore.capture(snapshot)
        val audioName = note.audioFile?.name ?: "${note.id}.m4a".also { name ->
            File(snapshot.extractedRoot, "recordings/$name").apply {
                parentFile?.mkdirs()
                if (!exists()) writeBytes(byteArrayOf())
            }
        }
        return addPoint(
            snapshot,
            groupId,
            DesktopTopicItem(id(), "RECORDING", note.title, null, audioName, now())
        )
    }

    fun removePlacement(snapshot: BackupSnapshot, placementId: String): BackupSnapshot {
        return removePlacements(snapshot, setOf(placementId))
    }

    fun linkPlacementToGroup(
        snapshot: BackupSnapshot,
        placementId: String,
        targetGroupId: String
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        val source = snapshot.placements.firstOrNull { it.id == placementId } ?: return snapshot
        require(snapshot.groups.any { it.id == targetGroupId }) { "Topic folder no longer exists" }
        if (snapshot.placements.any { it.itemId == source.itemId && it.groupId == targetGroupId }) {
            return snapshot
        }
        DesktopUndoStore.capture(snapshot)
        val linked = DesktopTopicPlacement(
            id = id(),
            groupId = targetGroupId,
            itemId = source.itemId,
            order = snapshot.placements.count { it.groupId == targetGroupId },
            important = source.important,
            color = source.color,
            updatedAt = maxOf(now(), source.updatedAt)
        )
        return saveLibrary(snapshot, placements = snapshot.placements + linked)
    }

    fun removePlacements(snapshot: BackupSnapshot, placementIds: Set<String>): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        val existingIds = snapshot.placements.mapTo(mutableSetOf()) { it.id }
        val targets = placementIds.intersect(existingIds)
        if (targets.isEmpty()) return snapshot
        prepareDeletion(snapshot)
        val placements = snapshot.placements.filterNot { it.id in targets }
        val usedIds = placements.mapTo(mutableSetOf()) { it.itemId }
        deleteOrphanFiles(snapshot, usedIds)
        return saveLibrary(
            snapshot,
            items = snapshot.items.filter { it.id in usedIds },
            placements = normalizePlacements(placements)
        )
    }

    fun movePlacement(snapshot: BackupSnapshot, placementId: String, delta: Int): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        val selected = snapshot.placements.firstOrNull { it.id == placementId } ?: return snapshot
        val siblings = snapshot.placements.filter { it.groupId == selected.groupId }
            .sortedBy { it.order }
            .toMutableList()
        val from = siblings.indexOfFirst { it.id == placementId }
        val to = (from + delta).coerceIn(0, siblings.lastIndex)
        if (from < 0 || from == to) return snapshot
        DesktopUndoStore.capture(snapshot)
        siblings.add(to, siblings.removeAt(from))
        val editedAt = now()
        val updated = snapshot.placements.filterNot { it.groupId == selected.groupId } +
            siblings.mapIndexed { index, value -> value.copy(
                order = index,
                updatedAt = if (value.id == selected.id) maxOf(editedAt, value.updatedAt) else value.updatedAt
            ) }
        return saveLibrary(snapshot, placements = updated)
    }

    fun updatePlacement(
        snapshot: BackupSnapshot,
        placementId: String,
        important: Boolean? = null,
        color: String? = null
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        return updatePlacements(snapshot, setOf(placementId), important, color)
    }

    fun updatePlacements(
        snapshot: BackupSnapshot,
        placementIds: Set<String>,
        important: Boolean? = null,
        color: String? = null
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        val targets = snapshot.placements.asSequence().filter { placement ->
            placement.id in placementIds &&
                (important != null && important != placement.important || color != null && color != placement.color)
        }.mapTo(mutableSetOf()) { it.id }
        if (targets.isEmpty()) return snapshot
        DesktopUndoStore.capture(snapshot)
        val editedAt = now()
        return saveLibrary(
            snapshot,
            placements = snapshot.placements.map { placement ->
                if (placement.id in targets) placement.copy(
                    important = important ?: placement.important,
                    color = color ?: placement.color,
                    updatedAt = maxOf(editedAt, placement.updatedAt)
                ) else placement
            }
        )
    }

    fun updateLegend(snapshot: BackupSnapshot, color: String, meaning: String): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        DesktopUndoStore.capture(snapshot)
        val legend = snapshot.colorLegend.toMutableMap()
        if (meaning.isBlank()) legend.remove(color) else legend[color] = meaning.trim()
        return saveLibrary(snapshot, legend = legend)
    }

    fun updateAdditionalNotes(
        snapshot: BackupSnapshot,
        itemId: String,
        notes: String
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        val previous = snapshot.items.firstOrNull { it.id == itemId } ?: return snapshot
        val normalized = notes.trim().takeIf(String::isNotBlank)
        val changed = previous.copy(
            text = if (previous.type == "TEXT") previous.text else null,
            additionalNotes = normalized
        )
        if (changed == previous) return snapshot
        DesktopUndoStore.capture(snapshot)
        val edited = changed.copy(updatedAt = maxOf(now(), previous.updatedAt, previous.createdAt))
        return saveLibrary(
            snapshot,
            items = snapshot.items.map { item -> if (item.id == itemId) edited else item }
        )
    }

    fun updateEditablePoint(
        snapshot: BackupSnapshot,
        itemId: String,
        title: String,
        body: String,
        linkUrl: String? = null,
        richText: String? = null
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        val previous = snapshot.items.firstOrNull { it.id == itemId } ?: return snapshot
        val changed = previous.copy(
            title = title.trim().ifBlank { previous.title },
            text = if (previous.type == "TEXT") body else null,
            additionalNotes = if (previous.type == "TEXT") previous.additionalNotes
                else body.trim().takeIf(String::isNotBlank),
            target = if (previous.type == "LINK") linkUrl?.trim()?.takeIf(String::isNotBlank)
                ?: previous.target else previous.target,
            richText = richText
        )
        if (changed == previous) return snapshot
        DesktopUndoStore.capture(snapshot)
        val edited = changed.copy(updatedAt = maxOf(now(), previous.updatedAt, previous.createdAt))
        return saveLibrary(snapshot, items = snapshot.items.map { item ->
            if (item.id != itemId) item else edited
        })
    }

    fun replaceAttachment(
        snapshot: BackupSnapshot,
        itemId: String,
        source: File
    ): BackupSnapshot {
        DesktopWriteGate.allow(snapshot) ?: return snapshot
        require(source.isFile) { "Replacement attachment was not found" }
        val item = snapshot.items.firstOrNull { it.id == itemId && it.type == "ATTACHMENT" }
            ?: return snapshot
        DeviceStorage.requireSpace(snapshot.libraryRoot, source.length())
        DesktopUndoStore.capture(snapshot)
        val safeName = source.name.replace(Regex("[^A-Za-z0-9._ -]"), "_")
        val relative = "assets/${item.id}_${id().take(8)}_$safeName"
        val destination = File(snapshot.libraryRoot, relative).apply { parentFile?.mkdirs() }
        DeviceStorage.copy(source, destination)
        val updated = try {
            saveLibrary(snapshot, items = snapshot.items.map {
                if (it.id == itemId) it.copy(target = relative, updatedAt = maxOf(now(), it.updatedAt, it.createdAt)) else it
            })
        } catch (error: Exception) {
            if (BackupImporter.reload(snapshot).items.none { it.target == relative }) destination.delete()
            throw error
        }
        item.target?.takeIf { target ->
            updated.items.none { it.type == "ATTACHMENT" && it.target == target }
        }?.let { File(snapshot.libraryRoot, it).delete() }
        return updated
    }

    private fun addPoint(
        snapshot: BackupSnapshot,
        groupId: String,
        item: DesktopTopicItem
    ): BackupSnapshot {
        require(snapshot.groups.any { it.id == groupId }) { "Topic folder no longer exists" }
        val order = snapshot.placements.count { it.groupId == groupId }
        val created = item.copy(updatedAt = maxOf(item.createdAt, item.updatedAt))
        val placement = DesktopTopicPlacement(id(), groupId, item.id, order, false, "WHITE", updatedAt = now())
        return saveLibrary(
            snapshot,
            items = snapshot.items + created,
            placements = snapshot.placements + placement
        )
    }

    internal fun saveLibrary(
        snapshot: BackupSnapshot,
        groups: List<DesktopTopicGroup> = snapshot.groups,
        items: List<DesktopTopicItem> = snapshot.items,
        placements: List<DesktopTopicPlacement> = snapshot.placements,
        legend: Map<String, String> = snapshot.colorLegend
    ): BackupSnapshot {
        val root = JSONObject()
            .put("version", 2)
            .put("groups", JSONArray(groups.map { group ->
                JSONObject().put("id", group.id).put("name", group.name)
                    .put("parentId", group.parentId ?: JSONObject.NULL).put("order", group.order)
                    .put("copiedFromPath", group.copiedFromPath)
            }))
            .put("items", JSONArray(items.map { it.toTopicJson() }))
            .put("placements", JSONArray(placements.map { it.toTopicJson() }))
            .put("colorLegend", JSONObject(legend))
        val data = root.toString(2).toByteArray(Charsets.UTF_8)
        DeviceStorage.writeAtomically(File(snapshot.libraryRoot, "library.json"), data.size.toLong(), keepReserve = false) {
            it.write(data)
        }
        return BackupImporter.reload(snapshot)
    }

    private fun normalizePlacements(values: List<DesktopTopicPlacement>): List<DesktopTopicPlacement> =
        values.groupBy { it.groupId }.values.flatMap { siblings ->
            siblings.sortedBy { it.order }.mapIndexed { index, value -> value.copy(order = index) }
        }

    private fun prepareDeletion(snapshot: BackupSnapshot) {
        DesktopUndoStore.capture(snapshot)
        val journal = File(snapshot.extractedRoot, DesktopDeltaJournal.FILE_NAME)
        if (!journal.isFile) {
            // Legacy checkpoints need a baseline before their first deletion.
            DesktopDeltaJournal.reconcile(snapshot)
        }
    }

    private fun deleteRecordingFiles(snapshot: BackupSnapshot, noteIds: Set<String>) {
        if (noteIds.isEmpty()) return
        val companionExtensions = setOf("m4a", "wav", "json", "txt", "vtt", "srt")
        snapshot.extractedRoot.walkTopDown()
            .filter { it.isFile && it.nameWithoutExtension in noteIds && it.extension.lowercase() in companionExtensions }
            .toList()
            .forEach(File::delete)
    }

    private fun deleteOrphanFiles(snapshot: BackupSnapshot, retainedItemIds: Set<String>) {
        val (retained, removed) = snapshot.items.partition { it.id in retainedItemIds }
        val retainedAttachments = retained.filter { it.type == "ATTACHMENT" }
            .mapNotNull { item -> item.target?.let { File(snapshot.libraryRoot, it).normalize() } }
            .toSet()
        removed.filter { it.type == "ATTACHMENT" }.forEach { item ->
            item.target?.let { File(snapshot.libraryRoot, it).normalize() }
                ?.takeUnless { it in retainedAttachments }?.delete()
        }
        val removedRecordingIds = removed.filter { it.type == "RECORDING" }
            .mapNotNull { item -> item.target?.let { File(it).nameWithoutExtension } }
            .toSet()
        val retainedRecordingIds = retained.filter { it.type == "RECORDING" }
            .mapNotNull { item -> item.target?.let { File(it).nameWithoutExtension } }
            .toSet()
        val orphanRecordingIds = removedRecordingIds - retainedRecordingIds
        val topicOnlyIds = snapshot.notes.asSequence()
            .filter { it.topicOnly && it.id in orphanRecordingIds }
            .mapTo(mutableSetOf()) { it.id }
        deleteRecordingFiles(snapshot, topicOnlyIds)
    }

    private fun id(): String = UUID.randomUUID().toString()
    private fun now(): Long = System.currentTimeMillis()
}
