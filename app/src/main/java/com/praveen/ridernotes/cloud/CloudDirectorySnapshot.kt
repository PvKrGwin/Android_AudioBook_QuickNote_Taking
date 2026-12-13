package com.praveen.ridernotes.cloud

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract

/** Metadata read in one provider query, with no lazy per-child lookups. */
internal data class CloudDirectoryEntry(
    val documentId: String,
    val name: String,
    val mimeType: String
) {
    val isFile: Boolean get() = mimeType.isNotEmpty() && mimeType != DocumentsContract.Document.MIME_TYPE_DIR
    fun uriIn(parent: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(parent, documentId)
}

internal data class CloudDirectoryRows(val entries: List<CloudDirectoryEntry>, val loading: Boolean = false)

/** A snapshot belongs to one observation; publication boundaries must load a fresh one. */
internal class CloudDirectorySnapshot private constructor(val entries: List<CloudDirectoryEntry>) {
    private val byName = entries.groupBy(CloudDirectoryEntry::name)

    fun file(name: String): CloudDirectoryEntry? {
        val matches = byName[name].orEmpty()
        if (matches.size > 1 || matches.any { !it.isFile }) {
            throw CloudRevisionNotReady("Cloud contains an ambiguous $name. Check the linked folder before retrying.")
        }
        return matches.singleOrNull()
    }

    fun requireUnchanged(originalIds: Map<String, String?>) {
        for ((name, originalId) in originalIds) {
            if (file(name)?.documentId != originalId) {
                throw CloudRevisionNotReady("Cloud changed while staging $name. Retry against the latest backup.")
            }
        }
    }

    companion object {
        internal fun load(queryRows: () -> CloudDirectoryRows): CloudDirectorySnapshot {
            val rows = queryRows()
            if (rows.loading) throw CloudRevisionNotReady("The cloud folder listing is still loading. Wait for the provider, then retry.")
            return CloudDirectorySnapshot(rows.entries.toList())
        }

        fun query(context: Context, parent: Uri): CloudDirectorySnapshot = load {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent))
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            val cursor = context.contentResolver.query(children, projection, null, null, null)
                ?: throw CloudRevisionNotReady("The cloud folder listing is unavailable. Wait for the provider, then retry.")
            cursor.use {
                val idColumn = it.getColumnIndexOrThrow(projection[0])
                val nameColumn = it.getColumnIndexOrThrow(projection[1])
                val mimeColumn = it.getColumnIndexOrThrow(projection[2])
                val entries = buildList {
                    while (it.moveToNext()) {
                        if (it.isNull(idColumn) || it.isNull(nameColumn) || it.isNull(mimeColumn)) {
                            throw CloudRevisionNotReady("The cloud folder metadata is incomplete. Wait for the provider, then retry.")
                        }
                        add(CloudDirectoryEntry(it.getString(idColumn), it.getString(nameColumn), it.getString(mimeColumn)))
                    }
                }
                CloudDirectoryRows(entries, it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false))
            }
        }
    }
}
