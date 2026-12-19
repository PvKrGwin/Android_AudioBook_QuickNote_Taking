package com.praveen.ridernotes.topics

import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.topic.TopicAttachmentFiles
import com.praveen.ridernotes.common.topic.TopicPointOrder
import com.praveen.ridernotes.common.topic.TopicPointPosition
import com.praveen.ridernotes.common.topic.TopicPointRow
import com.praveen.ridernotes.common.topic.TopicFolderNode
import com.praveen.ridernotes.common.topic.TopicFolderTransfer
import com.praveen.ridernotes.common.topic.TopicFolderTree
import com.praveen.ridernotes.recording.PhoneStorageFeedback

import com.praveen.ridernotes.recording.SavedVoiceNoteRepository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.praveen.ridernotes.cloud.CloudSyncManager
import com.praveen.ridernotes.cloud.DeltaChangeJournal
import com.praveen.ridernotes.cloud.DeltaCloudTransport
import com.praveen.ridernotes.cloud.DeltaContentHash
import com.praveen.ridernotes.cloud.DeltaEntityKind
import com.praveen.ridernotes.cloud.DeltaEntityRevision
import com.praveen.ridernotes.cloud.DeltaOperation
import com.praveen.ridernotes.cloud.PhoneMediaStorage
import com.praveen.ridernotes.cloud.SyncRevisionStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class TopicGroup(
    val id: String,
    val name: String,
    val parentId: String?,
    val order: Int,
    val copiedFromPath: String? = null
)
data class TopicItem(
    val id: String,
    val type: String,
    val title: String,
    val text: String?,
    val target: String?,
    val createdAt: Long,
    val additionalNotes: String? = null,
    val richText: String? = null,
    val updatedAt: Long = 0L,
    val attachmentName: String? = null
) {
    fun attachmentDisplayName(): String = TopicAttachmentFiles.displayName(target, attachmentName)

    internal fun withLocalChanges(editedAt: Long, change: (TopicItem) -> TopicItem): TopicItem {
        val changed = change(this).copy(updatedAt = updatedAt)
        return if (changed == this) this else changed.copy(updatedAt = maxOf(editedAt, createdAt, updatedAt))
    }

    internal fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("type", type).put("title", title)
        .put("text", text ?: JSONObject.NULL).put("target", target ?: JSONObject.NULL)
        .put("createdAt", createdAt).put("additionalNotes", additionalNotes ?: JSONObject.NULL)
        .put("richText", richText ?: JSONObject.NULL)
        .apply { if (updatedAt > 0L) put("updatedAt", updatedAt) }
        .apply { attachmentName?.let { put("attachmentName", it) } }
}
data class TopicPlacement(
    val id: String,
    val groupId: String,
    val itemId: String,
    val order: Int,
    val important: Boolean = false,
    val color: String = "WHITE",
    val updatedAt: Long = 0L,
    val position: TopicPointPosition? = null
) {
    internal fun withLocalChanges(editedAt: Long, change: (TopicPlacement) -> TopicPlacement): TopicPlacement {
        val changed = change(this).copy(updatedAt = updatedAt)
        return if (changed == this) this else changed.copy(updatedAt = maxOf(editedAt, updatedAt))
    }

    internal fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("groupId", groupId).put("itemId", itemId)
        .put("order", order).put("important", important).put("color", color)
        .apply { if (updatedAt > 0L) put("updatedAt", updatedAt) }
        .apply { position?.writeTo(this) }
}
data class TopicLibrary(
    val groups: List<TopicGroup> = emptyList(),
    val items: List<TopicItem> = emptyList(),
    val placements: List<TopicPlacement> = emptyList(),
    val colorLegend: Map<String, String> = emptyMap()
) {
    internal fun folderNodes(): List<TopicFolderNode> = groups.map { group ->
        TopicFolderNode(group.id, group.name, group.parentId, group.order)
    }

    internal fun transferFolder(
        sourceId: String,
        destinationId: String?,
        copy: Boolean,
        editedAt: Long = 0L,
        newId: () -> String
    ): Pair<TopicLibrary, TopicFolderTransfer> {
        val transfer = TopicFolderTree.transfer(folderNodes(), sourceId, destinationId, copy, newId)
        val existingGroups = groups.associateBy(TopicGroup::id)
        val updatedGroups = transfer.folders.map { folder ->
            val copiedFrom = when {
                copy && folder.id == transfer.resultFolderId -> transfer.sourcePath
                else -> existingGroups[folder.id]?.copiedFromPath
            }
            TopicGroup(folder.id, folder.name, folder.parentId, folder.order, copiedFrom)
        }
        if (!copy) return this.copy(groups = updatedGroups) to transfer

        val copiedPlacements = placements.filter { it.groupId in transfer.copiedFolderIds }
        val copiedItemIds = copiedPlacements.mapTo(hashSetOf(), TopicPlacement::itemId)
        val copiedItems = items.filter {
            it.id in copiedItemIds && (it.type == TopicLibraryRepository.TYPE_TEXT || it.type == TopicLibraryRepository.TYPE_LINK)
        }.associate { it.id to it.copy(id = newId(), updatedAt = maxOf(it.updatedAt, it.createdAt, editedAt)) }
        val newPlacements = copiedPlacements.map { placement ->
            placement.copy(
                id = newId(),
                groupId = transfer.copiedFolderIds.getValue(placement.groupId),
                itemId = copiedItems[placement.itemId]?.id ?: placement.itemId,
                updatedAt = maxOf(placement.updatedAt, editedAt)
            )
        }
        return this.copy(
            groups = updatedGroups,
            items = items + copiedItems.values,
            placements = placements + newPlacements
        ) to transfer
    }

    internal fun childGroupsByName(parentId: String?): List<TopicGroup> =
        groups.filter { it.parentId == parentId }
            .sortedWith(
                compareBy<TopicGroup, String>(String.CASE_INSENSITIVE_ORDER) { it.name.trim() }
                    .thenBy { it.order }
            )

    private fun pointOrder(): TopicPointOrder<TopicPlacement> {
        val itemById = items.associateBy(TopicItem::id)
        return TopicPointOrder { p ->
            val item = itemById[p.itemId]
            val created = item?.createdAt ?: 0L
            TopicPointRow(p, p.id, p.groupId, p.order, maxOf(created, item?.updatedAt ?: 0L, p.updatedAt),
                created, p.position)
        }
    }

    internal fun placementsByLatestEdit(candidates: List<TopicPlacement> = placements): List<TopicPlacement> =
        pointOrder().sorted(candidates)

    internal fun movePoint(placementId: String, delta: Int, neighborId: String? = null): TopicLibrary {
        val moved = pointOrder().move(placements, placementId, delta, neighborId) { point, order, position ->
            point.copy(order = order, position = position)
        }
        return if (moved === placements) this else copy(placements = moved)
    }

    internal fun orphanedMediaItems(): List<TopicItem> {
        fun TopicItem.mediaKey(): Pair<String, String>? = target?.let { path ->
            when (type) {
                TopicLibraryRepository.TYPE_RECORDING -> type to File(path).nameWithoutExtension
                TopicLibraryRepository.TYPE_ATTACHMENT -> type to File(path).normalize().invariantSeparatorsPath
                else -> null
            }
        }

        val placedIds = placements.mapTo(mutableSetOf()) { it.itemId }
        val retainedMedia = items.filter { it.id in placedIds }.mapNotNull { it.mediaKey() }.toSet()
        return items.filter { item ->
            item.id !in placedIds && item.mediaKey()?.let { it !in retainedMedia } == true
        }
    }

    internal fun retainedAttachmentDeletes(revisions: List<DeltaEntityRevision>): Map<DeltaEntityRevision, String> {
        val removed = revisions.filter { it.kind == DeltaEntityKind.ATTACHMENT && it.operation == DeltaOperation.DELETE }
            .associateBy { it.entityId }
        if (removed.isEmpty()) return emptyMap()
        val placedIds = placements.mapTo(hashSetOf(), TopicPlacement::itemId)
        return items.asSequence()
            .filter { it.type == TopicLibraryRepository.TYPE_ATTACHMENT && it.id in placedIds }
            .mapNotNull { item ->
                val deletion = removed["attachment:${item.id}"] ?: return@mapNotNull null
                item.target?.let { deletion to it }
            }
            .toMap()
    }
}

object TopicLibraryRepository {
    const val TYPE_RECORDING = "RECORDING"
    const val TYPE_TEXT = "TEXT"
    const val TYPE_LINK = "LINK"
    const val TYPE_ATTACHMENT = "ATTACHMENT"

    fun load(context: Context): TopicLibrary {
        val file = File(context.filesDir, "topic_library/library.json")
        if (!file.exists()) return TopicLibrary()
        return runCatching { readLibrary(file) }.getOrDefault(TopicLibrary())
    }

    @Synchronized fun createGroup(context: Context, name: String, parentId: String?): TopicGroup {
        val current = load(context)
        val trimmedName = name.trim()
        require(trimmedName.isNotBlank()) { "Group name is empty" }
        require(isGroupNameAvailable(current, trimmedName, parentId)) {
            "A folder with this name already exists here"
        }
        val siblings = current.groups.filter { it.parentId == parentId }
        val group = TopicGroup(UUID.randomUUID().toString(), trimmedName, parentId, siblings.size)
        save(context, current.copy(groups = current.groups + group))
        return group
    }

    @Synchronized fun renameGroup(context: Context, groupId: String, name: String) {
        val trimmedName = name.trim()
        require(trimmedName.isNotBlank()) { "Group name is empty" }
        val current = load(context)
        val existing = current.groups.firstOrNull { it.id == groupId } ?: return
        require(isGroupNameAvailable(current, trimmedName, existing.parentId, groupId)) {
            "A folder with this name already exists here"
        }
        save(
            context,
            current.copy(
                groups = current.groups.map { group ->
                    if (group.id == groupId) group.copy(name = trimmedName) else group
                }
            )
        )
    }

    @Synchronized internal fun transferFolder(
        context: Context,
        sourceId: String,
        destinationId: String?,
        copy: Boolean
    ) {
        val (updated, transfer) = load(context).transferFolder(sourceId, destinationId, copy, now(), ::id)
        save(context, updated, folderChangeSummaries = mapOf(transfer.resultFolderId to transfer.summary))
    }

    fun isGroupNameAvailable(
        library: TopicLibrary,
        name: String,
        parentId: String?,
        excludingGroupId: String? = null
    ): Boolean {
        val normalized = name.trim()
        if (normalized.isBlank()) return false
        return library.groups.none { group ->
            group.id != excludingGroupId &&
                group.parentId == parentId &&
                group.name.trim().equals(normalized, ignoreCase = true)
        }
    }

    @Synchronized fun deleteGroup(context: Context, groupId: String): Boolean {
        val current = load(context)
        val ids = mutableSetOf(groupId)
        do {
            val added = current.groups.filter { it.parentId in ids }.map { it.id }.filter(ids::add)
        } while (added.isNotEmpty())
        val remaining = current.groups.filterNot { it.id in ids }
        save(context, pruneOrphans(context, current.copy(
            groups = remaining,
            placements = current.placements.filterNot { it.groupId in ids }
        )))
        return remaining.size < current.groups.size
    }

    @Synchronized fun addText(
        context: Context,
        groupId: String,
        title: String,
        text: String,
        index: Int? = null,
        richText: String? = null
    ) = addNewItem(
        context,
        groupId,
        TopicItem(id(), TYPE_TEXT, title.ifBlank { "Text note" }, text, null, now(), richText = richText),
        index
    )

    @Synchronized fun addLink(
        context: Context,
        groupId: String,
        title: String,
        url: String,
        index: Int? = null,
        notes: String? = null
    ) = addNewItem(
        context,
        groupId,
        TopicItem(id(), TYPE_LINK, title.ifBlank { url }, null, url, now(), notes?.trim()?.takeIf { it.isNotBlank() }),
        index
    )

    @Synchronized fun addRecording(context: Context, groupId: String, fileName: String, title: String, index: Int? = null) {
        val current = load(context)
        val existing = current.items.firstOrNull { it.type == TYPE_RECORDING && it.target == fileName }
        if (existing != null) linkItem(context, existing.id, groupId, index)
        else addNewItem(context, groupId, TopicItem(id(), TYPE_RECORDING, title, null, fileName, now()), index)
    }

    @Synchronized fun addAttachment(
        context: Context,
        groupId: String,
        uri: Uri,
        index: Int? = null,
        notes: String? = null,
        zipOnly: Boolean = false,
        heading: String
    ): Boolean {
        val title = TopicAttachmentFiles.requireHeading(heading)
        require(load(context).groups.any { it.id == groupId }) { "Topic folder no longer exists" }
        val (displayName, size) = attachmentInfo(context, uri)
        TopicAttachmentPicker.requireAcceptedName(displayName, zipOnly)
        val itemId = id()
        val safeName = displayName.replace(Regex("[^A-Za-z0-9._ -]"), "_")
        val relative = "assets/${itemId}_$safeName"
        val output = File(folder(context), relative)
        storeAttachment(context, uri, output, size) {
            addNewItem(
                context,
                groupId,
                TopicItem(itemId, TYPE_ATTACHMENT, title, null, relative, now(),
                    notes?.trim()?.takeIf { it.isNotBlank() }, attachmentName = displayName),
                index
            )
        }
        return true
    }

    @Synchronized fun linkItem(context: Context, itemId: String, groupId: String, index: Int? = null) {
        val current = load(context)
        if (current.placements.any { it.itemId == itemId && it.groupId == groupId }) return
        save(context, current.copy(placements = insertPlacement(current.placements, groupId, itemId, index)))
    }

    @Synchronized fun removePlacement(context: Context, placementId: String) {
        removePlacements(context, setOf(placementId))
    }

    @Synchronized fun removePlacements(context: Context, placementIds: Set<String>): Boolean {
        if (placementIds.isEmpty()) return false
        val current = load(context)
        val remaining = current.placements.filterNot { it.id in placementIds }
        save(context, pruneOrphans(context, current.copy(placements = normalizePlacements(remaining))))
        return remaining.size < current.placements.size
    }

    @Synchronized fun setAdditionalNotes(context: Context, itemId: String, notes: String) {
        val current = load(context)
        val normalized = notes.trim().takeIf(String::isNotBlank)
        val editedAt = now()
        val items = current.items.map { item ->
            if (item.id == itemId) item.withLocalChanges(editedAt) {
                it.copy(text = if (it.type == TYPE_TEXT) it.text else null, additionalNotes = normalized)
            } else item
        }
        if (items != current.items) save(context, current.copy(items = items))
    }

    @Synchronized fun updateEditablePoint(
        context: Context,
        itemId: String,
        title: String,
        body: String,
        linkUrl: String? = null,
        richText: String? = null
    ) {
        val current = load(context)
        val editedAt = now()
        val items = current.items.map { item ->
            if (item.id != itemId) item else item.withLocalChanges(editedAt) { it.copy(
                title = title.trim().ifBlank { item.title },
                text = if (item.type == TYPE_TEXT) body else null,
                additionalNotes = if (item.type == TYPE_TEXT) item.additionalNotes
                    else body.trim().takeIf(String::isNotBlank),
                target = if (item.type == TYPE_LINK) linkUrl?.trim()?.takeIf(String::isNotBlank)
                    ?: item.target else item.target,
                richText = richText
            ) }
        }
        if (items != current.items) save(context, current.copy(items = items))
    }

    @Synchronized fun replaceAttachment(context: Context, itemId: String, uri: Uri): Boolean {
        val current = load(context)
        val item = current.items.firstOrNull { it.id == itemId && it.type == TYPE_ATTACHMENT }
            ?: return false
        val (displayName, size) = attachmentInfo(context, uri)
        val safeName = displayName.replace(Regex("[^A-Za-z0-9._ -]"), "_")
        val relative = "assets/${item.id}_${id().take(8)}_$safeName"
        val destination = File(folder(context), relative)
        val oldFile = item.target?.takeIf { target ->
            current.items.none { it.id != itemId && it.type == TYPE_ATTACHMENT && it.target == target }
        }?.let { File(folder(context), it) }
        storeAttachment(context, uri, destination, size) {
            save(context, current.copy(items = current.items.map {
                if (it.id == itemId) it.withLocalChanges(now()) { value ->
                    value.copy(target = relative, attachmentName = displayName)
                } else it
            }), obsoleteAttachment = oldFile)
        }
        oldFile?.delete()
        return true
    }

    private fun attachmentInfo(context: Context, uri: Uri): Pair<String, Long?> {
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameColumn >= 0) cursor.getString(nameColumn) else null
            val size = if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) cursor.getLong(sizeColumn) else null
            (name?.takeIf { it.isNotBlank() } ?: "attachment") to size?.takeIf { it >= 0 }
        } ?: ("attachment" to null)
    }

    private fun storeAttachment(context: Context, uri: Uri, target: File, size: Long?, commit: () -> Unit) {
        DeviceStorage.writeAtomically(target, size) { output ->
            val input = context.contentResolver.openInputStream(uri) ?: error("The selected file could not be opened.")
            input.use { it.copyTo(output) }
        }
        try {
            commit()
        } catch (error: Exception) {
            if (load(context).items.none { attachmentFile(context, it) == target }) target.delete()
            throw error
        }
    }

    fun willDeleteTopicRecording(context: Context, placementId: String): Boolean {
        val current = load(context)
        val placement = current.placements.firstOrNull { it.id == placementId } ?: return false
        val after = current.copy(placements = current.placements.filterNot { it.id == placementId })
        return after.orphanedMediaItems().any { item ->
            item.id == placement.itemId && item.type == TYPE_RECORDING && isTopicOnlyRecording(context, item)
        }
    }

    @Synchronized fun move(context: Context, placementId: String, delta: Int, neighborId: String? = null) {
        val current = load(context)
        val next = current.movePoint(placementId, delta, neighborId)
        if (next !== current) save(context, next)
    }

    @Synchronized fun setImportant(context: Context, placementId: String, important: Boolean) {
        val current = load(context)
        val editedAt = now()
        val placements = current.placements.map {
            if (it.id == placementId) it.withLocalChanges(editedAt) { value -> value.copy(important = important) } else it
        }
        if (placements != current.placements) save(context, current.copy(placements = placements))
    }

    @Synchronized fun setColor(context: Context, placementId: String, color: String) {
        val current = load(context)
        val editedAt = now()
        val placements = current.placements.map {
            if (it.id == placementId) it.withLocalChanges(editedAt) { value -> value.copy(color = color) } else it
        }
        if (placements != current.placements) save(context, current.copy(placements = placements))
    }

    @Synchronized fun setLegendMeaning(context: Context, color: String, meaning: String) {
        val current = load(context)
        val updated = current.colorLegend.toMutableMap()
        if (meaning.isBlank()) updated.remove(color) else updated[color] = meaning.trim()
        save(context, current.copy(colorLegend = updated))
    }

    fun setPendingRecordingGroup(context: Context, groupId: String, index: Int? = null) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PENDING_GROUP, groupId)
            .putInt(PENDING_INDEX, index ?: -1)
            .apply()
    }

    fun clearPendingRecordingGroup(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(PENDING_GROUP).remove(PENDING_INDEX).apply()
    }

    @Synchronized fun attachPendingRecording(context: Context, fileName: String, title: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val groupId = prefs.getString(PENDING_GROUP, null) ?: return
        val index = prefs.getInt(PENDING_INDEX, -1).takeIf { it >= 0 }
        prefs.edit().remove(PENDING_GROUP).remove(PENDING_INDEX).apply()
        if (load(context).groups.any { it.id == groupId }) addRecording(context, groupId, fileName, title, index)
    }

    private fun addNewItem(context: Context, groupId: String, item: TopicItem, index: Int?) {
        val current = load(context)
        save(context, current.copy(
            items = current.items + item.copy(updatedAt = maxOf(item.createdAt, item.updatedAt)),
            placements = insertPlacement(current.placements, groupId, item.id, index)
        ))
    }

    private fun insertPlacement(existing: List<TopicPlacement>, groupId: String, itemId: String, index: Int?): List<TopicPlacement> {
        val group = existing.filter { it.groupId == groupId }.sortedBy { it.order }.toMutableList()
        val at = (index ?: group.size).coerceIn(0, group.size)
        group.add(at, TopicPlacement(id(), groupId, itemId, at, updatedAt = now()))
        val normalized = group.mapIndexed { position, value -> value.copy(order = position) }
        return existing.filterNot { it.groupId == groupId } + normalized
    }

    private fun normalizePlacements(placements: List<TopicPlacement>): List<TopicPlacement> =
        placements.groupBy { it.groupId }.values.flatMap { group ->
            group.sortedBy { it.order }.mapIndexed { index, placement -> placement.copy(order = index) }
        }

    private fun pruneOrphans(context: Context, library: TopicLibrary): TopicLibrary {
        val used = library.placements.mapTo(mutableSetOf()) { it.itemId }
        library.orphanedMediaItems().forEach { item ->
            when {
                item.type == TYPE_ATTACHMENT -> attachmentFile(context, item)?.delete()
                item.type == TYPE_RECORDING && isTopicOnlyRecording(context, item) -> {
                    val audioName = item.target ?: return@forEach
                    val voiceFolder = File(context.filesDir, "voice_notes")
                    val baseName = audioName.substringBeforeLast('.')
                    listOf(audioName.substringAfterLast('.').lowercase(), "json", "txt", "vtt", "srt").distinct().forEach { extension ->
                        val tracked = when (extension) {
                            "m4a", "wav" -> "recording-audio" to com.praveen.ridernotes.cloud.DeltaEntityKind.RECORDING_AUDIO
                            "json" -> "recording-metadata" to com.praveen.ridernotes.cloud.DeltaEntityKind.RECORDING_METADATA
                            "txt" -> "transcript" to com.praveen.ridernotes.cloud.DeltaEntityKind.TRANSCRIPT
                            else -> null
                        }
                        tracked?.let { (prefix, kind) ->
                            DeltaChangeJournal.recordDelete(
                                context,
                                "$prefix:$baseName",
                                kind,
                                "recordings/$baseName.$extension"
                            )
                        }
                        File(voiceFolder, "$baseName.$extension").delete()
                    }
                }
            }
        }
        return library.copy(items = library.items.filter { it.id in used })
    }

    private fun isTopicOnlyRecording(context: Context, item: TopicItem): Boolean {
        val audioName = item.target ?: return false
        val metadata = File(
            File(context.filesDir, "voice_notes"),
            audioName.substringBeforeLast('.') + ".json"
        )
        return runCatching { JSONObject(metadata.readText()).optBoolean("topicOnly", false) }
            .getOrDefault(false)
    }

    private fun save(
        context: Context,
        library: TopicLibrary,
        obsoleteAttachment: File? = null,
        folderChangeSummaries: Map<String, String> = emptyMap()
    ) {
        val previous = manifest(context).takeIf(File::exists)
            ?.let { runCatching { readLibrary(it) }.getOrNull() }
            ?: TopicLibrary()
        val root = JSONObject().put("version", 2)
            .put("groups", JSONArray(library.groups.map { group ->
                JSONObject().put("id", group.id).put("name", group.name)
                    .put("parentId", group.parentId ?: JSONObject.NULL).put("order", group.order)
                    .put("copiedFromPath", group.copiedFromPath)
            }))
            .put("items", JSONArray(library.items.map(TopicItem::toJson)))
            .put("placements", JSONArray(library.placements.map(TopicPlacement::toJson)))
            .put("colorLegend", JSONObject(library.colorLegend))
        val data = root.toString(2).toByteArray(Charsets.UTF_8)
        DeviceStorage.writeAtomically(manifest(context), data.size.toLong(), keepReserve = false) { it.write(data) }
        DeltaChangeJournal.recordTopicLibraryDiff(context, previous, library, folderChangeSummaries)
        SyncRevisionStore.markLocalModified(context)
        try {
            rebuildBackup(context, library, obsoleteAttachment = obsoleteAttachment)
        } catch (error: java.io.IOException) {
            // The library and delta journal are already saved. The old backup remains
            // intact and the next sync can rebuild it after the user frees space.
            if (!DeviceStorage.isFull(error)) throw error
        }
    }

    private fun rebuildBackup(
        context: Context,
        library: TopicLibrary = load(context),
        target: File = backup(context),
        includeAllRecordings: Boolean = false,
        obsoleteAttachment: File? = null,
        includeEvictedMedia: Boolean = true
    ) {
        val base = folder(context)
        val revision = if (includeAllRecordings) {
            if (includeEvictedMedia) SyncRevisionStore.writeManifest(context, base)
            else SyncRevisionStore.localRevisionForDisplay(context)
        } else null
        DeviceStorage.writeAtomically(target) { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("rider_notes_backup.json"))
                zip.write(
                    JSONObject()
                        .put("formatVersion", 1)
                        .put("backupType", if (includeAllRecordings) "FULL" else "TOPICS")
                        .put("createdAtEpochMs", System.currentTimeMillis())
                        .toString(2)
                        .toByteArray(Charsets.UTF_8)
                )
                zip.closeEntry()
                if (revision != null) {
                    zip.putNextEntry(ZipEntry(SyncRevisionStore.MANIFEST_FILE))
                    zip.write(SyncRevisionStore.toJson(revision).toString(2).toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                val deltaJournal = File(context.filesDir, "sync/${DeltaChangeJournal.FILE_NAME}")
                if (deltaJournal.isFile) {
                    zip.putNextEntry(ZipEntry(DeltaChangeJournal.FILE_NAME))
                    deltaJournal.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                base.walkTopDown().filter {
                    it.isFile && it != backup(context) && it != fullBackup(context) && it != obsoleteAttachment &&
                        !(it.parentFile == base && (it.name == "topics.tmp" || it.name.startsWith("rider-write-"))) &&
                        it.name != SyncRevisionStore.MANIFEST_FILE
                }.forEach { file ->
                    zip.putNextEntry(ZipEntry(file.relativeTo(base).invariantSeparatorsPath))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                if (includeAllRecordings && includeEvictedMedia) {
                    PhoneMediaStorage.evictedAttachments(context).forEach { file ->
                        val source = PhoneMediaStorage.obtain(context, file)
                        zip.putNextEntry(ZipEntry(file.relativeTo(base).invariantSeparatorsPath))
                        source.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
                val voiceFolder = File(context.filesDir, "voice_notes")
                val audioNames = if (includeAllRecordings) {
                    voiceFolder.listFiles().orEmpty()
                        .filter { it.isFile && it.extension.lowercase() in SavedVoiceNoteRepository.audioExtensions }
                        .map { it.name } + PhoneMediaStorage.evictedRecordings(context).map(File::getName)
                } else {
                    library.items.filter { it.type == TYPE_RECORDING }.mapNotNull { it.target }.distinct()
                }
                audioNames.distinct().forEach { audioName ->
                    val baseName = audioName.substringBeforeLast('.')
                    listOf(audioName, "$baseName.json", "$baseName.txt", "$baseName.vtt", "$baseName.srt").forEach { name ->
                        val file = File(voiceFolder, name)
                        val source = when {
                            file.isFile -> file
                            includeAllRecordings && includeEvictedMedia && name == audioName &&
                                PhoneMediaStorage.isCloudOnly(context, file) ->
                                PhoneMediaStorage.obtain(context, file)
                            else -> null
                        }
                        if (source != null) {
                            zip.putNextEntry(ZipEntry("recordings/${file.name}"))
                            source.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                        }
                    }
                }
            }
        }
    }

    /** Rebuild the complete Topics archive from the phone's current local state. */
    @Synchronized
    fun createFreshBackup(context: Context, output: File = fullBackup(context)): Result<File> = runCatching {
        val currentLibrary = load(context)
        DeltaChangeJournal.reconcileLocalSnapshot(context, currentLibrary)
        rebuildBackup(
            context = context,
            library = currentLibrary,
            target = output,
            includeAllRecordings = true
        )
        output.also { require(it.exists() && it.length() > 0L) }
    }

    /** Refreshes the per-entity delta baseline without rebuilding the large recovery ZIP. */
    @Synchronized
    fun reconcileDeltaSnapshot(context: Context) {
        DeltaChangeJournal.reconcileLocalSnapshot(context, load(context))
    }

    /** Merge a topic backup without replacing any file or entity already on this phone. */
    @Synchronized fun restoreBackup(context: Context, uri: Uri): String =
        withStagedRestore(context, "Topic restore") { tempRoot ->
            context.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input)
                unpackRestore(input, tempRoot)
            }
            val cloudManifest = File(tempRoot, "library.json")
            require(cloudManifest.exists()) { "Topic manifest is missing" }
            val cloudFolder = folder(context)
            tempRoot.walkTopDown().filter {
                it.isFile && it != cloudManifest &&
                    it.name != DeltaChangeJournal.FILE_NAME &&
                    !it.relativeTo(tempRoot).invariantSeparatorsPath.startsWith("recordings/")
            }.forEach { source ->
                val destination = File(cloudFolder, source.relativeTo(tempRoot).invariantSeparatorsPath)
                if (!destination.exists()) { destination.parentFile?.mkdirs(); source.copyTo(destination) }
            }
            val voiceFolder = File(context.filesDir, "voice_notes").apply { mkdirs() }
            File(tempRoot, "recordings").listFiles().orEmpty().filter(File::isFile).forEach { source ->
                val destination = File(voiceFolder, source.name)
                if (!destination.exists()) source.copyTo(destination)
            }
            val local = load(context)
            val cloud = readLibrary(cloudManifest)
            val merged = TopicLibrary(
                groups = mergeGroups(local.groups, cloud.groups),
                items = mergeById(local.items, cloud.items) { it.id },
                placements = mergeById(local.placements, cloud.placements) { it.id },
                colorLegend = cloud.colorLegend + local.colorLegend
            )
            save(context, merged)
            "Topic backup merged: ${cloud.groups.size} cloud group(s), ${cloud.items.size} cloud point(s); phone-only content kept"
        }

    /**
     * Keep both sides of a full-backup conflict. Existing phone entities win only when the
     * same UUID was edited on both devices; cloud-only notes, files and Topic points are kept.
     */
    @Synchronized fun mergeFromFullBackup(context: Context, input: InputStream): String =
        withStagedRestore(context, "Cloud merge") { tempRoot ->
            unpackRestore(input, tempRoot)
            val cloudManifest = File(tempRoot, "library.json")
            require(cloudManifest.exists()) { "Topic manifest is missing" }
            require(File(tempRoot, "rider_notes_backup.json").exists()) { "Backup marker is missing" }

            val local = load(context)
            val cloud = readLibrary(cloudManifest)
            val remoteEntries = File(tempRoot, DeltaChangeJournal.FILE_NAME).takeIf(File::isFile)
                ?.let { DeltaChangeJournal.decodeCloudIndex(it.readText()) }.orEmpty()
            val localEntries = DeltaChangeJournal.entries(context)
            val cloudMoves = DeltaChangeJournal.cloudMovedGroupIds(localEntries, remoteEntries)
            val merged = TopicLibrary(
                groups = mergeGroups(local.groups, cloud.groups, cloudMoves),
                items = mergeById(local.items, cloud.items) { it.id },
                placements = mergeById(local.placements, cloud.placements) { it.id },
                colorLegend = cloud.colorLegend + local.colorLegend
            )
            val localFolder = folder(context)
            val retainedAttachments = stageRetainedAttachments(
                context, tempRoot, localFolder, merged, localEntries, remoteEntries
            )
            tempRoot.walkTopDown().filter(File::isFile).forEach { source ->
                val relative = source.relativeTo(tempRoot).invariantSeparatorsPath
                when {
                    relative.startsWith("recordings/") -> {
                        val target = File(File(context.filesDir, "voice_notes").apply { mkdirs() }, source.name)
                        if (!target.exists()) source.copyTo(target)
                    }
                    relative !in setOf(
                        "library.json",
                        "rider_notes_backup.json",
                        SyncRevisionStore.MANIFEST_FILE,
                        DeltaChangeJournal.FILE_NAME
                    ) -> {
                        val target = File(localFolder, relative)
                        if (!target.exists()) {
                            target.parentFile?.mkdirs()
                            source.copyTo(target)
                        }
                    }
                }
            }
            DeltaChangeJournal.rebaseRetainedAttachments(context, retainedAttachments)
            save(context, merged)
            File(context.filesDir, "voice_notes").listFiles().orEmpty()
                .filter { it.extension.equals("json", true) }
                .forEach { metadata ->
                    val json = runCatching { JSONObject(metadata.readText()) }.getOrNull() ?: return@forEach
                    if (json.optBoolean("textOnly", false)) {
                        File(metadata.parentFile, metadata.nameWithoutExtension + ".m4a")
                            .takeUnless(File::exists)
                            ?.writeBytes(byteArrayOf())
                    }
                }
            "Cloud and phone merged; phone-only and cloud-only content kept"
        }

    private fun stageRetainedAttachments(
        context: Context,
        tempRoot: File,
        localRoot: File,
        library: TopicLibrary,
        localEntries: List<DeltaChangeJournal.Entry>,
        remoteEntries: List<DeltaChangeJournal.Entry>
    ): Map<DeltaEntityRevision, File> {
        val retained = library.retainedAttachmentDeletes(remoteEntries.map { it.revision })
        if (retained.isEmpty()) return emptyMap()
        val localRevisions = localEntries.associate { it.revision.entityId to it.revision }
        return retained.mapValues { (deletion, path) ->
            val target = File(localRoot, path).canonicalFile
            require(target.path.startsWith(localRoot.canonicalPath + File.separator))
            if (!target.isFile) {
                val relative = target.relativeTo(localRoot.canonicalFile).invariantSeparatorsPath
                val stage = File(tempRoot, relative).canonicalFile
                require(stage.path.startsWith(tempRoot.canonicalPath + File.separator))
                val revision = localRevisions[deletion.entityId]
                val restored = revision != null && revision.operation == DeltaOperation.UPSERT &&
                    revision.relativePath == "topic_library/$relative" &&
                    stageVerifiedAttachment(context, target, stage, revision)
                check(restored) {
                    "Another device deleted ${target.name}. A kept Topics folder still uses it. " +
                        "A verified copy is needed to finish merging. Your local folders are still intact."
                }
            }
            target
        }
    }

    private fun stageVerifiedAttachment(
        context: Context,
        target: File,
        stage: File,
        revision: DeltaEntityRevision
    ): Boolean {
        if (stage.isFile) {
            return stage.length() == revision.sizeBytes &&
                DeltaContentHash.sha256(stage) == revision.sha256
        }
        val source = runCatching { PhoneMediaStorage.obtain(context, target) }.getOrElse { error ->
            if (DeviceStorage.isFull(error)) throw error
            null
        }
        if (DeltaCloudTransport.restoreFileLocally(stage, revision, source)) return true
        if (!PhoneMediaStorage.connected(context)) return false
        return CloudSyncManager.configuredDestinations(context).any { (destination, _) ->
            val root = CloudSyncManager.destinationDocument(context, destination)
            root != null && DeltaCloudTransport.copyVerifiedFromCloud(context, root, revision, stage)
        }
    }

    /**
     * Replace the phone's managed Rider Notes content with one complete cloud snapshot.
     * A safety copy of the previous full backup is retained locally before replacement.
     */
    @Synchronized fun replaceFromFullBackup(
        context: Context,
        input: InputStream,
        progress: (String) -> Unit = {}
    ): String =
        withStagedRestore(context, "Cloud restore", stagingRoot = context.filesDir) { tempRoot ->
            unpackRestore(input, tempRoot)
            require(File(tempRoot, "library.json").exists()) { "Topic manifest is missing" }
            require(File(tempRoot, "rider_notes_backup.json").exists()) { "Backup marker is missing" }
            readLibrary(File(tempRoot, "library.json"))

            progress("Saving a safety copy of the phone’s local data…")
            val safety = File(
                File(context.filesDir, "safety_backups").apply { mkdirs() },
                "RiderNotes_PreCloudRestore_${System.currentTimeMillis()}.zip"
            )
            rebuildBackup(
                context = context,
                library = load(context),
                target = safety,
                includeAllRecordings = true,
                includeEvictedMedia = false
            )
            val stagedNotes = File(tempRoot, "recordings").apply { require(isDirectory || mkdirs()) }
            stagedNotes.listFiles().orEmpty()
                .filter { it.extension.equals("json", true) }
                .forEach { metadata ->
                    val json = runCatching { JSONObject(metadata.readText()) }.getOrNull() ?: return@forEach
                    if (json.optBoolean("textOnly", false)) {
                        File(stagedNotes, metadata.nameWithoutExtension + ".m4a")
                            .takeUnless(File::exists)
                            ?.writeBytes(byteArrayOf())
                    }
                }
            progress("Applying the verified cloud version…")
            installCloudSnapshot(context, tempRoot, stagedNotes)
            "Cloud snapshot restored; ${safety.name} retained"
        }

    private fun installCloudSnapshot(context: Context, unpacked: File, notes: File) {
        val staging = Files.createTempDirectory(context.filesDir.toPath(), ".rider-restore-").toFile()
        var rollbackFailed = false
        try {
            val topics = File(staging, "topics").apply { check(mkdir()) }
            val journal = File(unpacked, DeltaChangeJournal.FILE_NAME)
            val skip = setOf(notes.name, "rider_notes_backup.json", SyncRevisionStore.MANIFEST_FILE, journal.name)
            unpacked.listFiles().orEmpty().filter { it.name !in skip }.forEach { file ->
                moveRestoreFile(file, File(topics, file.name))
            }
            val replacements = linkedMapOf(
                notes to File(context.filesDir, "voice_notes"),
                topics to File(context.filesDir, "topic_library")
            )
            if (journal.isFile) replacements[journal] = File(context.filesDir, "sync/${journal.name}")
            val previous = linkedMapOf<File, File>()
            val installed = linkedMapOf<File, File>()
            synchronized(DeltaChangeJournal) {
                try {
                    replacements.entries.forEachIndexed { index, (incoming, target) ->
                        target.parentFile?.mkdirs()
                        if (target.exists()) {
                            val old = File(staging, "previous-$index")
                            moveRestoreFile(target, old)
                            previous[old] = target
                        }
                        moveRestoreFile(incoming, target)
                        installed[target] = incoming
                    }
                } catch (error: Exception) {
                    (installed.entries.reversed() + previous.entries.reversed()).forEach { (from, to) ->
                        runCatching { moveRestoreFile(from, to) }.onFailure {
                            rollbackFailed = true
                            error.addSuppressed(it)
                        }
                    }
                    if (rollbackFailed) {
                        throw java.io.IOException("The restore stopped. A safety copy and the previous files were retained.", error)
                    }
                    throw error
                }
            }
        } finally {
            if (!rollbackFailed) staging.deleteRecursively()
        }
    }

    private fun moveRestoreFile(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private fun withStagedRestore(
        context: Context,
        operation: String,
        stagingRoot: File = context.cacheDir,
        restore: (File) -> String
    ): String {
        var staging: File? = null
        return try {
            DeviceStorage.requireSpace(stagingRoot)
            val folder = Files.createTempDirectory(stagingRoot.toPath(), ".rider-restore-").toFile()
            staging = folder
            restore(folder)
        } catch (error: Exception) {
            if (DeviceStorage.isFull(error)) {
                PhoneStorageFeedback.report(context, error)
                DeviceStorage.retry
            } else "$operation failed. ${error.message ?: "Please retry."}"
        } finally {
            staging?.deleteRecursively()
        }
    }

    private fun unpackRestore(input: InputStream, target: File) {
        val root = target.canonicalPath + File.separator
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val file = File(target, entry.name).canonicalFile
                require(file.path.startsWith(root))
                if (!entry.isDirectory) {
                    DeviceStorage.writeAtomically(file, entry.size.takeIf { it >= 0L }) { zip.copyTo(it) }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }

    internal fun readLibrary(file: File): TopicLibrary {
        val root = JSONObject(file.readText())
        return TopicLibrary(
            groups = root.optJSONArray("groups").objects().map {
                TopicGroup(it.getString("id"), it.getString("name"), it.nullable("parentId"), it.optInt("order"), it.nullable("copiedFromPath"))
            },
            items = root.optJSONArray("items").objects().map {
                TopicItem(it.getString("id"), it.getString("type"), it.optString("title", "Untitled"),
                    it.nullable("text"), it.nullable("target"), it.optLong("createdAt"),
                    it.nullable("additionalNotes"), it.nullable("richText"), it.optLong("updatedAt", 0L),
                    it.nullable("attachmentName"))
            },
            placements = root.optJSONArray("placements").objects().map {
                TopicPlacement(it.getString("id"), it.getString("groupId"), it.getString("itemId"),
                    it.optInt("order"), it.optBoolean("important"), it.optString("color", "WHITE"),
                    it.optLong("updatedAt", 0L), TopicPointPosition.read(it))
            },
            colorLegend = root.optJSONObject("colorLegend")?.let { legend -> legend.keys().asSequence().associateWith { legend.optString(it) }.filterValues { it.isNotBlank() } }.orEmpty()
        )
    }

    private fun mergeGroups(
        local: List<TopicGroup>,
        cloud: List<TopicGroup>,
        cloudMoves: Set<String> = emptySet()
    ): List<TopicGroup> {
        val groups = mergeById(local.filterNot { it.id in cloudMoves }, cloud) { it.id }
        val displaced = TopicFolderTree.displacedRoots(groups.map {
            TopicFolderNode(it.id, it.name, it.parentId, it.order)
        })
        return groups.map { if (it.id in displaced) it.copy(parentId = null) else it }
    }

    private fun <T> mergeById(local: List<T>, cloud: List<T>, id: (T) -> String): List<T> {
        val localIds = local.mapTo(mutableSetOf(), id)
        return local + cloud.filter { id(it) !in localIds }
    }

    fun backupFile(context: Context): File = backup(context)
    fun attachmentFile(context: Context, item: TopicItem): File? = item.target?.let { File(folder(context), it) }
    private fun folder(context: Context) = File(context.filesDir, "topic_library").apply { mkdirs() }
    private fun manifest(context: Context) = File(folder(context), "library.json")
    private fun backup(context: Context) = File(folder(context), "RiderNotes_Topics_Backup.zip")
    private fun fullBackup(context: Context) = File(folder(context), "RiderNotes_Full_Backup.zip")
    private fun id() = UUID.randomUUID().toString()
    private fun now() = System.currentTimeMillis()
    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    private fun JSONObject.nullable(key: String): String? = if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null
    private const val PREFS = "rider_notes_topics"
    private const val PENDING_GROUP = "pending_recording_group"
    private const val PENDING_INDEX = "pending_recording_index"
}
