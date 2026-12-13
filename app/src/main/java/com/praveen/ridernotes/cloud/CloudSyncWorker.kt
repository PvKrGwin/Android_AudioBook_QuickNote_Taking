package com.praveen.ridernotes.cloud

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.praveen.ridernotes.common.CloudStorageFailure
import com.praveen.ridernotes.recording.PhoneBattery
import com.praveen.ridernotes.topics.TopicLibraryRepository
import java.io.File

class CloudSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {
    private var lastReportedPhase: CloudUploadTimings.Phase? = null
    private var queueWaitMs = 0L
    private var timingScope: CloudUploadTimingScope? = null
    private val uploadTimings = lazy {
        CloudUploadTimings(SystemClock::elapsedRealtime) { phase ->
            if (phase != lastReportedPhase && CloudSyncManager.ownsManualUpload(applicationContext, id)) {
                lastReportedPhase = phase
                val message = when (phase) {
                    CloudUploadTimings.Phase.CHECKING -> "Checking the cloud…"
                    CloudUploadTimings.Phase.PREPARING -> "Preparing your changes…"
                    CloudUploadTimings.Phase.SENDING -> "Sending files to the cloud…"
                    CloudUploadTimings.Phase.VERIFYING -> "Verifying the saved cloud bytes…"
                    CloudUploadTimings.Phase.PUBLISHING -> "Publishing the verified update…"
                }
                CloudSyncManager.updateSyncState(applicationContext, CloudSyncManager.SyncState.SYNCING, message)
            }
        }
    }

    override fun doWork(): Result {
        val manualUploadAuthorized = inputData.getBoolean(KEY_MANUAL_UPLOAD, false)
        val checkOnly = inputData.getBoolean(KEY_CHECK_ONLY, false) || !manualUploadAuthorized
        if (checkOnly) return checkForRemoteUpdate()
        if (!CloudSyncManager.beginManualUpload(applicationContext, id, runAttemptCount)) return Result.failure()
        timingScope = CloudSyncManager.uploadTimingScope(applicationContext)
        queueWaitMs = CloudSyncManager.queuedUploadDelayMs(applicationContext)
        return try {
            requireActiveUpload()
            if (PhoneBattery.lowPercent(applicationContext) != null) {
                CloudSyncManager.pauseManualUpload(applicationContext, id, "The battery is too low to upload. Connect a charger.")
                Result.failure()
            } else {
                uploadChanges()
            }
        } catch (error: Exception) {
            failPreparation(error)
        } finally {
            if (uploadTimings.isInitialized()) {
                val summary = uploadTimings.value.summary(queueWaitMs)
                timingScope?.let { CloudSyncManager.recordUploadTiming(applicationContext, id, it, summary) }
                Log.i("RiderNotesSync", "Upload $id\n$summary")
            }
            CloudSyncManager.finishManualUpload(applicationContext, id)
        }
    }

    override fun onStopped() {
        if (!inputData.getBoolean(KEY_MANUAL_UPLOAD, false)) return
        CloudSyncManager.pauseManualUpload(
            applicationContext, id, CloudSyncManager.connectionProblem(applicationContext) ?: ManualUploadPolicy.INTERRUPTED
        )
    }

    private fun checkForRemoteUpdate(): Result {
        val context = applicationContext
        if (!CloudSyncManager.isNetworkReady(context) || CloudSyncManager.manualUploadPending(context)) {
            return Result.success()
        }
        val primaryUri = CloudSyncManager.destinationUri(context) ?: return Result.success()
        return runCatching {
            val remoteRevision = CloudSyncManager.remoteRevision(context)
            if (!isStopped && CloudSyncManager.destinationUri(context) == primaryUri &&
                !CloudSyncManager.manualUploadPending(context)
            ) {
                SyncRevisionStore.pendingRemoteReview(context, remoteRevision, primaryUri)?.let {
                    return pauseForRemoteReview(it)
                }
                CloudSyncManager.reportRemoteCheck(context)
                if (PhoneBattery.lowPercent(context) == null) {
                    CloudSyncManager.enqueueQuotaRetryIfDue(context)
                }
            }
            Result.success()
        }.getOrElse { Result.failure() }
    }

    private fun uploadChanges(): Result {
        val context = applicationContext
        val timings = uploadTimings.value
        val primaryUri = CloudSyncManager.destinationUri(context) ?: return Result.success()
        val secondaryUri = CloudSyncManager.destinationUri(context, CloudSyncManager.Destination.SECONDARY)
        val primaryFolder = timings.measure(CloudUploadTimings.Phase.CHECKING) { writableFolder(primaryUri) }
        requireActiveUpload()
        if (primaryFolder == null) {
            CloudSyncManager.updateDestinationWaitingState(
                context, CloudSyncManager.Destination.PRIMARY, CloudSyncManager.DestinationSyncState.FAILED,
                "Authoritative Cloud 1 folder is unavailable or not writable"
            )
            markSecondaryWaiting(secondaryUri != null)
            CloudSyncManager.updateSyncState(
                context, CloudSyncManager.SyncState.FAILED, "Cloud 1 is unavailable. Restore Cloud 1 access, then retry."
            )
            return Result.failure()
        }

        val published = timings.measure(CloudUploadTimings.Phase.CHECKING) { readPublication(primaryFolder) }
        if (published.revision == null && published.checkpoint == null &&
            SyncRevisionStore.lastSyncedRevision(context) != null &&
            !CloudSyncManager.fullCheckpointUploadPending(context)
        ) throw CloudRevisionNotReady("The previously synced Cloud 1 backup is missing. Restore the backup or relink the folder before retrying.")
        val remote = published.revision
        remote?.let { SyncRevisionStore.rememberCloudRevision(context, it) }
        requireActiveUpload()
        SyncRevisionStore.pendingRemoteReview(context, remote, primaryUri)?.let {
            return pauseForRemoteReview(it)
        }
        timings.measure(CloudUploadTimings.Phase.PREPARING) { TopicLibraryRepository.reconcileDeltaSnapshot(context) }
        val hasPendingDeltas = DeltaChangeJournal.pending(context).isNotEmpty()
        if (hasPendingDeltas && !SyncRevisionStore.isDirty(context)) {
            SyncRevisionStore.markLocalModified(context)
        }
        val hasLocalChanges = SyncRevisionStore.isDirty(context) || hasPendingDeltas
        val primaryNeedsCheckpoint = CloudSyncManager.fullCheckpointUploadPending(context) ||
            published.index == null || published.checkpoint == null

        CloudSyncManager.updateSyncState(
            context, CloudSyncManager.SyncState.SYNCING, "Uploading Rider Notes changes…"
        )
        val alreadyPublished = remote?.takeIf {
            !hasLocalChanges && !primaryNeedsCheckpoint &&
                it.revisionId == SyncRevisionStore.lastSyncedRevision(context)
        }
        val primary = if (alreadyPublished != null) {
            DestinationSnapshot(
                alreadyPublished, emptyList(), alreadyPublished, uploaded = false, fullySynced = true
            )
        } else {
            try {
                uploadPrimary(primaryUri, primaryFolder, published, primaryNeedsCheckpoint)
            } catch (error: Exception) {
                if (error is UploadInterrupted) throw error
                requireActiveUpload()
                if (error is CloudRevisionNotReady) {
                    val latest = CloudSyncManager.remoteRevision(context)
                    SyncRevisionStore.pendingRemoteReview(context, latest, primaryUri)?.let {
                        return pauseForRemoteReview(it)
                    }
                }
                recordFailure(CloudSyncManager.Destination.PRIMARY, error)
                markSecondaryWaiting(secondaryUri != null)
                CloudSyncManager.updateSyncState(
                    context,
                    CloudSyncManager.SyncState.FAILED,
                    if (CloudStorageFailure.isQuotaExceeded(error)) {
                        quotaRetryMessage(CloudSyncManager.Destination.PRIMARY)
                    } else if (error is CloudRevisionNotReady) {
                        error.message ?: "Cloud 1 changed. Check for the latest version and retry."
                    } else "Cloud 1 upload failed. Your local changes are safe; tap Retry."
                )
                return Result.failure()
            }
        }
        if (!primary.uploaded) {
            CloudSyncManager.updateDestinationSyncState(
                context, CloudSyncManager.Destination.PRIMARY, CloudSyncManager.DestinationSyncState.COMPLETED,
                "Already up to date"
            )
        }

        if (secondaryUri != null) {
            try {
                if (sameLinkedCloudFolder(primaryUri, secondaryUri)) {
                    error("Choose a different folder for Cloud 2.")
                }
                mirrorSecondary(primaryUri, primaryFolder, secondaryUri, primary)
            } catch (error: Exception) {
                if (error is UploadInterrupted) throw error
                requireActiveUpload()
                recordFailure(CloudSyncManager.Destination.SECONDARY, error)
                CloudSyncManager.updateSyncState(
                    context,
                    CloudSyncManager.SyncState.FAILED,
                    if (CloudStorageFailure.isQuotaExceeded(error)) {
                        quotaRetryMessage(CloudSyncManager.Destination.SECONDARY)
                    } else {
                        val reason = error.message?.takeIf(String::isNotBlank)?.let { " ${it.trimEnd('.')}." }.orEmpty()
                        "Cloud 1 upload is safe. Cloud 2 is pending.$reason Tap Retry when ready."
                    }
                )
                return Result.failure()
            }
        }
        if (!primary.fullySynced || SyncRevisionStore.isDirty(context)) {
            CloudSyncManager.markLocalChange(context, afterUpload = true)
        } else if (primary.uploaded) {
            CloudSyncManager.updateSyncState(
                context,
                CloudSyncManager.SyncState.COMPLETED,
                if (secondaryUri != null) "Cloud 1 and Cloud 2 are current" else "Cloud 1 is current"
            )
            CloudSyncManager.reportUploadCompletion()
        } else {
            CloudSyncManager.updateSyncState(
                context, CloudSyncManager.SyncState.UP_TO_DATE,
                if (secondaryUri != null) "Cloud 1 and Cloud 2 are current" else "Up to date with cloud folder"
            )
        }
        return Result.success()
    }

    private fun writableFolder(uri: Uri): DocumentFile? = runCatching {
        DocumentFile.fromTreeUri(applicationContext, uri)?.takeIf(DocumentFile::canWrite)?.also {
            runCatching { CloudSyncManager.rememberDestinationName(applicationContext, uri, it.name) }
        }
    }.getOrNull()

    private fun markSecondaryWaiting(configured: Boolean) {
        if (!configured) return
        CloudSyncManager.updateDestinationWaitingState(
            applicationContext, CloudSyncManager.Destination.SECONDARY, CloudSyncManager.DestinationSyncState.PENDING,
            "Waiting for authoritative Cloud 1"
        )
    }

    private fun uploadPrimary(
        primaryUri: Uri,
        folder: DocumentFile,
        previous: PublishedFolder,
        needsCheckpoint: Boolean
    ): DestinationSnapshot {
        val context = applicationContext
        val checkpoint = if (needsCheckpoint) File(context.cacheDir, "rider-cloud-upload-checkpoint.zip") else null
        return try {
            if (checkpoint != null) {
                CloudSyncManager.requestFullCheckpointUpload(context)
                if (!SyncRevisionStore.isDirty(context)) {
                    SyncRevisionStore.markLocalModified(context, contentChanged = false)
                }
                uploadTimings.value.measure(CloudUploadTimings.Phase.PREPARING) {
                    TopicLibraryRepository.createFreshBackup(context, checkpoint).getOrThrow()
                }
            }
            requireActiveUpload()
            val revision = if (checkpoint != null) requireNotNull(SyncRevisionStore.revisionInside(checkpoint))
                else SyncRevisionStore.currentOrNextRevision(context)
            val entries = DeltaCloudTransport.uploadEntries(context, checkpoint)
            SyncRevisionStore.pendingRemote(context)?.let { throw CloudRevisionNotReady("Review the newer cloud version before uploading.") }
            CloudSyncManager.updateDestinationSyncState(
                context, CloudSyncManager.Destination.PRIMARY, CloudSyncManager.DestinationSyncState.SYNCING,
                "Updating authoritative Cloud 1…"
            )
            val stats = uploadDestination(folder, checkpoint, revision, entries, previous) { stagedPrefix ->
                if (CloudSyncManager.destinationUri(context) != primaryUri ||
                    readPublication(folder, stagedPrefix) != previous
                ) throw CloudRevisionNotReady("Cloud 1 changed while this upload was prepared. Check for the latest version and retry.")
            }
            if (!CloudSyncManager.ownsManualUpload(context, id)) throw UploadInterrupted()
            // The mirror is optional. Its provider, staging disk use, or a later interruption
            // must not roll back a successful authoritative upload.
            DeltaCloudTransport.acknowledgeUploaded(context, entries)
            if (checkpoint != null) CloudSyncManager.markFullCheckpointUploaded(context)
            val publishedRevision = revision.copy(deltaIndexSha256 = stats.indexSha256)
            val fullySynced = SyncRevisionStore.markSynced(context, publishedRevision)
            CloudSyncManager.updateDestinationSyncState(
                context, CloudSyncManager.Destination.PRIMARY, CloudSyncManager.DestinationSyncState.COMPLETED,
                "Cloud 1 updated: ${stats.uploadedObjects} object(s) uploaded"
            )
            pruneRetiredCheckpointObjects(
                folder, publishedRevision, stats, primaryUri, CloudSyncManager.Destination.PRIMARY
            )
            DestinationSnapshot(
                publishedRevision, entries, previous.revision.takeIf { checkpoint == null },
                uploaded = true, fullySynced = fullySynced
            )
        } finally {
            checkpoint?.delete()
        }
    }

    private fun mirrorSecondary(
        primaryUri: Uri,
        primaryFolder: DocumentFile,
        secondaryUri: Uri,
        primary: DestinationSnapshot
    ) {
        val context = applicationContext
        requireActiveUpload()
        val secondaryFolder = uploadTimings.value.measure(CloudUploadTimings.Phase.CHECKING) {
            writableFolder(secondaryUri)
        } ?: error("Restore Cloud 2 access before retrying.")
        val actualPrimary = uploadTimings.value.measure(CloudUploadTimings.Phase.CHECKING) { readPublication(primaryFolder) }
        if (CloudSyncManager.destinationUri(context) != primaryUri || actualPrimary.revision != primary.revision) {
            throw CloudRevisionNotReady("Cloud 1 changed during mirroring. Check for the latest version and retry.")
        }
        val authoritativeEntries = requireNotNull(actualPrimary.index) { "Cloud 1’s published index could not be verified." }
        val secondary = uploadTimings.value.measure(CloudUploadTimings.Phase.CHECKING) {
            readPublication(secondaryFolder, allowIndexRepair = true)
        }
        if (secondary.checkpoint != null && secondary.revision?.revisionId == primary.revision.revisionId &&
            secondary.index == authoritativeEntries
        ) {
            CloudSyncManager.updateDestinationSyncState(
                context, CloudSyncManager.Destination.SECONDARY, CloudSyncManager.DestinationSyncState.COMPLETED,
                "Already matches Cloud 1"
            )
            return
        }
        // A healthy mirror of the exact preceding primary can use the same local delta.
        // For every other case, stage the published primary revision, never the live local library.
        val incremental = primary.uploaded && primary.previous?.deltaIndexSha256 != null &&
            primary.previous == secondary.revision && secondary.checkpoint != null && secondary.index != null &&
            !CloudSyncManager.destinationStatus(context, CloudSyncManager.Destination.SECONDARY, true).state.failed
        CloudSyncManager.updateDestinationSyncState(
            context, CloudSyncManager.Destination.SECONDARY, CloudSyncManager.DestinationSyncState.SYNCING,
            if (incremental) "Mirroring the Cloud 1 update…" else "Rebuilding Cloud 2 from the verified Cloud 1 backup…"
        )
        val checkpoint = if (incremental) null else requireNotNull(
            CloudSyncManager.downloadRemoteFullBackup(context, expectedRevisionId = primary.revision.revisionId)
        ) { "Cloud 1’s published backup could not be read for mirroring." }
        try {
            requireActiveUpload()
            if (CloudSyncManager.destinationUri(context) != primaryUri ||
                CloudSyncManager.destinationUri(context, CloudSyncManager.Destination.SECONDARY) != secondaryUri ||
                readPublication(primaryFolder) != actualPrimary
            ) throw CloudRevisionNotReady("The cloud destination or Cloud 1 version changed during mirroring.")
            if (checkpoint != null) {
                check(SyncRevisionStore.revisionInside(checkpoint)?.revisionId == primary.revision.revisionId)
                check(DeltaCloudTransport.uploadEntries(context, checkpoint) == authoritativeEntries)
            }
            val stats = uploadDestination(
                secondaryFolder, checkpoint, primary.revision,
                if (incremental) primary.entries else authoritativeEntries, secondary
            ) { stagedPrefix ->
                if (CloudSyncManager.destinationUri(context) != primaryUri ||
                    CloudSyncManager.destinationUri(context, CloudSyncManager.Destination.SECONDARY) != secondaryUri ||
                    readPublication(primaryFolder) != actualPrimary ||
                    readPublication(secondaryFolder, stagedPrefix, allowIndexRepair = true) != secondary
                ) throw CloudRevisionNotReady("A cloud destination changed while the mirror was prepared. Check both versions and retry.")
            }
            if (!CloudSyncManager.ownsManualUpload(context, id)) throw UploadInterrupted()
            CloudSyncManager.updateDestinationSyncState(
                context, CloudSyncManager.Destination.SECONDARY, CloudSyncManager.DestinationSyncState.COMPLETED,
                if (incremental) "Cloud 2 mirror updated: ${stats.uploadedObjects} object(s) uploaded"
                else "Cloud 2 was rebuilt from the verified Cloud 1 backup"
            )
            pruneRetiredCheckpointObjects(
                secondaryFolder, primary.revision.copy(deltaIndexSha256 = stats.indexSha256), stats,
                secondaryUri, CloudSyncManager.Destination.SECONDARY
            )
        } finally {
            checkpoint?.delete()
        }
    }

    private fun pruneRetiredCheckpointObjects(
        folder: DocumentFile,
        published: CloudRevision,
        stats: DeltaCloudTransport.Stats,
        uri: Uri,
        destination: CloudSyncManager.Destination
    ) {
        if (stats.retiredCheckpointObjects.isEmpty()) return
        val context = applicationContext
        // Compaction is optional after publication. Refuse to remove anything if another
        // edit, folder change, interrupted transaction, or writer has become visible.
        runCatching {
            val objects = folder.findFile(DeltaCloudTransport.OBJECT_DIRECTORY) ?: return
            for (candidate in stats.retiredCheckpointObjects) {
                if (!CloudSyncManager.ownsManualUpload(context, id) || !CloudSyncManager.isNetworkReady(context) ||
                    CloudSyncManager.destinationUri(context, destination) != uri ||
                    SyncRevisionStore.isDirty(context) || readPublication(folder).revision != published ||
                    folder.listFiles().any { it.name?.let(CloudFilePublication::isTransactionFile) == true }
                ) return
                val name = candidate.name ?: continue
                if (objects.findFile(name)?.uri == candidate.uri) candidate.delete()
            }
        }
    }

    private fun quotaRetryMessage(destination: CloudSyncManager.Destination): String {
        CloudSyncManager.scheduleQuotaRetry(applicationContext, id)
        val label = if (destination == CloudSyncManager.Destination.PRIMARY) "Cloud 1" else "Cloud 2"
        return "$label storage is full. ${CloudStorageFailure.resolution} A background retry is scheduled."
    }

    private fun readPublication(
        folder: DocumentFile,
        ownStagingPrefix: String? = null,
        allowIndexRepair: Boolean = false
    ): PublishedFolder {
        val files = CloudDirectorySnapshot.query(applicationContext, folder.uri)
        fun canonical(name: String): CloudDirectoryEntry? = files.file(name)
        fun CloudDirectoryEntry.readText(): String = applicationContext.contentResolver.openInputStream(uriIn(folder.uri))
            ?.bufferedReader()?.use { it.readText() }
            ?: throw CloudRevisionNotReady("Cloud could not read $name. Wait for the provider, then retry.")

        val state = canonical(SyncRevisionStore.REMOTE_STATE_FILE)
        val checkpoint = canonical(DeltaCloudTransport.FULL_BACKUP_NAME)
        val indexText = canonical(DeltaCloudTransport.INDEX_FILE)?.readText()
        val revision = state?.let {
            SyncRevisionStore.parse(it.readText())
                ?: throw CloudRevisionNotReady("The cloud state is incomplete. Wait for the provider, then retry.")
        }
        val hasInterruptedPublication = files.entries.any { entry ->
            CloudFilePublication.isTransactionFile(entry.name) &&
                (ownStagingPrefix == null || !entry.name.startsWith(ownStagingPrefix))
        }
        if (hasInterruptedPublication && (state == null || checkpoint == null || indexText == null)) {
            throw CloudRevisionNotReady("A cloud publication is incomplete. Wait for the provider and retry. If it persists, preserve the staged and previous files for recovery.")
        }
        val index = indexText?.let { text ->
            try {
                DeltaCloudTransport.parsePublishedIndex(text, revision?.deltaIndexSha256)
            } catch (error: CloudRevisionNotReady) {
                if (!allowIndexRepair || hasInterruptedPublication) throw error
                null
            }
        }
        if (!allowIndexRepair && revision?.deltaIndexSha256 != null && (index == null || checkpoint == null)) {
            throw CloudRevisionNotReady("The checkpoint or index named by Cloud 1 is unavailable. Wait for the provider, then retry.")
        }
        return PublishedFolder(revision, checkpoint?.uriIn(folder.uri), index, indexText?.let(DeltaContentHash::sha256))
    }

    private data class PublishedFolder(
        val revision: CloudRevision?,
        val checkpoint: Uri?,
        val index: List<DeltaChangeJournal.Entry>?,
        val indexFingerprint: String?
    )

    private data class DestinationSnapshot(
        val revision: CloudRevision,
        val entries: List<DeltaChangeJournal.Entry>,
        val previous: CloudRevision?,
        val uploaded: Boolean,
        val fullySynced: Boolean
    )

    private fun requireActiveUpload() {
        if (!CloudSyncManager.ownsManualUpload(applicationContext, id)) throw UploadInterrupted()
        val problem = CloudSyncManager.connectionProblem(applicationContext)
            ?: ManualUploadPolicy.INTERRUPTED.takeIf { isStopped }
        if (problem != null) {
            CloudSyncManager.pauseManualUpload(applicationContext, id, problem)
            throw UploadInterrupted()
        }
    }

    private fun failPreparation(error: Exception): Result {
        if (error is UploadInterrupted || runCatching { requireActiveUpload() }.isFailure) return Result.failure()
        CloudSyncManager.updateDestinationWaitingState(
            applicationContext,
            CloudSyncManager.Destination.PRIMARY,
            CloudSyncManager.DestinationSyncState.FAILED,
            "Upload preparation failed: ${error.message ?: error.javaClass.simpleName}"
        )
        CloudSyncManager.prepareCompleteRetry(applicationContext)
        CloudSyncManager.updateSyncState(
            applicationContext,
            CloudSyncManager.SyncState.FAILED,
            "Upload failed: ${error.message ?: error.javaClass.simpleName}. Your local changes are safe; tap Retry."
        )
        return Result.failure()
    }

    private fun pauseForRemoteReview(revision: CloudRevision): Result {
        CloudSyncManager.updateSyncState(
            applicationContext,
            CloudSyncManager.SyncState.CLOUD_UPDATE_AVAILABLE,
            "Cloud update available from ${revision.deviceName}. Open Rider Notes to choose."
        )
        return Result.success()
    }

    private fun recordFailure(destination: CloudSyncManager.Destination, error: Throwable) {
        val state = if (CloudStorageFailure.isQuotaExceeded(error)) {
            CloudSyncManager.DestinationSyncState.STORAGE_FULL
        } else CloudSyncManager.DestinationSyncState.FAILED
        CloudSyncManager.updateDestinationSyncState(
            applicationContext, destination, state, CloudStorageFailure.message(error)
        )
    }

    private fun uploadDestination(
        folder: DocumentFile,
        checkpoint: File?,
        revision: CloudRevision,
        entries: List<DeltaChangeJournal.Entry>,
        previous: PublishedFolder,
        beforePublish: (String) -> Unit
    ): DeltaCloudTransport.Stats {
        requireActiveUpload()
        return DeltaCloudTransport.uploadDestination(
            applicationContext,
            folder,
            checkpoint,
            entries,
            ::requireActiveUpload,
            publishRevision = revision,
            beforePublish = beforePublish,
            previousEntries = previous.index?.takeIf { previous.revision?.deltaIndexSha256 != null }.orEmpty(),
            timings = uploadTimings.value
        )
    }

    companion object {
        const val KEY_CHECK_ONLY = "check_only"
        const val KEY_MANUAL_UPLOAD = "manual_upload_authorized"
    }

    private class UploadInterrupted : Exception()
}

class CloudUploadQueueTimeoutWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        inputData.getString(KEY_UPLOAD_ID)?.let { CloudSyncManager.expireQueuedUpload(applicationContext, it) }
        return Result.success()
    }

    companion object {
        internal const val KEY_UPLOAD_ID = "manual_upload_id"
    }
}
