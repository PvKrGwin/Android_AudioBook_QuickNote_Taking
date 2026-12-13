package com.praveen.ridernotes.cloud

import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.CloudRepairRequest
import com.praveen.ridernotes.common.isPcTextNoteMarker
import com.praveen.ridernotes.common.topic.TopicFolderNode
import com.praveen.ridernotes.common.topic.TopicFolderTree

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Provider-neutral delta transport layered on top of the portable full-backup checkpoint.
 * Ordinary sync changes only the canonical index and missing content-addressed objects.
 */
internal class CloudRevisionNotReady(message: String) : IOException(message)

internal class CloudRecordingUnavailable(val relativePath: String, message: String) : IOException(message)

object DeltaCloudTransport {
    const val INDEX_FILE = "RiderNotes_Delta_Index.json"
    const val OBJECT_DIRECTORY = "RiderNotes_Delta_Objects"
    internal const val REPAIR_REQUEST_FILE = "RiderNotes_Repair_Request.json"
    const val FULL_BACKUP_NAME = "RiderNotes_Full_Backup.zip"
    private val checksumSink = object : OutputStream() {
        override fun write(value: Int) = Unit
        override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
    }

    data class Stats(
        val uploadedObjects: Int,
        val unchangedObjects: Int,
        val checkpointUploads: Int,
        val indexSha256: String? = null,
        internal val retiredCheckpointObjects: List<DocumentFile> = emptyList()
    )

    fun upload(
        context: Context,
        destinations: List<Pair<CloudSyncManager.Destination, DocumentFile>>,
        checkpoint: File?
    ): Stats {
        val entries = uploadEntries(context, checkpoint)
        var uploaded = 0
        var unchanged = 0
        var checkpoints = 0
        destinations.forEach { (_, root) ->
            val stats = uploadDestination(context, root, checkpoint, entries)
            uploaded += stats.uploadedObjects
            unchanged += stats.unchangedObjects
            checkpoints += stats.checkpointUploads
        }
        acknowledgeUploaded(context, entries)
        return Stats(uploaded, unchanged, checkpoints)
    }

    /**
     * Writes one destination without acknowledging the shared local journal. The worker uses
     * this operation so the authoritative upload and the mirror can report independent results.
     */
    fun uploadDestination(
        context: Context,
        root: DocumentFile,
        checkpoint: File?,
        entries: List<DeltaChangeJournal.Entry> = uploadEntries(context, checkpoint),
        checkCanContinue: () -> Unit = {},
        publishRevision: CloudRevision? = null,
        beforePublish: (String) -> Unit = {},
        previousEntries: List<DeltaChangeJournal.Entry> = emptyList(),
        timings: CloudUploadTimings? = null
    ): Stats {
        val canonical = entries.map { it.copy(pendingUpload = false) }
        val indexText = DeltaChangeJournal.encode(canonical)
        val indexHash = DeltaContentHash.sha256(indexText)
        var uploaded = 0
        var unchanged = 0

        checkCanContinue()
        check(checkpoint != null || root.findFile(FULL_BACKUP_NAME)?.isFile == true) {
            "Cloud has no full checkpoint; create a fresh full backup first"
        }
        val usingFreshCheckpoint = checkpoint != null
        if (checkpoint != null) verifyCheckpointContent(checkpoint, canonical, checkCanContinue)
        val objects = root.findFile(OBJECT_DIRECTORY)
            ?: root.createDirectory(OBJECT_DIRECTORY)
            ?: error("Could not create $OBJECT_DIRECTORY")
        val objectListing by lazy(LazyThreadSafetyMode.NONE) {
            if (timings == null) CloudDirectorySnapshot.query(context, objects.uri)
            else timings.measure(CloudUploadTimings.Phase.CHECKING) { CloudDirectorySnapshot.query(context, objects.uri) }
        }
        val retired = if (usingFreshCheckpoint && publishRevision != null && previousEntries.isNotEmpty()) {
            val names = retiredCheckpointObjectNames(previousEntries, canonical)
            if (names.isEmpty()) emptyList() else objectListing.entries.filter { it.name in names && it.isFile }
                .mapNotNull { DocumentFile.fromSingleUri(context, it.uriIn(objects.uri)) }
        } else emptyList()
        val writtenObjectNames = mutableSetOf<String>()
        entries.asSequence()
            .filter(DeltaChangeJournal.Entry::pendingUpload)
            .map(DeltaChangeJournal.Entry::revision)
            .filter {
                it.operation == DeltaOperation.UPSERT &&
                    it.sha256 != null && it.relativePath != null
            }
            .forEach { revision ->
                if (usingFreshCheckpoint) {
                    unchanged += 1
                    return@forEach
                }
                checkCanContinue()
                val objectName = objectName(revision)
                if (!writtenObjectNames.add(objectName)) {
                    unchanged += 1
                    return@forEach
                }
                val existing = objectListing.file(objectName)?.uriIn(objects.uri)
                if (existing != null) {
                    fun verifyExisting() = requireNotNull(context.contentResolver.openInputStream(existing)) {
                        "Cloud file is unavailable: ${revision.relativePath}. Retry when the provider is ready."
                    }.use { copyMatchingObject(it, checksumSink, revision, checkCanContinue) }
                    val matching = if (timings == null) verifyExisting()
                        else timings.measure(CloudUploadTimings.Phase.VERIFYING, ::verifyExisting)
                    if (matching) {
                        unchanged += 1
                        return@forEach
                    }
                    checkCanContinue()
                }
                val local = localFile(context, revision)
                    ?: error("Local delta file is missing: ${revision.relativePath}")
                check(local.length() == revision.sizeBytes) {
                    "Local file changed during upload: ${revision.relativePath}. Retry to sync the newer file."
                }
                CloudFilePublication.publish(
                    context, objects, listOf(
                        CloudFilePublication.Source(objectName, "application/octet-stream", revision.sizeBytes, revision.sha256) {
                            local.inputStream()
                        }
                    ), checkCanContinue = checkCanContinue, timings = timings
                )
                uploaded += 1
            }
        // Stage and verify the whole publication before renaming any old canonical file.
        // The index hash also makes readers wait during a provider's non-atomic rename window.
        val publication = buildList {
            add(CloudFilePublication.Source(INDEX_FILE, "application/json") {
                indexText.byteInputStream(Charsets.UTF_8)
            })
            if (checkpoint != null) {
                add(CloudFilePublication.Source(FULL_BACKUP_NAME, "application/zip", checkpoint.length()) {
                    checkpoint.inputStream()
                })
            }
            if (publishRevision != null) {
                val state = SyncRevisionStore.toJson(publishRevision.copy(deltaIndexSha256 = indexHash)).toString(2)
                add(CloudFilePublication.Source(SyncRevisionStore.REMOTE_STATE_FILE, "application/json") {
                    state.byteInputStream(Charsets.UTF_8)
                })
            }
        }
        CloudFilePublication.publish(
            context, root, publication, beforePublish,
            timings = timings, checkCanContinue = checkCanContinue
        )
        // The worker may compact only after confirming the verified checkpoint is current.
        return Stats(uploaded, unchanged, if (usingFreshCheckpoint) 1 else 0, indexHash, retired)
    }

    private fun verifyCheckpointContent(
        checkpoint: File,
        entries: List<DeltaChangeJournal.Entry>,
        checkCanContinue: () -> Unit
    ) = ZipFile(checkpoint).use { zip ->
        entries.asSequence().map(DeltaChangeJournal.Entry::revision)
            .filter { it.operation == DeltaOperation.UPSERT && it.relativePath != null }
            .forEach { revision ->
                val path = requireNotNull(revision.relativePath)
                val entry = zip.getEntry(archivePath(path))
                val verified = entry != null && !entry.isDirectory && zip.getInputStream(entry).use {
                    copyMatchingObject(it, checksumSink, revision, checkCanContinue)
                }
                check(verified) { "The fresh backup could not verify $path. Your local changes are still pending." }
            }
    }

    internal fun retiredCheckpointObjectNames(
        previous: List<DeltaChangeJournal.Entry>,
        current: List<DeltaChangeJournal.Entry>
    ): Set<String> {
        val activeHashes = current.map(DeltaChangeJournal.Entry::revision)
            .filter { it.operation == DeltaOperation.UPSERT }.mapNotNullTo(mutableSetOf()) { it.sha256 }
        val currentById = current.associate { it.revision.entityId to it.revision }
        return previous.map(DeltaChangeJournal.Entry::revision).mapNotNullTo(mutableSetOf()) { old ->
            if (old.operation != DeltaOperation.UPSERT || old.relativePath == null ||
                old.sha256 == null || old.sha256 in activeHashes
            ) return@mapNotNullTo null
            val next = currentById[old.entityId] ?: return@mapNotNullTo null
            objectName(old).takeIf {
                next.parentRevisionId == old.revisionId || old.revisionId in next.ancestorRevisionIds
            }
        }
    }

    /** A checkpoint and its published index must describe the same journal snapshot. */
    internal fun uploadEntries(context: Context, checkpoint: File?): List<DeltaChangeJournal.Entry> =
        if (checkpoint == null) DeltaChangeJournal.entries(context) else ZipFile(checkpoint).use { zip ->
            val entry = zip.getEntry(DeltaChangeJournal.FILE_NAME)
            if (entry == null) emptyList() else zip.getInputStream(entry).bufferedReader().use {
                DeltaChangeJournal.decodeCloudIndex(it.readText())
            }
        }

    internal fun acknowledgeUploaded(context: Context, entries: List<DeltaChangeJournal.Entry>) {
        DeltaChangeJournal.acknowledge(
            context,
            entries.filter(DeltaChangeJournal.Entry::pendingUpload)
                .mapTo(mutableSetOf()) { it.revision.revisionId }
        )
    }

    /** Verifies that a destination's canonical index describes the current local revision set. */
    fun indexMatches(context: Context, root: DocumentFile): Boolean {
        val index = root.findFile(INDEX_FILE) ?: return false
        val remoteText = context.contentResolver.openInputStream(index.uri)
            ?.bufferedReader()?.use { it.readText() }
            ?: return false
        val remote = DeltaChangeJournal.decode(remoteText)
        val local = DeltaChangeJournal.entries(context)
            .map { it.copy(pendingUpload = false) }
        return remote == local
    }

    internal fun readPublishedIndex(
        context: Context,
        root: DocumentFile,
        revision: CloudRevision?
    ): List<DeltaChangeJournal.Entry>? {
        val document = root.findFile(INDEX_FILE)
        if ((document == null || revision == null) &&
            root.listFiles().any { it.name?.let(CloudFilePublication::isTransactionFile) == true }
        ) {
            throw CloudRevisionNotReady("A cloud publication is incomplete. Wait for the provider, then retry.")
        }
        if (document == null && revision?.deltaIndexSha256 == null) return null
        val text = document?.let { context.contentResolver.openInputStream(it.uri) }
            ?.bufferedReader()?.use { it.readText() }
            ?: throw CloudRevisionNotReady("The cloud change index is not available yet. Wait for Drive to finish syncing, then retry.")
        return parsePublishedIndex(text, revision?.deltaIndexSha256)
    }

    internal fun parsePublishedIndex(text: String, expectedHash: String?): List<DeltaChangeJournal.Entry> {
        if (expectedHash != null && DeltaContentHash.sha256(text) != expectedHash) {
            throw CloudRevisionNotReady("The matching cloud change index is still syncing. Wait for Drive to finish, then retry.")
        }
        return try {
            DeltaChangeJournal.decodeCloudIndex(text)
        } catch (_: Exception) {
            throw CloudRevisionNotReady("The cloud change index is incomplete. Wait for Drive to finish syncing, then retry.")
        }
    }

    internal fun readPreviewMetadata(context: Context, objects: DocumentFile, revision: DeltaEntityRevision): JSONObject? {
        val size = revision.sizeBytes?.takeIf { it in 1..262_144 } ?: return null
        val file = objects.findFile(objectName(revision)) ?: return null
        val input = context.contentResolver.openInputStream(file.uri) ?: return null
        val bytes = ByteArray(size.toInt())
        val complete = java.io.DataInputStream(input).use {
            it.readFully(bytes)
            it.read() == -1
        }
        val text = bytes.toString(Charsets.UTF_8)
        if (!complete || DeltaContentHash.sha256(text) != revision.sha256) return null
        return JSONObject(text)
    }

    internal fun overlayRemoteOnBackup(
        context: Context,
        root: DocumentFile,
        backup: File,
        revision: CloudRevision?,
        entries: List<DeltaChangeJournal.Entry>?,
        keepEvictedMedia: Boolean = false,
        downloadedRecordings: Map<String, Uri> = emptyMap()
    ): File {
        if (entries == null) return backup
        val tempRoot = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "delta-overlay-").toFile()
        try {
            ZipInputStream(backup.inputStream().buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val target = File(tempRoot, entry.name).canonicalFile
                    require(target.path.startsWith(tempRoot.canonicalPath + File.separator))
                    if (!entry.isDirectory) {
                        DeviceStorage.writeAtomically(target, entry.size.takeIf { it >= 0L }) { zip.copyTo(it) }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            applyTopicPayloads(tempRoot, entries.map(DeltaChangeJournal.Entry::revision))
            applyFileObjects(
                context, root, tempRoot, entries.map(DeltaChangeJournal.Entry::revision),
                keepEvictedMedia, downloadedRecordings, revision?.revisionId
            )
            File(tempRoot, DeltaChangeJournal.FILE_NAME).writeText(
                DeltaChangeJournal.encode(entries.map { it.copy(pendingUpload = false) })
            )
            revision?.let {
                File(tempRoot, SyncRevisionStore.MANIFEST_FILE)
                    .writeText(SyncRevisionStore.toJson(it).toString(2))
            }
            DeviceStorage.writeAtomically(backup) { output ->
                ZipOutputStream(output.buffered()).use { zip ->
                    tempRoot.walkTopDown().filter(File::isFile).forEach { file ->
                        zip.putNextEntry(ZipEntry(file.relativeTo(tempRoot).invariantSeparatorsPath))
                        file.inputStream().buffered().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            return backup
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun applyTopicPayloads(root: File, revisions: List<DeltaEntityRevision>) {
        val topicKinds = setOf(
            DeltaEntityKind.TOPIC_GROUP,
            DeltaEntityKind.TOPIC_ITEM,
            DeltaEntityKind.TOPIC_PLACEMENT,
            DeltaEntityKind.TOPIC_LEGEND
        )
        if (revisions.none { it.kind in topicKinds }) return
        val active = revisions.filter { it.operation == DeltaOperation.UPSERT }
        val groups = active.filter { it.kind == DeltaEntityKind.TOPIC_GROUP }
            .mapNotNull { it.payloadJson?.let(::JSONObject) }
            .sortedBy { it.optInt("order") }
        val displaced = TopicFolderTree.displacedRoots(groups.map {
            TopicFolderNode(
                it.getString("id"), it.getString("name"),
                it.optString("parentId").takeIf(String::isNotBlank), it.optInt("order")
            )
        })
        groups.filter { it.getString("id") in displaced }.forEach { it.remove("parentId") }
        val items = active.filter { it.kind == DeltaEntityKind.TOPIC_ITEM }
            .mapNotNull { it.payloadJson?.let(::JSONObject) }
        val placements = active.filter { it.kind == DeltaEntityKind.TOPIC_PLACEMENT }
            .mapNotNull { it.payloadJson?.let(::JSONObject) }
            .sortedBy { it.optInt("order") }
        val legends = active.filter { it.kind == DeltaEntityKind.TOPIC_LEGEND }
            .mapNotNull { it.payloadJson?.let(::JSONObject) }
        val library = JSONObject()
            .put("version", 2)
            .put("groups", JSONArray(groups))
            .put("items", JSONArray(items))
            .put("placements", JSONArray(placements))
            .put("colorLegend", JSONObject().apply {
                legends.forEach { put(it.optString("color"), it.optString("meaning")) }
            })
        File(root, "library.json").writeText(library.toString(2))
    }

    private fun applyFileObjects(
        context: Context,
        cloudRoot: DocumentFile,
        extractedRoot: File,
        revisions: List<DeltaEntityRevision>,
        keepEvictedMedia: Boolean,
        downloadedRecordings: Map<String, Uri>,
        cloudRevisionId: String?
    ) {
        val objects = cloudRoot.findFile(OBJECT_DIRECTORY)
        val alternateRoots = CloudSyncManager.configuredDestinations(context).mapNotNull { (destination, _) ->
            runCatching { CloudSyncManager.destinationDocument(context, destination) }.getOrNull()
        }.filter { it.uri != cloudRoot.uri }.distinctBy { it.uri }
        val activeTargets = revisions.asSequence().filter { it.operation == DeltaOperation.UPSERT }
            .mapNotNull { it.relativePath }.map { File(extractedRoot, archivePath(it)).canonicalFile }.toSet()
        revisions.filter { it.relativePath != null }.forEach { revision ->
            val path = revision.relativePath ?: return@forEach
            val target = File(extractedRoot, archivePath(path)).canonicalFile
            require(target.path.startsWith(extractedRoot.canonicalPath + File.separator))
            if (revision.operation == DeltaOperation.DELETE) {
                if (target !in activeTargets) target.delete()
                return@forEach
            }
            if (keepEvictedMedia && PhoneMediaStorage.wasEvicted(context, revision)) {
                target.delete()
                return@forEach
            }
            if (objectMatches(target, revision)) {
                return@forEach
            }
            // Metadata and transcripts may already exist on the phone as well as recordings.
            // Reuse only the exact published bytes, never an unverified local edit.
            if (restoreFileLocally(target, revision, localFile(context, revision))) return@forEach
            val selected = downloadedRecordings[path].takeIf {
                revision.kind == DeltaEntityKind.RECORDING_AUDIO
            }
            val name = objectName(revision)
            var copied = false
            // Retry provider lookup and reopen the stream: a cached URI can resolve to stale
            // bytes or a file that has not finished arriving. Do not retry a user-picked file.
            for (attempt in 0 until (if (selected == null) 3 else 1)) {
                if (attempt > 0) Thread.sleep(if (attempt == 1) 250L else 750L)
                val source = selected ?: findPublishedObject(
                    context, cloudRoot, objects, name, refresh = attempt > 0
                )
                val input = source?.let {
                    runCatching { context.contentResolver.openInputStream(it) }.getOrNull()
                } ?: continue
                try {
                    input.use {
                        DeviceStorage.writeAtomically(target, revision.sizeBytes) { output ->
                            if (!copyMatchingObject(it, output, revision)) throw LocalRecordingMismatch()
                        }
                    }
                    copied = true
                    break
                } catch (_: LocalRecordingMismatch) {
                    // The staged write is discarded; retry the provider, not the live library.
                } catch (error: IOException) {
                    if (DeviceStorage.isFull(error)) throw error
                    // A temporarily unreadable provider stream can be reopened on the next attempt.
                } catch (_: SecurityException) {
                    // A stale document URI may lose permission; refresh the provider listing.
                }
            }
            // Preserve the authoritative revision/index. Only immutable bytes with
            // exactly its size and checksum may come from an alternate cloud.
            if (!copied && selected == null) {
                copied = alternateRoots.any { root ->
                    copyVerifiedFromCloud(context, root, revision, target)
                }
            }
            if (!copied) {
                val repairRequested = selected == null &&
                    requestPcRepair(context, cloudRoot, cloudRevisionId, revision)
                throw unavailableFile(revision, selected != null, repairRequested)
            }
        }
    }

    internal fun restoreRecordingLocally(target: File, revision: DeltaEntityRevision, local: File?): Boolean =
        restoreFileLocally(target, revision, local)

    internal fun restoreFileLocally(target: File, revision: DeltaEntityRevision, local: File?): Boolean {
        if (revision.kind == DeltaEntityKind.RECORDING_AUDIO &&
            isPcTextNoteMarker(revision.relativePath, revision.sizeBytes, revision.sha256)
        ) {
            DeviceStorage.writeAtomically(target, 0L) {}
            return true
        }
        if (local == null || !local.isFile || local.length() != revision.sizeBytes) return false
        // Verify the exact bytes staged for restore in case a local file changes during this copy.
        return try {
            DeviceStorage.writeAtomically(target, revision.sizeBytes) { output ->
                local.inputStream().use { input ->
                    if (!copyMatchingObject(input, output, revision)) throw LocalRecordingMismatch()
                }
            }
            true
        } catch (_: LocalRecordingMismatch) {
            false
        } catch (error: IOException) {
            if (DeviceStorage.isFull(error)) throw error
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private class LocalRecordingMismatch : IOException()

    private fun objectMatches(file: File, revision: DeltaEntityRevision): Boolean =
        file.isFile && file.length() == revision.sizeBytes &&
            DeltaContentHash.sha256(file) == revision.sha256

    private fun findPublishedObject(
        context: Context,
        root: DocumentFile,
        objects: DocumentFile?,
        name: String,
        refresh: Boolean = false
    ): Uri? {
        if (!refresh) objects?.findFile(name)?.let { return it.uri }
        val resolver = context.contentResolver
        runCatching { resolver.refresh(root.uri, null, null) }
        val folder = root.findFile(OBJECT_DIRECTORY) ?: objects ?: return null
        runCatching { resolver.refresh(folder.uri, null, null) }
        return runCatching {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(
                folder.uri, DocumentsContract.getDocumentId(folder.uri)
            )
            val columns = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            )
            resolver.query(children, columns, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == name) {
                        return@use DocumentsContract.buildDocumentUriUsingTree(folder.uri, cursor.getString(0))
                    }
                }
                null
            }
        }.getOrNull() ?: folder.findFile(name)?.uri
    }

    /**
     * Read a content-addressed object or a matching entry in a linked checkpoint.
     * The caller selects the expected revision; no alternate manifest is accepted.
     */
    internal fun copyVerifiedFromCloud(
        context: Context, root: DocumentFile, revision: DeltaEntityRevision, target: File
    ): Boolean {
        fun copyVerified(input: java.io.InputStream): Boolean = try {
            DeviceStorage.writeAtomically(target, revision.sizeBytes) { output ->
                if (!copyMatchingObject(input, output, revision)) throw LocalRecordingMismatch()
            }
            true
        } catch (_: LocalRecordingMismatch) {
            false
        }
        try {
            val objectUri = findPublishedObject(context, root, root.findFile(OBJECT_DIRECTORY), objectName(revision), true)
            if (objectUri != null) {
                val copied = runCatching {
                    context.contentResolver.openInputStream(objectUri)?.use(::copyVerified) == true
                }.getOrElse { error ->
                    if (DeviceStorage.isFull(error)) throw error
                    false
                }
                if (copied) return true
            }
            val path = revision.relativePath ?: return false
            val zip = root.findFile(FULL_BACKUP_NAME) ?: return false
            val input = context.contentResolver.openInputStream(zip.uri) ?: return false
            return ZipInputStream(input.buffered()).use { archive ->
                val wanted = archivePath(path)
                var entry = archive.nextEntry
                while (entry != null && entry.name != wanted) entry = archive.nextEntry
                entry != null && !entry.isDirectory && copyVerified(archive)
            }
        } catch (error: Exception) {
            if (DeviceStorage.isFull(error)) throw error
            return false
        }
    }

    /**
     * A request does not accept a revision or upload phone data. It asks any
     * linked device to re-stage the exact immutable object in the published index.
     */
    private fun requestPcRepair(
        context: Context,
        root: DocumentFile,
        cloudRevisionId: String?,
        revision: DeltaEntityRevision
    ): Boolean {
        val hash = revision.sha256 ?: return false
        val path = revision.relativePath ?: return false
        val size = revision.sizeBytes ?: return false
        if (cloudRevisionId.isNullOrBlank()) return false
        return runCatching {
            val request = CloudRepairRequest.create(
                SyncRevisionStore.deviceId(context), cloudRevisionId, path, hash, size
            )
            if (root.findFile(request.fileName) == null) {
                writeText(context, root, request.fileName, request.encode())
            }
            true
        }.getOrDefault(false)
    }

    private fun unavailableFile(
        revision: DeltaEntityRevision,
        selected: Boolean,
        repairRequested: Boolean
    ): IOException {
        val path = requireNotNull(revision.relativePath)
        val name = path.substringAfterLast('/')
        val recovery = if (repairRequested) {
            "A repair request was written to the linked cloud folder. Keep a device with the original file online and retry after cloud sync."
        } else {
            "If the cloud is up to date, use Resend cloud file on the PC with this filename, then retry."
        }
        return if (revision.kind == DeltaEntityKind.RECORDING_AUDIO) {
            val reason = if (selected) "The selected file could not be verified for $name."
            else "Android could not read $name from the linked cloud folder."
            CloudRecordingUnavailable(path, "$reason $recovery You can also select the original downloaded recording and retry.")
        } else {
            CloudRevisionNotReady("A cloud file could not be read or verified ($name). $recovery")
        }
    }

    internal fun copyMatchingObject(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        revision: DeltaEntityRevision,
        checkCanContinue: (() -> Unit)? = null
    ): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val hashing = DigestOutputStream(output, digest)
        val bytes = when (checkCanContinue) {
            null -> input.copyTo(hashing)
            else -> copyWhileUploadActive(input, hashing, checkCanContinue)
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        return bytes == revision.sizeBytes && hash == revision.sha256
    }

    internal fun localFile(context: Context, revision: DeltaEntityRevision): File? {
        val relative = revision.relativePath ?: return null
        val file = when {
            relative.startsWith("recordings/") ->
                File(context.filesDir, "voice_notes/${relative.substringAfterLast('/')}")
            relative.startsWith("topic_library/") ->
                File(context.filesDir, relative)
            else -> File(context.filesDir, relative)
        }
        return file.canonicalFile.takeIf {
            it.path.startsWith(context.filesDir.canonicalPath + File.separator) && it.isFile
        }
    }

    private fun archivePath(relativePath: String): String =
        relativePath.removePrefix("topic_library/")

    internal fun objectName(revision: DeltaEntityRevision): String {
        val extension = revision.relativePath?.substringAfterLast('.', "")
            ?.takeIf(String::isNotBlank)
        return revision.sha256.orEmpty() + extension?.let { ".$it" }.orEmpty()
    }

    internal fun writeText(context: Context, root: DocumentFile, name: String, text: String) {
        val target = root.findFile(name)?.uri ?: createFile(context, root, "application/json", name)
        context.contentResolver.openOutputStream(target, "wt").use { output ->
            requireNotNull(output)
            output.write(text.toByteArray(Charsets.UTF_8))
        }
    }

    // DocumentFile.createFile can discard the exception from the storage provider.
    internal fun createFile(context: Context, root: DocumentFile, mimeType: String, name: String): Uri =
        DocumentsContract.createDocument(context.contentResolver, root.uri, mimeType, name)
            ?: error("Could not create $name")
}
