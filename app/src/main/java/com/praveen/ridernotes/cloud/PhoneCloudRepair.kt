package com.praveen.ridernotes.cloud

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import com.praveen.ridernotes.common.CloudRepairRequest
import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.PendingDeviceNotice
import java.io.File
import java.io.OutputStream

/**
 * Serve immutable published objects from an Android device, even during a
 * pending revision conflict. This never changes the live library or journal.
 */
internal object PhoneCloudRepair {
    private fun readText(context: Context, file: DocumentFile?): String? = runCatching {
        if (file == null) return null
        context.contentResolver.openInputStream(file.uri)?.use { PendingDeviceNotice.readBounded(it) }
    }.getOrNull()

    private fun manifest(context: Context, root: DocumentFile): CloudRevision? =
        readText(context, root.findFile(SyncRevisionStore.REMOTE_STATE_FILE))?.let(SyncRevisionStore::parse)

    fun process(context: Context) {
        val mode = CloudSyncManager.mode(context)
        if (mode == CloudSyncManager.Mode.OFF || !CloudSyncManager.isNetworkReady(context, mode)) return
        val roots = CloudSyncManager.configuredDestinations(context).mapNotNull { (destination, _) ->
            runCatching { CloudSyncManager.destinationDocument(context, destination) }.getOrNull()
        }.distinctBy { it.uri }
        val self = SyncRevisionStore.deviceId(context)
        roots.forEach { root ->
            runCatching { processFolder(context, root, roots, self) }
        }
    }

    private fun processFolder(context: Context, root: DocumentFile, roots: List<DocumentFile>, self: String) {
        val requestFiles = root.listFiles().filter { CloudRepairRequest.isRequest(it.name.orEmpty()) }
        if (requestFiles.isEmpty()) return
        val head = manifest(context, root) ?: return
        if (head.deltaIndexSha256 == null) return
        val requests = requestFiles.mapNotNull { file ->
            val name = file.name ?: return@mapNotNull null
            if (!CloudRepairRequest.isRequest(name)) return@mapNotNull null
            val request = readText(context, file)?.let { CloudRepairRequest.decode(it, name) }
                ?: return@mapNotNull null
            request.takeIf { it.requesterId != self && it.revisionId == head.revisionId &&
                !it.acknowledged(readText(context, root.findFile(it.responseName))) }
        }.sortedByDescending { it.createdAt }

        if (requests.isEmpty()) return
        val entries = DeltaCloudTransport.readPublishedIndex(context, root, head) ?: return
        // Bound each pass. Failed sources leave the request available for other devices.
        var attempted = 0
        for (request in requests) {
            val revision = entries.map(DeltaChangeJournal.Entry::revision).singleOrNull {
                it.operation == DeltaOperation.UPSERT &&
                    request.matches(head.revisionId, it.relativePath, it.sha256, it.sizeBytes)
            } ?: continue
            if (attempted++ >= 8) break
            if (manifest(context, root) != head) return
            val staged = File.createTempFile("rider-repair-", ".tmp", context.cacheDir)
            try {
                val local = DeltaCloudTransport.localFile(context, revision)
                val available = DeltaCloudTransport.restoreFileLocally(staged, revision, local) ||
                    roots.filter { it.uri != root.uri }.any {
                        DeltaCloudTransport.copyVerifiedFromCloud(context, it, revision, staged)
                    } || DeltaCloudTransport.copyVerifiedFromCloud(context, root, revision, staged)
                if (!available || manifest(context, root) != head) continue
                if (request.acknowledged(readText(context, root.findFile(request.responseName)))) continue
                val directory = root.findFile(DeltaCloudTransport.OBJECT_DIRECTORY)
                    ?: root.createDirectory(DeltaCloudTransport.OBJECT_DIRECTORY) ?: continue
                val name = DeltaCloudTransport.objectName(revision)
                CloudFilePublication.publish(
                    context, directory,
                    listOf(CloudFilePublication.Source(name, "application/octet-stream", revision.sizeBytes, revision.sha256) {
                        staged.inputStream()
                    })
                ) {
                    check(manifest(context, root) == head) { "The cloud revision changed during repair." }
                }
                // A receipt means verified provider read-back, not a new cloud revision.
                val uri = directory.findFile(name)?.uri ?: continue
                val sink = object : OutputStream() {
                    override fun write(b: Int) = Unit
                    override fun write(b: ByteArray, off: Int, len: Int) = Unit
                }
                val verified = context.contentResolver.openInputStream(uri)?.use {
                    DeltaCloudTransport.copyMatchingObject(it, sink, revision)
                } == true
                if (verified && manifest(context, root) == head) {
                    DeltaCloudTransport.writeText(context, root, request.responseName, request.response(self))
                }
            } catch (error: Exception) {
                if (DeviceStorage.isFull(error)) return
                // Other devices, or a later pass, may still fulfill this request.
            } finally {
                staged.delete()
            }
        }
    }
}
