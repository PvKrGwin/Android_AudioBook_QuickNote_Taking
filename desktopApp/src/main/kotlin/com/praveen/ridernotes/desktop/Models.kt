package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.topic.TopicFolderNode
import com.praveen.ridernotes.common.topic.TopicAttachmentFiles
import com.praveen.ridernotes.common.topic.TopicPointOrder
import com.praveen.ridernotes.common.topic.TopicPointPosition
import com.praveen.ridernotes.common.topic.TopicPointRow
import org.json.JSONObject
import java.io.File

data class DesktopTranscriptSegment(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class DesktopNote(
    val id: String,
    val title: String,
    val sourceApp: String,
    val module: String?,
    val chapter: String?,
    val author: String?,
    val recordedAtEpochMs: Long,
    val playbackPositionMs: Long?,
    val sourceUrl: String?,
    val transcriptionStatus: String,
    val transcript: String?,
    val transcriptSegments: List<DesktopTranscriptSegment>,
    val audioFile: File?,
    val topicOnly: Boolean,
    val textOnly: Boolean = false,
    val typedNote: String? = null,
    val originDeviceId: String? = null,
    val originDeviceName: String? = null,
    val originDeviceType: String? = null
)

data class SyncManifest(
    val schemaVersion: Int = 1,
    val revisionId: String,
    val parentRevisionId: String?,
    val modifiedAtEpochMs: Long,
    val deviceId: String,
    val deviceName: String,
    val deviceType: String,
    val deltaIndexSha256: String? = null
)

data class DesktopTopicGroup(
    val id: String,
    val name: String,
    val parentId: String?,
    val order: Int,
    val copiedFromPath: String? = null
)

internal fun List<DesktopTopicGroup>.folderNodes(): List<TopicFolderNode> =
    map { TopicFolderNode(it.id, it.name, it.parentId, it.order) }

data class DesktopTopicItem(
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
}

data class DesktopTopicPlacement(
    val id: String,
    val groupId: String,
    val itemId: String,
    val order: Int,
    val important: Boolean,
    val color: String,
    val updatedAt: Long = 0L,
    val position: TopicPointPosition? = null
)

data class BackupSnapshot(
    val sourceZip: File,
    val extractedRoot: File,
    val libraryRoot: File,
    val notes: List<DesktopNote>,
    val groups: List<DesktopTopicGroup>,
    val items: List<DesktopTopicItem>,
    val placements: List<DesktopTopicPlacement>,
    val colorLegend: Map<String, String>,
    val syncManifest: SyncManifest?,
    val sourceZipLastModified: Long,
    val sourceZipLength: Long
)

/** Editing a shared point updates every placement; placement edits stay local to its folder. */
internal fun BackupSnapshot.placementsByLatestEdit(
    candidates: List<DesktopTopicPlacement> = placements
): List<DesktopTopicPlacement> = pointOrder().sorted(candidates)

internal fun BackupSnapshot.pointOrder(): TopicPointOrder<DesktopTopicPlacement> {
    val itemById = items.associateBy { it.id }
    return TopicPointOrder { p ->
        val item = itemById[p.itemId]
        val created = item?.createdAt ?: 0L
        TopicPointRow(p, p.id, p.groupId, p.order, maxOf(created, item?.updatedAt ?: 0L, p.updatedAt),
            created, p.position)
    }
}

// Reuse these payloads for both the local library and cloud deltas. Omitting the
// legacy zero value avoids turning an unchanged older point into a sync edit.
internal fun DesktopTopicItem.toTopicJson(): JSONObject = JSONObject()
    .put("id", id).put("type", type).put("title", title)
    .put("text", text ?: JSONObject.NULL).put("target", target ?: JSONObject.NULL)
    .put("createdAt", createdAt)
    .put("additionalNotes", additionalNotes ?: JSONObject.NULL)
    .put("richText", richText ?: JSONObject.NULL)
    .apply { if (updatedAt > 0L) put("updatedAt", updatedAt) }
    .apply { attachmentName?.let { put("attachmentName", it) } }

internal fun DesktopTopicPlacement.toTopicJson(): JSONObject = JSONObject()
    .put("id", id).put("groupId", groupId).put("itemId", itemId)
    .put("order", order).put("important", important).put("color", color)
    .apply { if (updatedAt > 0L) put("updatedAt", updatedAt) }
    .apply { position?.writeTo(this) }
