package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.CloudStorageFailure
import com.praveen.ridernotes.common.CloudRepairRequest
import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.isPcTextNoteMarker
import com.praveen.ridernotes.common.topic.TopicFolderNode
import com.praveen.ridernotes.common.topic.TopicFolderTree

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Delta overlay stored beside the portable recovery ZIP in the Drive-synchronized folder. */
object DesktopDeltaCloudTransport {
    const val INDEX_FILE = "RiderNotes_Delta_Index.json"
    const val OBJECT_DIRECTORY = "RiderNotes_Delta_Objects"
    internal const val REPAIR_REQUEST_FILE = "RiderNotes_Repair_Request.json"
    internal const val REPAIR_RESPONSE_FILE = "RiderNotes_Repair_Response.json"

    data class Result(
        val uploadedObjects: Int,
        val unchangedObjects: Int,
        val secondaryMirrored: Boolean,
        val secondaryRepaired: Boolean = false,
        val secondaryError: String? = null,
        val secondaryStorageFull: Boolean = false
    )

    fun publish(
        snapshot: BackupSnapshot,
        entries: List<DesktopDeltaJournal.Entry>,
        manifest: SyncManifest,
        secondaryZip: File?,
        primaryAlreadyCurrent: Boolean = false,
        validatePrimary: () -> Unit = {},
        providerInSync: (File) -> Boolean? = { WindowsCloudFiles.placeholder(it)?.inSync }
    ): Result {
        val canonical = entries.map { it.copy(pendingUpload = false) }
        val primaryRoot = snapshot.sourceZip.absoluteFile.parentFile
            ?: error("Cloud 1 folder is unavailable")
        val primaryState = File(primaryRoot, SyncManifestCodec.SIBLING_FILE_NAME)
        val initialPrimary = BackupPublisher.readableRemoteManifest(snapshot.sourceZip.absoluteFile)
        val primaryStats = if (primaryAlreadyCurrent) {
            validatePrimary()
            0 to 0
        } else {
            writeStore(
                primaryRoot,
                snapshot,
                entries,
                manifest,
                providerInSync
            ) {
                validatePrimary()
                check(SyncManifestCodec.read(primaryState) == initialPrimary) {
                    "Cloud 1 changed while preparing this upload. Review its latest revision before syncing."
                }
                if (initialPrimary?.deltaIndexSha256 != null) {
                    publishedEntries(primaryRoot, initialPrimary)
                }
            }
        }
        val publishedPrimary = SyncManifestCodec.read(primaryState)
        var secondaryRepaired = false
        val secondaryResult = secondaryZip?.absoluteFile?.let { targetZip ->
            runCatching {
                val secondaryRoot = targetZip.parentFile
                    ?: error("Cloud 2 folder is unavailable")
                check(primaryRoot.canonicalFile != secondaryRoot.canonicalFile) {
                    "Cloud 1 and Cloud 2 must use separate folders."
                }
                secondaryRoot.mkdirs()
                val secondaryState = File(secondaryRoot, SyncManifestCodec.SIBLING_FILE_NAME)
                val secondaryManifest = SyncManifestCodec.read(secondaryState)
                fun checkMirrorSource() {
                    if (primaryAlreadyCurrent) validatePrimary()
                    check(SyncManifestCodec.read(primaryState) == publishedPrimary) {
                        "Cloud 1 changed before Cloud 2 finished. Retry the mirror from the current revision."
                    }
                    check(primaryAlreadyCurrent || publishedPrimary?.revisionId == manifest.revisionId) {
                        "A newer Cloud 1 revision is ready. Retry the mirror from the current revision."
                    }
                    if (publishedPrimary?.deltaIndexSha256 != null) {
                        check(publishedEntries(primaryRoot, publishedPrimary) == canonical) {
                            "Cloud 1 does not match the mirror revision. Retry from the current revision."
                        }
                    }
                    check(SyncManifestCodec.read(secondaryState) == secondaryManifest) {
                        "Cloud 2 changed during mirroring. Retry after the provider finishes syncing."
                    }
                }
                checkMirrorSource()
                val expectedBaseRevision = if (primaryAlreadyCurrent) {
                    manifest.revisionId
                } else {
                    manifest.parentRevisionId
                }
                val revisionMatches = secondaryManifest?.revisionId == expectedBaseRevision ||
                    secondaryManifest?.revisionId == manifest.revisionId
                val baselinePresent = targetZip.isFile &&
                    File(secondaryRoot, INDEX_FILE).isFile
                secondaryRepaired = !baselinePresent || !revisionMatches
                val checkpoint = if (secondaryRepaired && !sameCheckpoint(snapshot.sourceZip, targetZip)) {
                    File.createTempFile(".rider-checkpoint-", ".tmp", secondaryRoot)
                } else null
                try {
                    // Finish staging objects before replacing any previously usable mirror checkpoint.
                    if (checkpoint != null) DeviceStorage.copy(snapshot.sourceZip, checkpoint)
                    val repairedObjects = mirrorStore(
                        primaryRoot = primaryRoot,
                        secondaryRoot = secondaryRoot,
                        secondaryZip = targetZip,
                        stagedCheckpoint = checkpoint,
                        entries = canonical,
                        manifest = manifest,
                        providerInSync = providerInSync,
                        validateCommit = ::checkMirrorSource
                    )
                    secondaryRepaired = secondaryRepaired || repairedObjects
                } finally {
                    checkpoint?.delete()
                }
            }
        }
        val secondaryFailure = secondaryResult?.exceptionOrNull()
        return Result(
            uploadedObjects = primaryStats.first,
            unchangedObjects = primaryStats.second,
            secondaryMirrored = secondaryResult?.isSuccess == true,
            secondaryRepaired = secondaryResult?.isSuccess == true && secondaryRepaired,
            secondaryError = secondaryFailure?.let(CloudStorageFailure::message),
            secondaryStorageFull = secondaryFailure?.let(CloudStorageFailure::isQuotaExceeded) == true
        )
    }

    /** Re-offers one file already referenced by the published revision to the sync clients. */
    fun resendPublishedRecording(
        primaryZip: File,
        secondaryZip: File?,
        fileName: String,
        localRoots: Sequence<File>
    ): String = resendPublishedObject(primaryZip, secondaryZip, fileName, localRoots)

    /**
     * Process an Android repair request once. Requests are only hints: the actual path and
     * checksum must match the current published index, never an arbitrary local file.
     * The response acknowledges a local re-stage, not a confirmed remote upload.
     */
    internal fun processRepairRequest(
        primaryZip: File,
        secondaryZip: File?,
        localRoots: Sequence<File>
    ): String? {
        val root = requireNotNull(primaryZip.absoluteFile.parentFile)
        val requestFile = File(root, REPAIR_REQUEST_FILE)
        val responseFile = File(root, REPAIR_RESPONSE_FILE)
        fun readSmallJson(file: File): JSONObject? = runCatching {
            if (!file.isFile || file.length() !in 1L..16_384L) null else JSONObject(file.readText())
        }.getOrNull()
        val request = readSmallJson(requestFile) ?: return null
        if (request.optInt("schemaVersion") != 1) return null
        val id = request.optString("requestId")
        if (!id.matches(Regex("[0-9a-fA-F-]{36}"))) return null
        if (readSmallJson(responseFile)?.optString("requestId") == id) return null
        val manifest = BackupPublisher.remoteManifestFor(primaryZip) ?: return null
        if (manifest.revisionId != request.optString("revisionId")) return null
        val relativePath = request.optString("relativePath")
        val hash = request.optString("sha256")
        if (!hash.matches(Regex("[0-9a-f]{64}"))) return null
        val entry = publishedEntries(root, manifest).singleOrNull { (revision) ->
            revision.operation == DeltaOperation.UPSERT &&
                revision.relativePath == relativePath &&
                revision.sha256 == hash
        } ?: return null
        val result = runCatching {
            resendPublishedObject(
                primaryZip, secondaryZip, relativePath, localRoots,
                expectedRevisionId = manifest.revisionId, expectedHash = entry.revision.sha256,
                automatic = true
            )
        }
        val message = result.getOrElse { CloudStorageFailure.message(it) }
        val response = JSONObject()
            .put("schemaVersion", 1)
            .put("requestId", id)
            .put("revisionId", manifest.revisionId)
            .put("relativePath", relativePath)
            .put("sha256", hash)
            .put("status", if (result.isSuccess) "STAGED" else "FAILED")
        val bytes = response.toString().toByteArray(Charsets.UTF_8)
        DeviceStorage.writeAtomically(responseFile, bytes.size.toLong()) { it.write(bytes) }
        return message
    }

    /**
     * Process distinct requests in each linked cloud. Only the exact published
     * revision, path, length and checksum are eligible. A failed source does
     * not acknowledge the request; another device can still serve it.
     */
    internal fun processRepairRequests(
        primaryZip: File, secondaryZip: File?, localRoots: Sequence<File>,
        selfId: String = DesktopDeviceIdentity.id()
    ): List<String> {
        val zips = listOfNotNull(primaryZip, secondaryZip).distinctBy {
            runCatching { it.canonicalFile }.getOrDefault(it.absoluteFile)
        }
        val roots = localRoots.toList()
        val messages = mutableListOf<String>()
        for (zip in zips) {
            runCatching {
                val root = zip.absoluteFile.parentFile ?: return@runCatching
                val requestFiles = root.listFiles().orEmpty().filter { CloudRepairRequest.isRequest(it.name) }
                if (requestFiles.isEmpty()) return@runCatching
                val head = BackupPublisher.remoteManifestFor(zip) ?: return@runCatching
                if (head.deltaIndexSha256 == null) return@runCatching
                val requests = requestFiles.mapNotNull { file ->
                    if (!CloudRepairRequest.isRequest(file.name) || file.length() !in 1L..CloudRepairRequest.MAX_BYTES.toLong()) null
                    else runCatching { CloudRepairRequest.decode(file.readText(), file.name) }.getOrNull()
                }.filter { request ->
                    request.requesterId != selfId && request.revisionId == head.revisionId &&
                        !request.acknowledged(readRepairResponse(root, request))
                }.sortedByDescending { it.createdAt }

                if (requests.isEmpty()) return@runCatching
                val revisions = publishedEntries(root, head).map(DesktopDeltaJournal.Entry::revision)
                var attempted = 0
                for (request in requests) {
                    val revision = revisions.singleOrNull {
                        it.operation == DeltaOperation.UPSERT &&
                            request.matches(head.revisionId, it.relativePath, it.sha256, it.sizeBytes)
                    } ?: continue
                    if (attempted++ >= 8) break
                    if (BackupPublisher.remoteManifestFor(zip) != head) break
                    val objects = File(root, OBJECT_DIRECTORY)
                    val staged = File.createTempFile("rider-repair-", ".tmp")
                    try {
                        val alreadyVerified = providerHasExactObject(objects, revision)
                        if (!alreadyVerified) {
                            val source = roots.asSequence().mapNotNull { base ->
                                runCatching {
                                    val candidate = File(base, archivePath(request.relativePath)).canonicalFile
                                    candidate.takeIf {
                                        it.path.startsWith(base.canonicalPath + File.separator) &&
                                            objectMatches(it, revision)
                                    }
                                }.getOrNull()
                            }.firstOrNull()
                            val available = (source != null && copyExactTo(source, staged, revision)) ||
                                zips.any { candidate -> copyVerifiedFromCloud(candidate, revision, staged) }
                            if (!available || BackupPublisher.remoteManifestFor(zip) != head ||
                                request.acknowledged(readRepairResponse(root, request))) continue
                            writeCloudObject(staged, objects, revision)
                        }
                        if (BackupPublisher.remoteManifestFor(zip) != head) continue
                        val bytes = request.response(selfId).toByteArray(Charsets.UTF_8)
                        DeviceStorage.writeAtomically(File(root, request.responseName), bytes.size.toLong()) { it.write(bytes) }
                        val action = if (alreadyVerified) "Verified" else "Re-staged"
                        messages += "$action ${request.relativePath.substringAfterLast('/')} for another device."
                    } catch (error: Exception) {
                        if (DeviceStorage.isFull(error)) break
                    } finally {
                        staged.delete()
                    }
                }
            }
        }
        return messages
    }

    private fun readRepairResponse(root: File, request: CloudRepairRequest): String? = runCatching {
        val file = File(root, request.responseName)
        if (!file.isFile || file.length() !in 1L..CloudRepairRequest.MAX_BYTES.toLong()) null else file.readText()
    }.getOrNull()

    private fun requestPeerRepair(zip: File, manifest: SyncManifest?, revision: DeltaEntityRevision) {
        if (manifest == null || manifest.deltaIndexSha256 == null) return
        val path = revision.relativePath ?: return
        val hash = revision.sha256 ?: return
        val size = revision.sizeBytes ?: return
        runCatching {
            val root = requireNotNull(zip.absoluteFile.parentFile)
            val request = CloudRepairRequest.create(
                DesktopDeviceIdentity.id(), manifest.revisionId, path, hash, size
            )
            val target = File(root, request.fileName)
            if (!target.isFile) {
                val bytes = request.encode().toByteArray(Charsets.UTF_8)
                DeviceStorage.writeAtomically(target, bytes.size.toLong()) { it.write(bytes) }
            }
        }
    }

    private class ExactCopyMismatch : java.io.IOException()

    private fun copyExact(input: java.io.InputStream, target: File, revision: DeltaEntityRevision): Boolean = try {
        DeviceStorage.writeAtomically(target, revision.sizeBytes) { output ->
            val digest = MessageDigest.getInstance("SHA-256")
            val count = input.copyTo(DigestOutputStream(output, digest))
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (count != revision.sizeBytes || hash != revision.sha256) throw ExactCopyMismatch()
        }
        true
    } catch (_: ExactCopyMismatch) {
        false
    }

    private fun copyExactTo(source: File, target: File, revision: DeltaEntityRevision): Boolean = try {
        source.isFile && source.length() == revision.sizeBytes &&
            source.inputStream().buffered().use { copyExact(it, target, revision) }
    } catch (error: Exception) {
        if (DeviceStorage.isFull(error)) throw error
        false
    }

    /** Only bytes, never the alternate cloud's revision, are used as fallback. */
    internal fun copyVerifiedFromCloud(zip: File, revision: DeltaEntityRevision, target: File): Boolean {
        try {
            val root = zip.absoluteFile.parentFile ?: return false
            val path = revision.relativePath ?: return false
            if (copyExactTo(File(File(root, OBJECT_DIRECTORY), objectName(revision)), target, revision)) return true
            if (!zip.isFile) return false
            return ZipFile(zip).use { archive ->
                val entry = archive.getEntry(archivePath(path)) ?: return false
                !entry.isDirectory && entry.size == revision.sizeBytes &&
                    archive.getInputStream(entry).buffered().use { copyExact(it, target, revision) }
            }
        } catch (error: Exception) {
            if (DeviceStorage.isFull(error)) throw error
            return false
        }
    }

    /** Repair any published file object using an exact matching local copy. No new revision is made. */
    fun resendPublishedObject(
        primaryZip: File,
        secondaryZip: File?,
        fileName: String,
        localRoots: Sequence<File>,
        expectedRevisionId: String? = null,
        expectedHash: String? = null,
        automatic: Boolean = false
    ): String {
        val primaryRoot = requireNotNull(primaryZip.absoluteFile.parentFile)
        val primaryManifest = requireNotNull(BackupPublisher.remoteManifestFor(primaryZip)) {
            "Cloud 1 has no published revision. Sync the PC copy first."
        }
        check(expectedRevisionId == null || primaryManifest.revisionId == expectedRevisionId) {
            "The requested cloud revision changed. Retry from the latest phone version."
        }
        val revisions = publishedEntries(primaryRoot, primaryManifest)
        val requested = fileName.trim()
        val matches = revisions.filter { (revision) ->
            revision.operation == DeltaOperation.UPSERT &&
                revision.sha256 != null &&
                (expectedHash == null || revision.sha256 == expectedHash) &&
                revision.relativePath?.let { it == requested || it.substringAfterLast('/') == requested } == true
        }
        check(matches.size == 1) {
            if (matches.isEmpty()) "That file is not in the published Cloud 1 index. Check the filename shown on Android."
            else "Several files have that name. Enter the full relative path from the published index."
        }
        val revision = matches.single().revision
        val relativePath = requireNotNull(revision.relativePath)
        val source = localRoots.mapNotNull { root ->
            val file = File(root, archivePath(relativePath)).canonicalFile
            file.takeIf { it.toPath().startsWith(root.canonicalFile.toPath()) && objectMatches(it, revision) }
        }.firstOrNull()
        // The PC's working copy may have been offloaded. A verified cached cloud object
        // is also a valid recovery source, but must be staged outside the sync folder
        // before replacing the content-addressed object in place.
        val cached = if (source == null) sequenceOf(
            File(File(primaryRoot, OBJECT_DIRECTORY), objectName(revision)),
            secondaryZip?.absoluteFile?.parentFile?.let { File(File(it, OBJECT_DIRECTORY), objectName(revision)) }
        ).filterNotNull().firstOrNull { objectMatches(it, revision) } else null
        val temporary = if (cached != null) File.createTempFile("rider-repair-", ".tmp") else null
        try {
            if (cached != null && temporary != null) {
                DeviceStorage.copy(cached, temporary)
                check(objectMatches(temporary, revision)) { "Cached file changed during repair." }
            }
            val verifiedSource = source ?: temporary
                ?: error("No matching PC copy of $fileName was found. Keep the existing copies and check the file on the PC.")

            check(BackupPublisher.remoteManifestFor(primaryZip) == primaryManifest) {
                "Cloud 1 changed during the check. Wait for Drive to finish, then retry."
            }
            return resendVerifiedObject(
                primaryZip, secondaryZip, primaryRoot, primaryManifest, revision, verifiedSource, automatic
            )
        } finally {
            temporary?.delete()
        }
    }

    private fun resendVerifiedObject(
        primaryZip: File,
        secondaryZip: File?,
        primaryRoot: File,
        primaryManifest: SyncManifest,
        revision: DeltaEntityRevision,
        source: File,
        automatic: Boolean
    ): String {
        check(BackupPublisher.remoteManifestFor(primaryZip) == primaryManifest) {
            "Cloud 1 changed during the check. Retry after Drive finishes."
        }
        val primaryObjects = File(primaryRoot, OBJECT_DIRECTORY)
        if (!automatic || !providerHasExactObject(primaryObjects, revision)) {
            writeCloudObject(source, primaryObjects, revision)
        }
        val primaryMessage = "File resent to the Cloud 1 folder."
        if (secondaryZip == null) return "$primaryMessage Wait for Google Drive to show Up to date, then retry on Android."
        val secondaryResult = runCatching {
            val secondaryRoot = requireNotNull(secondaryZip.absoluteFile.parentFile)
            val secondaryManifest = requireNotNull(BackupPublisher.remoteManifestFor(secondaryZip)) {
                "Cloud 2 has no published revision. Run normal PC sync to update it."
            }
            check(publishedEntries(secondaryRoot, secondaryManifest).any { it.revision == revision }) {
                "Cloud 2 has a different file revision. Run normal PC sync to update it."
            }
            if (secondaryRoot.canonicalFile != primaryRoot.canonicalFile) {
                val current = BackupPublisher.remoteManifestFor(secondaryZip)
                check(current == secondaryManifest) { "Cloud 2 changed during the check. Retry after OneDrive finishes." }
                val secondaryObjects = File(secondaryRoot, OBJECT_DIRECTORY)
                if (!automatic || !providerHasExactObject(secondaryObjects, revision)) {
                    writeCloudObject(source, secondaryObjects, revision)
                }
            }
        }
        return secondaryResult.fold(
            onSuccess = { "File resent to both cloud folders. Wait for Google Drive and OneDrive to show Up to date, then retry on Android." },
            onFailure = { "$primaryMessage Cloud 2: ${CloudStorageFailure.message(it)}" }
        )
    }

    internal fun publishedEntries(root: File, manifest: SyncManifest): List<DesktopDeltaJournal.Entry> {
        val indexFile = File(root, INDEX_FILE)
        check(indexFile.isFile) { "The published change index is unavailable." }
        val index = indexFile.readText()
        check(manifest.deltaIndexSha256 == null || DeltaContentHash.sha256(index) == manifest.deltaIndexSha256) {
            "The published change index is still syncing. Wait for the provider to finish, then retry."
        }
        return DesktopDeltaJournal.decode(index)
    }

    fun overlay(zipFile: File, extractedRoot: File) {
        val cloudRoot = zipFile.absoluteFile.parentFile ?: return
        val indexFile = File(cloudRoot, INDEX_FILE)
        val head = BackupPublisher.readableRemoteManifest(zipFile)
        if (!indexFile.isFile) {
            check(head?.deltaIndexSha256 == null) { "Cloud change index is not available yet. Retry after sync." }
            return
        }
        val entries = if (head?.deltaIndexSha256 != null) publishedEntries(cloudRoot, head)
            else DesktopDeltaJournal.read(indexFile)
        val revisions = entries.map(DesktopDeltaJournal.Entry::revision)
        applyTopicPayloads(extractedRoot, revisions)
        applyFileObjects(zipFile, cloudRoot, extractedRoot, revisions, head)
        if (head != null) check(BackupPublisher.remoteManifestFor(zipFile) == head) {
            "The cloud revision changed while preparing the restore. Retry."
        }
        DesktopDeltaJournal.write(
            File(extractedRoot, DesktopDeltaJournal.FILE_NAME),
            entries.map { it.copy(pendingUpload = false) }
        )
        if (head != null) {
            SyncManifestCodec.write(File(extractedRoot, SyncManifestCodec.FILE_NAME), head)
        }
    }

    private fun writeStore(
        cloudRoot: File,
        snapshot: BackupSnapshot,
        entries: List<DesktopDeltaJournal.Entry>,
        manifest: SyncManifest,
        providerInSync: (File) -> Boolean?,
        validateCommit: () -> Unit
    ): Pair<Int, Int> {
        cloudRoot.mkdirs()
        val objects = File(cloudRoot, OBJECT_DIRECTORY).apply { mkdirs() }
        val missingObjects = entries.filter { entry ->
            val revision = entry.revision
            revision.operation == DeltaOperation.UPSERT &&
                revision.sha256 != null && revision.relativePath != null &&
                !objectMatches(File(objects, objectName(revision)), revision)
        }
        val checkpointRevisions = checkpointRevisionIds(snapshot.sourceZip, missingObjects.map { it.revision })
        if (checkpointRevisions.isNotEmpty()) check(providerInSync(snapshot.sourceZip) != false) {
            "The Cloud 1 checkpoint is still waiting for its provider. Retry when it is up to date."
        }
        var uploaded = 0
        missingObjects.forEach { entry ->
            val revision = entry.revision
            if (revision.revisionId !in checkpointRevisions) {
                val source = localFile(snapshot, revision)?.takeIf { objectMatches(it, revision) }
                    ?: error("Cloud media is missing and no matching local copy is available: ${revision.relativePath}")
                writeCloudObject(source, objects, revision)
                uploaded += 1
            }
        }
        val uploadedPending = missingObjects.count { it.pendingUpload && it.revision.revisionId !in checkpointRevisions }
        val unchanged = entries.count {
            it.pendingUpload && it.revision.operation == DeltaOperation.UPSERT &&
                it.revision.sha256 != null && it.revision.relativePath != null
        } - uploadedPending
        verifyProviderReady(objects, entries, providerInSync)
        publishRevision(cloudRoot, manifest, entries, validateCommit)
        return uploaded to unchanged
    }

    private fun mirrorStore(
        primaryRoot: File,
        secondaryRoot: File,
        secondaryZip: File,
        stagedCheckpoint: File?,
        entries: List<DesktopDeltaJournal.Entry>,
        manifest: SyncManifest,
        providerInSync: (File) -> Boolean?,
        validateCommit: () -> Unit
    ): Boolean {
        val primaryObjects = File(primaryRoot, OBJECT_DIRECTORY)
        val secondaryObjects = File(secondaryRoot, OBJECT_DIRECTORY).apply { mkdirs() }
        val missing = mutableListOf<DeltaEntityRevision>()
        var repairedObjects = false
        entries.map(DesktopDeltaJournal.Entry::revision)
            .filter {
                it.operation == DeltaOperation.UPSERT &&
                    it.sha256 != null && it.relativePath != null
            }
            .forEach { revision ->
                val name = objectName(revision)
                val target = File(secondaryObjects, name)
                val source = File(primaryObjects, name)
                if (objectMatches(target, revision)) return@forEach
                if (objectMatches(source, revision)) {
                    writeCloudObject(source, secondaryObjects, revision)
                    repairedObjects = true
                } else if (!revision.isTextNoteMarker()) {
                    missing += revision
                }
            }
        val inCheckpoint = checkpointRevisionIds(stagedCheckpoint ?: secondaryZip, missing)
        val unavailable = missing.firstOrNull { it.revisionId !in inCheckpoint }
        check(unavailable == null) {
            "Cloud 2 cannot mirror ${unavailable?.relativePath} until matching file bytes are available."
        }
        if (stagedCheckpoint == null && inCheckpoint.isNotEmpty()) check(providerInSync(secondaryZip) != false) {
            "The Cloud 2 checkpoint is still waiting for its provider. Retry when it is up to date."
        }
        verifyProviderReady(secondaryObjects, entries, providerInSync)
        publishRevision(secondaryRoot, manifest, entries, validateCommit, stagedCheckpoint?.let { it to secondaryZip })
        return repairedObjects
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
        File(root, "library.json").writeText(
            JSONObject()
                .put("version", 2)
                .put("groups", JSONArray(groups))
                .put("items", JSONArray(items))
                .put("placements", JSONArray(placements))
                .put("colorLegend", JSONObject().apply {
                    legends.forEach { put(it.optString("color"), it.optString("meaning")) }
                })
                .toString(2)
        )
    }

    private fun applyFileObjects(
        zipFile: File,
        cloudRoot: File,
        extractedRoot: File,
        revisions: List<DeltaEntityRevision>,
        head: SyncManifest?
    ) {
        val objects = File(cloudRoot, OBJECT_DIRECTORY)
        val alternate = DesktopDeviceIdentity.secondaryBackupPath()?.let(::File)?.takeUnless {
            runCatching { it.canonicalFile == zipFile.canonicalFile }.getOrDefault(it == zipFile)
        } ?: DesktopDeviceIdentity.lastBackupPath()?.let(::File)?.takeUnless {
            runCatching { it.canonicalFile == zipFile.canonicalFile }.getOrDefault(it == zipFile)
        }
        val activeTargets = revisions.asSequence().filter { it.operation == DeltaOperation.UPSERT }
            .mapNotNull { it.relativePath }.map { File(extractedRoot, archivePath(it)).canonicalFile }.toSet()
        revisions.filter { it.relativePath != null }.forEach { revision ->
            val target = File(extractedRoot, archivePath(revision.relativePath.orEmpty())).canonicalFile
            require(target.path.startsWith(extractedRoot.canonicalPath + File.separator))
            if (revision.operation == DeltaOperation.DELETE) {
                if (target !in activeTargets) target.delete()
            } else if (DesktopMediaStorage.isEvicted(zipFile, revision)) {
                target.delete()
            } else {
                if (objectMatches(target, revision)) {
                    return@forEach
                }
                if (revision.isTextNoteMarker()) {
                    DeviceStorage.writeAtomically(target, 0L) {}
                    return@forEach
                }
                val source = File(objects, objectName(revision))
                val copied = copyExactTo(source, target, revision) ||
                    (alternate != null && copyVerifiedFromCloud(alternate, revision, target))
                if (!copied) {
                    requestPeerRepair(zipFile, head, revision)
                    error("Cloud file missing or unverified: ${revision.relativePath}. A repair may be served by another linked device; retry after cloud sync.")
                }
            }
        }
    }

    private fun localFile(snapshot: BackupSnapshot, revision: DeltaEntityRevision): File? {
        val relative = revision.relativePath ?: return null
        return File(snapshot.extractedRoot, archivePath(relative)).takeIf(File::isFile)
    }

    private fun checkpointRevisionIds(
        zip: File,
        revisions: List<DeltaEntityRevision>
    ): Set<String> {
        if (revisions.isEmpty() || !zip.isFile) return emptySet()
        return ZipFile(zip).use { archive ->
            revisions.asSequence()
                .filter { revision ->
                    val relativePath = revision.relativePath ?: return@filter false
                    val expectedHash = revision.sha256 ?: return@filter false
                    val entry = archive.getEntry(archivePath(relativePath)) ?: return@filter false
                    !entry.isDirectory && entry.size == revision.sizeBytes &&
                        archive.getInputStream(entry).buffered().use { input ->
                            DeltaContentHash.sha256(input) == expectedHash
                        }
                }
                .mapTo(mutableSetOf(), DeltaEntityRevision::revisionId)
            }
    }

    private fun archivePath(relativePath: String): String =
        relativePath.removePrefix("topic_library/")

    private fun publishRevision(
        root: File,
        manifest: SyncManifest,
        entries: List<DesktopDeltaJournal.Entry>,
        validateCommit: () -> Unit,
        checkpointReplacement: Pair<File, File>? = null
    ) {
        val index = File(root, INDEX_FILE)
        val state = File(root, SyncManifestCodec.SIBLING_FILE_NAME)
        val indexBytes = DesktopDeltaJournal.encode(entries.map { it.copy(pendingUpload = false) })
            .toByteArray(Charsets.UTF_8)
        val hash = DeltaContentHash.sha256(indexBytes.inputStream())
        val stateBytes = SyncManifestCodec.toJson(manifest.copy(deltaIndexSha256 = hash))
            .toString(2).toByteArray(Charsets.UTF_8)
        if (checkpointReplacement == null && index.isFile && state.isFile &&
            DeltaContentHash.sha256(index) == hash && state.readBytes().contentEquals(stateBytes)
        ) {
            validateCommit()
            return
        }
        val staged = mutableListOf<File>()
        var oldCheckpoint: File? = null
        var replacedCheckpoint = false
        var retainCheckpointBackup = false
        fun stage(bytes: ByteArray): File {
            DeviceStorage.requireSpace(root, bytes.size.toLong())
            return File.createTempFile(".rider-publish-", ".tmp", root).also {
                staged.add(it)
                it.writeBytes(bytes)
            }
        }
        try {
            val newIndex = stage(indexBytes)
            val newState = stage(stateBytes)
            val previousIndex = index.takeIf(File::isFile)?.let { stage(it.readBytes()) }
            // Exhausted space or a changed revision must surface before replacing the old pair.
            check(!state.exists() || state.isFile) { "Cloud sync state is not a file." }
            validateCommit()
            check(previousIndex?.let { index.isFile && DeltaContentHash.sha256(index) == DeltaContentHash.sha256(it) }
                ?: !index.exists()) { "The cloud change index changed before publication. Retry sync." }
            var replacedIndex = false
            try {
                if (checkpointReplacement != null) {
                    val (next, live) = checkpointReplacement
                    check(!live.exists() || live.isFile) { "Cloud 2 checkpoint is not a file." }
                    if (live.isFile) {
                        val backup = File.createTempFile(".rider-previous-checkpoint-", ".zip", root)
                        staged.add(backup)
                        replaceStaged(live, backup)
                        oldCheckpoint = backup
                    }
                    replaceStaged(next, live)
                    replacedCheckpoint = true
                }
                replaceStaged(newIndex, index)
                replacedIndex = true
                replaceStaged(newState, state)
            } catch (error: Exception) {
                runCatching {
                    // A concurrent provider refresh may already have supplied a different index.
                    if (replacedIndex && index.isFile && DeltaContentHash.sha256(index) == hash) {
                        if (previousIndex != null) replaceStaged(previousIndex, index)
                        else Files.deleteIfExists(index.toPath())
                    }
                }.exceptionOrNull()?.let(error::addSuppressed)
                if (checkpointReplacement != null && (replacedCheckpoint || oldCheckpoint != null)) {
                    runCatching {
                        val live = checkpointReplacement.second
                        val backup = oldCheckpoint
                        if (backup != null) replaceStaged(backup, live)
                        else Files.deleteIfExists(live.toPath())
                    }.exceptionOrNull()?.let {
                        retainCheckpointBackup = true
                        error.addSuppressed(it)
                    }
                }
                throw error
            }
        } finally {
            staged.filterNot { retainCheckpointBackup && it == oldCheckpoint }.forEach(File::delete)
        }
    }

    private fun sameCheckpoint(first: File, second: File): Boolean =
        second.isFile && first.length() == second.length() &&
            DeltaContentHash.sha256(first) == DeltaContentHash.sha256(second)

    private fun replaceStaged(source: File, target: File) {
        try {
            Files.move(
                source.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun objectName(revision: DeltaEntityRevision): String {
        val extension = revision.relativePath?.substringAfterLast('.', "")
            ?.takeIf(String::isNotBlank)
        return revision.sha256.orEmpty() + extension?.let { ".$it" }.orEmpty()
    }

    private fun objectMatches(file: File, revision: DeltaEntityRevision): Boolean =
        file.isFile && file.length() == revision.sizeBytes &&
            DeltaContentHash.sha256(file) == revision.sha256

    private fun providerHasExactObject(objects: File, revision: DeltaEntityRevision): Boolean {
        val file = File(objects, objectName(revision))
        return WindowsCloudFiles.placeholder(file)?.inSync == true && objectMatches(file, revision)
    }

    private fun DeltaEntityRevision.isTextNoteMarker(): Boolean =
        kind == DeltaEntityKind.RECORDING_AUDIO && isPcTextNoteMarker(relativePath, sizeBytes, sha256)

    /**
     * A local checksum is not proof of a remote upload. When a provider exposes an explicit
     * pending status, keep the old index/state and let the next sync retry. Some Drive mounts
     * do not expose Cloud Files status; null means unknown, not verified.
     */
    private fun verifyProviderReady(
        objects: File,
        entries: List<DesktopDeltaJournal.Entry>,
        providerInSync: (File) -> Boolean?
    ) {
        entries.asSequence().map(DesktopDeltaJournal.Entry::revision)
            .filter { it.operation == DeltaOperation.UPSERT && it.sha256 != null && it.relativePath != null }
            .distinctBy(::objectName)
            .forEach { revision ->
                val file = File(objects, objectName(revision))
                if (file.isFile) {
                    check(providerInSync(file) != false) {
                        "Cloud provider is still uploading ${revision.relativePath}. Retry when the provider is up to date; the new revision has not been published to this folder."
                    }
                }
            }
    }

    private fun writeCloudObject(source: File, objects: File, revision: DeltaEntityRevision) {
        require(revision.sha256?.matches(Regex("[0-9a-f]{64}")) == true) { "Invalid cloud object checksum." }
        val target = File(objects, objectName(revision))
        require(target.canonicalFile.parentFile == objects.canonicalFile)
        require(target.canonicalFile != source.canonicalFile)
        objects.mkdirs()
        // Stage and verify the exact bytes before replacing the content-addressed object.
        // A failed copy must never expose an incomplete file under the published hash.
        DeviceStorage.writeAtomically(target, revision.sizeBytes) { output ->
            val digest = MessageDigest.getInstance("SHA-256")
            val count = source.inputStream().buffered().use { input ->
                input.copyTo(DigestOutputStream(output, digest))
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            check(count == revision.sizeBytes && hash == revision.sha256) {
                "Source changed while staging ${revision.relativePath}."
            }
        }
        check(objectMatches(target, revision)) { "Cloud folder write could not be verified for ${revision.relativePath}." }
    }

}
