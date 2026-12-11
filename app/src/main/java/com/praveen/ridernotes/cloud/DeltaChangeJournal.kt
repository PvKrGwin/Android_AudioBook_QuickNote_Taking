package com.praveen.ridernotes.cloud

import android.content.Context
import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.topic.equivalentTopicFolderPayload
import com.praveen.ridernotes.topics.TopicGroup
import com.praveen.ridernotes.topics.TopicItem
import com.praveen.ridernotes.topics.TopicLibrary
import com.praveen.ridernotes.topics.TopicLibraryRepository
import com.praveen.ridernotes.topics.TopicPlacement
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Durable per-entity state and pending-upload journal shared with the delta transport. */
object DeltaChangeJournal {
    const val FILE_NAME = "rider_notes_delta_journal.json"
    private const val SCHEMA_VERSION = 1
    private val mutableChangeVersion = MutableStateFlow(0L)
    val changeVersion = mutableChangeVersion.asStateFlow()

    data class Entry(
        val revision: DeltaEntityRevision,
        val pendingUpload: Boolean,
        val summary: String? = null
    )

    @Synchronized
    fun recordPayload(
        context: Context,
        entityId: String,
        kind: DeltaEntityKind,
        payloadJson: String,
        relativePath: String? = null,
        summary: String? = null
    ): DeltaEntityRevision? = runCatching {
        record(
            context = context,
            entityId = entityId,
            kind = kind,
            operation = DeltaOperation.UPSERT,
            relativePath = relativePath,
            sizeBytes = payloadJson.toByteArray(Charsets.UTF_8).size.toLong(),
            sha256 = DeltaContentHash.sha256(payloadJson),
            payloadJson = payloadJson,
            summary = summary
        )
    }.getOrNull()

    @Synchronized
    fun recordFile(
        context: Context,
        entityId: String,
        kind: DeltaEntityKind,
        file: File,
        relativePath: String,
        summary: String? = null
    ): DeltaEntityRevision? {
        if (!file.isFile) return null
        return runCatching {
            record(
                context = context,
                entityId = entityId,
                kind = kind,
                operation = DeltaOperation.UPSERT,
                relativePath = relativePath,
                sizeBytes = file.length(),
                sha256 = DeltaContentHash.sha256(file),
                payloadJson = null,
                summary = summary
            )
        }.getOrNull()
    }

    @Synchronized
    fun recordDelete(
        context: Context,
        entityId: String,
        kind: DeltaEntityKind,
        relativePath: String? = null,
        summary: String? = null
    ): DeltaEntityRevision? = runCatching {
        record(
            context = context,
            entityId = entityId,
            kind = kind,
            operation = DeltaOperation.DELETE,
            relativePath = relativePath,
            sizeBytes = null,
            sha256 = null,
            payloadJson = null,
            summary = summary
        )
    }.getOrNull()

    @Synchronized
    fun entries(context: Context): List<Entry> = read(context)

    @Synchronized
    fun replaceWithRemote(context: Context, revisions: List<DeltaEntityRevision>) {
        write(context, revisions.map { Entry(it, pendingUpload = false) })
    }

    @Synchronized
    fun pending(context: Context): List<DeltaEntityRevision> = read(context)
        .filter(Entry::pendingUpload)
        .map(Entry::revision)

    @Synchronized
    fun pendingEntries(context: Context): List<Entry> = read(context).filter(Entry::pendingUpload)

    @Synchronized
    internal fun rebaseRetainedAttachments(context: Context, retained: Map<DeltaEntityRevision, File>) {
        if (retained.isEmpty()) return
        val current = read(context).associateBy { it.revision.entityId }.toMutableMap()
        val root = context.filesDir.canonicalFile
        val deviceId = SyncRevisionStore.deviceId(context)
        val deviceName = SyncRevisionStore.deviceName()
        val modifiedAt = System.currentTimeMillis()
        var changed = false
        for ((deletion, file) in retained) {
            val previous = current[deletion.entityId]?.revision
            val relativePath = file.relativeTo(root).invariantSeparatorsPath
            val size = file.length()
            val hash = DeltaContentHash.sha256(file)
            if (previous?.operation == DeltaOperation.UPSERT &&
                deletion.revisionId in previous.ancestorRevisionIds &&
                previous.relativePath == relativePath && previous.sizeBytes == size && previous.sha256 == hash
            ) {
                continue
            }
            val revision = deletion.copy(
                revisionId = UUID.randomUUID().toString(),
                parentRevisionId = deletion.revisionId,
                ancestorRevisionIds = (listOf(deletion.revisionId) + deletion.ancestorRevisionIds +
                    listOfNotNull(previous?.revisionId) + previous?.ancestorRevisionIds.orEmpty()).distinct(),
                modifiedAtEpochMs = modifiedAt,
                deviceId = deviceId,
                deviceName = deviceName,
                deviceType = "ANDROID",
                operation = DeltaOperation.UPSERT,
                relativePath = relativePath,
                sizeBytes = size,
                sha256 = hash,
                payloadJson = null
            )
            current[deletion.entityId] = Entry(revision, pendingUpload = true)
            changed = true
        }
        if (changed) write(context, current.values.toList())
    }

    @Synchronized
    fun acknowledge(context: Context, revisionIds: Set<String>) {
        if (revisionIds.isEmpty()) return
        val current = read(context)
        write(
            context,
            current.map { entry ->
                if (entry.revision.revisionId in revisionIds) entry.copy(pendingUpload = false)
                else entry
            }
        )
    }

    @Synchronized
    fun recordTopicLibraryDiff(
        context: Context,
        before: TopicLibrary,
        after: TopicLibrary,
        folderChangeSummaries: Map<String, String> = emptyMap()
    ) {
        reconcile(
            context,
            before.groups.associateBy(TopicGroup::id),
            after.groups.associateBy(TopicGroup::id),
            DeltaEntityKind.TOPIC_GROUP,
            { "topic-group:$it" },
            ::groupPayload,
            { old, new -> new?.let { folderChangeSummaries[it.id] } ?: when {
                old == null && new?.copiedFromPath != null -> "Folder copied: ${new.copiedFromPath} → ${new.name}"
                old == null -> "Folder added: ${new?.name.orEmpty()}"
                new == null -> "Folder deleted: ${old.name}"
                old.name != new.name -> "Folder renamed: ${old.name} → ${new.name}"
                old.parentId != new.parentId -> "Folder moved: ${new.name}"
                else -> "Folder updated: ${new.name}"
            } }
        )
        reconcile(
            context,
            before.items.associateBy(TopicItem::id),
            after.items.associateBy(TopicItem::id),
            DeltaEntityKind.TOPIC_ITEM,
            { "topic-item:$it" },
            ::itemPayload,
            { old, new -> when {
                old == null -> "Point added: ${new?.title.orEmpty()}"
                new == null -> "Point deleted: ${old.title}"
                else -> "Point updated: ${new.title}"
            } }
        )
        reconcile(
            context,
            before.placements.associateBy(TopicPlacement::id),
            after.placements.associateBy(TopicPlacement::id),
            DeltaEntityKind.TOPIC_PLACEMENT,
            { "topic-placement:$it" },
            ::placementPayload,
            { old, new ->
                val item = (new ?: old)?.itemId?.let { id ->
                    after.items.firstOrNull { it.id == id } ?: before.items.firstOrNull { it.id == id }
                }
                val title = item?.title ?: "Topic point"
                when {
                    old == null -> "Point placed: $title"
                    new == null -> "Placement deleted: $title"
                    old.important != new.important -> if (new.important) "Starred: $title" else "Unstarred: $title"
                    old.color != new.color -> "Highlight changed: $title → ${new.color}"
                    old.groupId != new.groupId -> "Point moved: $title"
                    old.order != new.order -> "Point reordered: $title"
                    else -> "Placement updated: $title"
                }
            }
        )

        val legendKeys = before.colorLegend.keys + after.colorLegend.keys
        legendKeys.forEach { color ->
            val old = before.colorLegend[color]
            val new = after.colorLegend[color]
            val entityId = "topic-legend:${color.uppercase()}"
            when {
                new == null && old != null -> recordDelete(
                    context,
                    entityId,
                    DeltaEntityKind.TOPIC_LEGEND,
                    summary = "Colour legend removed: $color"
                )
                new != null && new != old -> recordPayload(
                    context,
                    entityId,
                    DeltaEntityKind.TOPIC_LEGEND,
                    JSONObject().put("color", color.uppercase()).put("meaning", new).toString(),
                    summary = "Colour legend updated: $color"
                )
            }
        }

        val oldAttachments = before.items.filter { it.type == TopicLibraryRepository.TYPE_ATTACHMENT }
            .associateBy(TopicItem::id)
        val newAttachments = after.items.filter { it.type == TopicLibraryRepository.TYPE_ATTACHMENT }
            .associateBy(TopicItem::id)
        (oldAttachments.keys + newAttachments.keys).forEach { itemId ->
            val old = oldAttachments[itemId]
            val new = newAttachments[itemId]
            val entityId = "attachment:$itemId"
            if (new == null && old != null) {
                recordDelete(context, entityId, DeltaEntityKind.ATTACHMENT, old.target)
            } else if (new != null && (old == null || old.target != new.target)) {
                val path = new.target ?: return@forEach
                recordFile(
                    context,
                    entityId,
                    DeltaEntityKind.ATTACHMENT,
                    File(context.filesDir, "topic_library/$path"),
                    "topic_library/$path"
                )
            }
        }
    }

    /**
     * Creates a complete baseline for upgraded installations and catches file changes made
     * outside a normal repository mutation path. Safe to call repeatedly: unchanged hashes
     * do not create new revisions.
     */
    @Synchronized
    fun reconcileLocalSnapshot(context: Context, library: TopicLibrary) {
        recordTopicLibraryDiff(context, TopicLibrary(), library)

        val desiredFileIds = mutableSetOf<String>()
        val voiceFolder = File(context.filesDir, "voice_notes")
        voiceFolder.listFiles().orEmpty().filter(File::isFile).forEach { file ->
            val base = file.nameWithoutExtension
            val (entityId, kind) = when (file.extension.lowercase()) {
                "m4a", "wav" -> "recording-audio:$base" to DeltaEntityKind.RECORDING_AUDIO
                "json" -> "recording-metadata:$base" to DeltaEntityKind.RECORDING_METADATA
                "txt" -> "transcript:$base" to DeltaEntityKind.TRANSCRIPT
                else -> return@forEach
            }
            desiredFileIds += entityId
            recordFile(context, entityId, kind, file, "recordings/${file.name}")
        }

        library.items.filter { it.type == TopicLibraryRepository.TYPE_ATTACHMENT }.forEach { item ->
            val relative = item.target ?: return@forEach
            val entityId = "attachment:${item.id}"
            desiredFileIds += entityId
            recordFile(
                context,
                entityId,
                DeltaEntityKind.ATTACHMENT,
                File(context.filesDir, "topic_library/$relative"),
                "topic_library/$relative"
            )
        }

        read(context).map(Entry::revision)
            .filter { revision ->
                revision.kind in setOf(
                    DeltaEntityKind.RECORDING_AUDIO,
                    DeltaEntityKind.RECORDING_METADATA,
                    DeltaEntityKind.TRANSCRIPT,
                    DeltaEntityKind.ATTACHMENT
                ) && revision.operation == DeltaOperation.UPSERT &&
                    revision.entityId !in desiredFileIds &&
                    !PhoneMediaStorage.keepRevisionForMissingFile(context, revision)
            }
            .forEach { missing ->
                recordDelete(context, missing.entityId, missing.kind, missing.relativePath)
            }
    }

    private fun <T> reconcile(
        context: Context,
        before: Map<String, T>,
        after: Map<String, T>,
        kind: DeltaEntityKind,
        entityId: (String) -> String,
        payload: (T) -> String,
        summary: (T?, T?) -> String
    ) {
        (before.keys + after.keys).forEach { id ->
            val old = before[id]
            val new = after[id]
            when {
                new == null && old != null -> recordDelete(
                    context, entityId(id), kind, summary = summary(old, null)
                )
                new != null && (old == null || payload(old) != payload(new)) ->
                    recordPayload(
                        context, entityId(id), kind, payload(new), summary = summary(old, new)
                    )
            }
        }
    }

    private fun record(
        context: Context,
        entityId: String,
        kind: DeltaEntityKind,
        operation: DeltaOperation,
        relativePath: String?,
        sizeBytes: Long?,
        sha256: String?,
        payloadJson: String?,
        summary: String?
    ): DeltaEntityRevision? {
        val current = read(context).toMutableList()
        val previousIndex = current.indexOfFirst { it.revision.entityId == entityId }
        val previous = current.getOrNull(previousIndex)?.revision
        if (previous != null &&
            previous.kind == kind &&
            previous.operation == operation &&
            previous.relativePath == relativePath &&
            previous.sizeBytes == sizeBytes &&
            previous.sha256 == sha256 &&
            previous.payloadJson == payloadJson
        ) return null
        val previousPayload = previous?.payloadJson
        if (kind == DeltaEntityKind.TOPIC_GROUP && operation == DeltaOperation.UPSERT &&
            previous?.kind == kind && previous.operation == operation && previous.relativePath == relativePath &&
            previousPayload != null &&
            previous.sizeBytes == previousPayload.toByteArray(Charsets.UTF_8).size.toLong() &&
            previous.sha256 == DeltaContentHash.sha256(previousPayload) &&
            equivalentTopicFolderPayload(previousPayload, payloadJson)
        ) return null

        val revision = DeltaEntityRevision(
            entityId = entityId,
            kind = kind,
            revisionId = UUID.randomUUID().toString(),
            parentRevisionId = previous?.revisionId,
            ancestorRevisionIds = previous?.let {
                listOf(it.revisionId) + it.ancestorRevisionIds
            }.orEmpty().distinct(),
            modifiedAtEpochMs = System.currentTimeMillis(),
            deviceId = SyncRevisionStore.deviceId(context),
            deviceName = SyncRevisionStore.deviceName(),
            deviceType = "ANDROID",
            operation = operation,
            relativePath = relativePath,
            sizeBytes = sizeBytes,
            sha256 = sha256,
            payloadJson = payloadJson
        )
        val entry = Entry(revision, pendingUpload = true, summary = summary)
        if (previousIndex >= 0) current[previousIndex] = entry else current += entry
        write(context, current)
        return revision
    }

    internal fun decode(text: String): List<Entry> = runCatching {
        decodeEntries(JSONObject(text).optJSONArray("entries") ?: JSONArray(), strict = false)
    }.getOrDefault(emptyList())

    internal fun decodeCloudIndex(text: String): List<Entry> =
        decodeEntries(JSONObject(text).getJSONArray("entries"), strict = true)

    internal fun cloudMovedGroupIds(local: List<Entry>, remote: List<Entry>): Set<String> {
        val localGroups = local.filter { it.revision.kind == DeltaEntityKind.TOPIC_GROUP }
            .associateBy { it.revision.entityId }
        return remote.mapNotNullTo(mutableSetOf()) { entry ->
            val incoming = entry.revision
            if (incoming.kind != DeltaEntityKind.TOPIC_GROUP || incoming.operation != DeltaOperation.UPSERT) {
                return@mapNotNullTo null
            }
            val previous = localGroups[incoming.entityId]?.revision ?: return@mapNotNullTo null
            if (previous.operation != DeltaOperation.UPSERT ||
                (incoming.parentRevisionId != previous.revisionId &&
                    previous.revisionId !in incoming.ancestorRevisionIds)
            ) {
                return@mapNotNullTo null
            }
            val before = previous.payloadJson?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?: return@mapNotNullTo null
            val after = incoming.payloadJson?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?: return@mapNotNullTo null
            incoming.entityId.substringAfter(':').takeIf {
                before.nullableString("parentId") != after.nullableString("parentId")
            }
        }
    }

    private fun decodeEntries(array: JSONArray, strict: Boolean): List<Entry> {
        val entityIds = mutableSetOf<String>()
        return buildList {
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index)
                val revision = json?.optJSONObject("revision")?.let(::revisionFromJson)
                if (strict) require(revision != null && entityIds.add(revision.entityId))
                if (json == null || revision == null) continue
                add(
                    Entry(
                        revision,
                        json.optBoolean("pendingUpload", false),
                        json.nullableString("summary")
                    )
                )
            }
        }
    }

    internal fun encode(entries: List<Entry>): String = JSONObject()
        .put("schemaVersion", SCHEMA_VERSION)
        .put("entries", JSONArray(entries.map(::entryToJson)))
        .toString(2)

    private fun read(context: Context): List<Entry> = runCatching {
        val file = journalFile(context)
        if (!file.exists()) return@runCatching emptyList()
        decode(file.readText())
    }.getOrDefault(emptyList())

    private fun write(context: Context, entries: List<Entry>) {
        val bytes = encode(entries).toByteArray(Charsets.UTF_8)
        DeviceStorage.writeAtomically(journalFile(context), bytes.size.toLong(), keepReserve = false) {
            it.write(bytes)
        }
        mutableChangeVersion.value += 1
    }

    private fun journalFile(context: Context) = File(context.filesDir, "sync/$FILE_NAME")

    private fun entryToJson(entry: Entry): JSONObject = JSONObject()
        .put("pendingUpload", entry.pendingUpload)
        .put("summary", entry.summary ?: JSONObject.NULL)
        .put("revision", revisionToJson(entry.revision))

    private fun revisionToJson(value: DeltaEntityRevision): JSONObject = JSONObject()
        .put("entityId", value.entityId)
        .put("kind", value.kind.name)
        .put("revisionId", value.revisionId)
        .put("parentRevisionId", value.parentRevisionId ?: JSONObject.NULL)
        .put("ancestorRevisionIds", JSONArray(value.ancestorRevisionIds))
        .put("modifiedAtEpochMs", value.modifiedAtEpochMs)
        .put("deviceId", value.deviceId)
        .put("deviceName", value.deviceName)
        .put("deviceType", value.deviceType)
        .put("operation", value.operation.name)
        .put("relativePath", value.relativePath ?: JSONObject.NULL)
        .put("sizeBytes", value.sizeBytes ?: JSONObject.NULL)
        .put("sha256", value.sha256 ?: JSONObject.NULL)
        .put("payloadJson", value.payloadJson ?: JSONObject.NULL)

    private fun revisionFromJson(json: JSONObject): DeltaEntityRevision? = runCatching {
        DeltaEntityRevision(
            entityId = json.getString("entityId"),
            kind = DeltaEntityKind.valueOf(json.getString("kind")),
            revisionId = json.getString("revisionId"),
            parentRevisionId = json.nullableString("parentRevisionId"),
            ancestorRevisionIds = json.optJSONArray("ancestorRevisionIds")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    array.optString(index).takeIf(String::isNotBlank)
                }
            }.orEmpty(),
            modifiedAtEpochMs = json.getLong("modifiedAtEpochMs"),
            deviceId = json.getString("deviceId"),
            deviceName = json.optString("deviceName", "Unknown device"),
            deviceType = json.optString("deviceType", "UNKNOWN"),
            operation = DeltaOperation.valueOf(json.getString("operation")),
            relativePath = json.nullableString("relativePath"),
            sizeBytes = if (json.isNull("sizeBytes")) null else json.optLong("sizeBytes"),
            sha256 = json.nullableString("sha256"),
            payloadJson = json.nullableString("payloadJson")
        )
    }.getOrNull()

    private fun JSONObject.nullableString(key: String): String? =
        if (has(key) && !isNull(key)) optString(key).takeIf(String::isNotBlank) else null

    private fun groupPayload(value: TopicGroup): String = JSONObject()
        .put("id", value.id)
        .put("name", value.name)
        .put("parentId", value.parentId ?: JSONObject.NULL)
        .put("order", value.order)
        .put("copiedFromPath", value.copiedFromPath)
        .toString()

    private fun itemPayload(value: TopicItem): String = JSONObject()
        .put("id", value.id)
        .put("type", value.type)
        .put("title", value.title)
        .put("text", value.text ?: JSONObject.NULL)
        .put("target", value.target ?: JSONObject.NULL)
        .put("createdAt", value.createdAt)
        .put("additionalNotes", value.additionalNotes ?: JSONObject.NULL)
        .put("richText", value.richText ?: JSONObject.NULL)
        .toString()

    private fun placementPayload(value: TopicPlacement): String = JSONObject()
        .put("id", value.id)
        .put("groupId", value.groupId)
        .put("itemId", value.itemId)
        .put("order", value.order)
        .put("important", value.important)
        .put("color", value.color)
        .toString()
}
