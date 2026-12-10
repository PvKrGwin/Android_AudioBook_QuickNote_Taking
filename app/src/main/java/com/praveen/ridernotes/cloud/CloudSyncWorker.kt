package com.praveen.ridernotes.cloud

import android.content.Context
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
    override fun doWork(): Result {
        val manualUploadAuthorized = inputData.getBoolean(KEY_MANUAL_UPLOAD, false)
        val checkOnly = inputData.getBoolean(KEY_CHECK_ONLY, false) || !manualUploadAuthorized
        if (checkOnly) return checkForRemoteUpdate()
        if (!CloudSyncManager.beginManualUpload(applicationContext, id, runAttemptCount)) return Result.failure()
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
            }
            Result.success()
        }.getOrElse { Result.failure() }
    }

    private fun uploadChanges(): Result {
        val primaryUri = CloudSyncManager.destinationUri(applicationContext) ?: return Result.success()
        val destinations = CloudSyncManager.configuredDestinations(applicationContext)
            .map { (destination, uri) ->
                destination to DocumentFile.fromTreeUri(applicationContext, uri)
            }
        if (destinations.isEmpty()) return Result.success()
        val primaryFolder = destinations
            .firstOrNull { it.first == CloudSyncManager.Destination.PRIMARY }
            ?.second
            ?.takeIf(DocumentFile::canWrite)
        val secondaryConfigured = destinations.any {
            it.first == CloudSyncManager.Destination.SECONDARY
        }
        val secondaryFolder = destinations
            .firstOrNull { it.first == CloudSyncManager.Destination.SECONDARY }
            ?.second
            ?.takeIf(DocumentFile::canWrite)
        requireActiveUpload()
        if (primaryFolder == null) {
            CloudSyncManager.updateDestinationWaitingState(
                applicationContext,
                CloudSyncManager.Destination.PRIMARY,
                CloudSyncManager.DestinationSyncState.FAILED,
                "Authoritative Cloud 1 folder is unavailable or not writable"
            )
            if (secondaryConfigured) {
                CloudSyncManager.updateDestinationWaitingState(
                    applicationContext,
                    CloudSyncManager.Destination.SECONDARY,
                    CloudSyncManager.DestinationSyncState.PENDING,
                    "Not attempted until authoritative Cloud 1 is available"
                )
            }
            CloudSyncManager.prepareCompleteRetry(applicationContext)
            CloudSyncManager.updateSyncState(
                applicationContext,
                CloudSyncManager.SyncState.FAILED,
                "Cloud 1 is unavailable. Restore Cloud 1 access, then retry."
            )
            return Result.failure()
        }
        if (secondaryConfigured && secondaryFolder == null) {
            CloudSyncManager.updateDestinationWaitingState(
                applicationContext,
                CloudSyncManager.Destination.SECONDARY,
                CloudSyncManager.DestinationSyncState.FAILED,
                "Cloud 2 is unavailable; Cloud 1 will still be updated"
            )
        }

        var stagedCheckpoint: File? = null
        return try {
            val remoteRevision = CloudSyncManager.remoteRevision(applicationContext)
            requireActiveUpload()
            if (CloudSyncManager.destinationUri(applicationContext) != primaryUri) return Result.success()
            val lastSynced = SyncRevisionStore.lastSyncedRevision(applicationContext)
            val dirty = SyncRevisionStore.isDirty(applicationContext)
            SyncRevisionStore.pendingRemoteReview(applicationContext, remoteRevision, primaryUri)?.let {
                return pauseForRemoteReview(it)
            }
            CloudSyncManager.updateSyncState(
                applicationContext,
                CloudSyncManager.SyncState.SYNCING,
                "Uploading Rider Notes changes…"
            )
            val fullCheckpointRequested =
                CloudSyncManager.fullCheckpointUploadPending(applicationContext)
            val primaryNeedsCheckpoint = fullCheckpointRequested ||
                primaryFolder.findFile(DeltaCloudTransport.INDEX_FILE) == null ||
                primaryFolder.findFile(DeltaCloudTransport.FULL_BACKUP_NAME) == null
            if (primaryNeedsCheckpoint) CloudSyncManager.requestFullCheckpointUpload(applicationContext)
            val secondaryRemoteRevision = secondaryFolder?.let {
                CloudSyncManager.remoteRevision(
                    applicationContext,
                    CloudSyncManager.Destination.SECONDARY
                )
            }
            val secondaryStatus = CloudSyncManager.status(applicationContext).secondaryUpload
            val secondaryMissingBaseline = secondaryFolder != null && (
                secondaryFolder.findFile(DeltaCloudTransport.INDEX_FILE) == null ||
                    secondaryFolder.findFile(DeltaCloudTransport.FULL_BACKUP_NAME) == null
                )
            requireActiveUpload()
            TopicLibraryRepository.reconcileDeltaSnapshot(applicationContext)
            val hasPendingDeltas = DeltaChangeJournal.pending(applicationContext).isNotEmpty()
            val secondaryIndexMatches = if (hasPendingDeltas) {
                // The destination is expected to differ while a new local delta is pending.
                true
            } else {
                secondaryFolder?.let {
                    DeltaCloudTransport.indexMatches(applicationContext, it)
                } ?: false
            }
            val secondaryNeedsRebuild = secondaryFolder != null && (
                fullCheckpointRequested ||
                    secondaryMissingBaseline ||
                    secondaryStatus.state.failed ||
                    secondaryRemoteRevision == null ||
                    secondaryRemoteRevision.revisionId != lastSynced ||
                    !secondaryIndexMatches
                )
            requireActiveUpload()
            if (hasPendingDeltas && !dirty) {
                // Defensive reconciliation catches any future file writer which forgets
                // to call markLocalModified after changing a transcript or attachment.
                SyncRevisionStore.markLocalModified(applicationContext)
            }
            val hasLocalWork = SyncRevisionStore.isDirty(applicationContext) || hasPendingDeltas
            if (!hasLocalWork &&
                remoteRevision?.revisionId == lastSynced &&
                !primaryNeedsCheckpoint &&
                secondaryConfigured && secondaryFolder == null
            ) {
                CloudSyncManager.updateDestinationSyncState(
                    applicationContext,
                    CloudSyncManager.Destination.PRIMARY,
                    CloudSyncManager.DestinationSyncState.COMPLETED,
                    "Already up to date; Cloud 2 was not available"
                )
                CloudSyncManager.updateSyncState(
                    applicationContext,
                    CloudSyncManager.SyncState.FAILED,
                    "Cloud 1 is current, but Cloud 2 is unavailable. Restore access and retry."
                )
                return Result.failure()
            }
            val secondaryAlreadyCurrent = !secondaryConfigured || (
                secondaryFolder != null &&
                    !secondaryNeedsRebuild &&
                    secondaryRemoteRevision?.revisionId == lastSynced
                )
            if (!hasLocalWork &&
                remoteRevision != null && remoteRevision.revisionId == lastSynced &&
                !primaryNeedsCheckpoint && secondaryAlreadyCurrent
            ) {
                CloudSyncManager.updateDestinationSyncState(
                    applicationContext,
                    CloudSyncManager.Destination.PRIMARY,
                    CloudSyncManager.DestinationSyncState.COMPLETED,
                    "Already up to date"
                )
                if (secondaryConfigured) {
                    CloudSyncManager.updateDestinationSyncState(
                        applicationContext,
                        CloudSyncManager.Destination.SECONDARY,
                        CloudSyncManager.DestinationSyncState.COMPLETED,
                        "Already matches Cloud 1"
                    )
                }
                CloudSyncManager.updateSyncState(
                    applicationContext,
                    CloudSyncManager.SyncState.UP_TO_DATE,
                    "Up to date with cloud folder"
                )
                return Result.success()
            }

            if (!SyncRevisionStore.isDirty(applicationContext) &&
                (primaryNeedsCheckpoint || secondaryNeedsRebuild)
            ) {
                SyncRevisionStore.markLocalModified(applicationContext, contentChanged = false)
            }
            val checkpoint = if (primaryNeedsCheckpoint || secondaryNeedsRebuild) {
                val stage = File(applicationContext.cacheDir, "rider-cloud-upload-checkpoint.zip")
                stagedCheckpoint = stage
                TopicLibraryRepository.createFreshBackup(applicationContext, stage).getOrThrow()
            } else null
            requireActiveUpload()
            val localRevision = checkpoint?.let(SyncRevisionStore::revisionInside)
                ?: SyncRevisionStore.currentOrNextRevision(applicationContext)
            val uploadEntries = DeltaCloudTransport.uploadEntries(applicationContext, checkpoint)
            if (CloudSyncManager.destinationUri(applicationContext) != primaryUri) return Result.success()
            SyncRevisionStore.pendingRemote(applicationContext)?.let { return pauseForRemoteReview(it) }
            val destinationStats = mutableMapOf<CloudSyncManager.Destination, DeltaCloudTransport.Stats>()
            val destinationFailures = mutableMapOf<CloudSyncManager.Destination, Throwable>()
            CloudSyncManager.updateDestinationSyncState(
                applicationContext,
                CloudSyncManager.Destination.PRIMARY,
                CloudSyncManager.DestinationSyncState.SYNCING,
                "Updating authoritative Cloud 1…"
            )
            val primaryResult = runCatching {
                uploadDestination(
                    primaryFolder,
                    checkpoint.takeIf { primaryNeedsCheckpoint },
                    localRevision,
                    uploadEntries
                )
            }
            primaryResult.onSuccess { stats ->
                requireActiveUpload()
                destinationStats[CloudSyncManager.Destination.PRIMARY] = stats
                CloudSyncManager.updateDestinationSyncState(
                    applicationContext,
                    CloudSyncManager.Destination.PRIMARY,
                    CloudSyncManager.DestinationSyncState.COMPLETED,
                    "Cloud 1 updated: ${stats.uploadedObjects} object(s) uploaded"
                )
            }.onFailure { error ->
                if (error is UploadInterrupted) throw error
                requireActiveUpload()
                destinationFailures[CloudSyncManager.Destination.PRIMARY] = error
                recordFailure(CloudSyncManager.Destination.PRIMARY, error)
            }
            if (primaryResult.isFailure) {
                if (secondaryConfigured) {
                    CloudSyncManager.updateDestinationWaitingState(
                        applicationContext,
                        CloudSyncManager.Destination.SECONDARY,
                        CloudSyncManager.DestinationSyncState.PENDING,
                        "Not attempted because authoritative Cloud 1 failed"
                    )
                }
                CloudSyncManager.prepareCompleteRetry(applicationContext)
                CloudSyncManager.updateSyncState(
                    applicationContext,
                    CloudSyncManager.SyncState.FAILED,
                    if (primaryResult.exceptionOrNull()?.let(CloudStorageFailure::isQuotaExceeded) == true) {
                        "Cloud 1 storage is full. ${CloudStorageFailure.resolution}"
                    } else "Cloud 1 upload failed. Your local changes are safe; tap retry."
                )
                return Result.failure()
            }

            if (secondaryConfigured && secondaryFolder != null) {
                requireActiveUpload()
                CloudSyncManager.updateDestinationSyncState(
                    applicationContext,
                    CloudSyncManager.Destination.SECONDARY,
                    CloudSyncManager.DestinationSyncState.SYNCING,
                    if (secondaryNeedsRebuild) {
                        "Cloud 2 deviation detected — rebuilding from the latest Cloud 1 base…"
                    } else {
                        "Mirroring the Cloud 1 update…"
                    }
                )
                runCatching {
                    uploadDestination(
                        secondaryFolder,
                        checkpoint.takeIf { secondaryNeedsRebuild },
                        localRevision,
                        uploadEntries
                    )
                }.onSuccess { stats ->
                    requireActiveUpload()
                    destinationStats[CloudSyncManager.Destination.SECONDARY] = stats
                    CloudSyncManager.updateDestinationSyncState(
                        applicationContext,
                        CloudSyncManager.Destination.SECONDARY,
                        CloudSyncManager.DestinationSyncState.COMPLETED,
                        if (secondaryNeedsRebuild) {
                            "Cloud 2 was behind or incomplete and was rebuilt from Cloud 1"
                        } else {
                            "Cloud 2 mirror updated: ${stats.uploadedObjects} object(s) uploaded"
                        }
                    )
                }.onFailure { error ->
                    if (error is UploadInterrupted) throw error
                    requireActiveUpload()
                    destinationFailures[CloudSyncManager.Destination.SECONDARY] = error
                    recordFailure(CloudSyncManager.Destination.SECONDARY, error)
                }
            } else if (secondaryConfigured) {
                destinationFailures[CloudSyncManager.Destination.SECONDARY] =
                    IllegalStateException("Cloud 2 provider or folder is unavailable")
            }

            // Cloud 1 is the authority. Once it succeeds, local deltas are acknowledged even
            // when the optional mirror fails; the next retry rebuilds Cloud 2 from Cloud 1.
            requireActiveUpload()
            DeltaCloudTransport.acknowledgeUploaded(applicationContext, uploadEntries)
            if (primaryNeedsCheckpoint) CloudSyncManager.markFullCheckpointUploaded(applicationContext)
            val fullySynced = SyncRevisionStore.markSynced(applicationContext, localRevision)
            if (destinationFailures.containsKey(CloudSyncManager.Destination.SECONDARY)) {
                CloudSyncManager.updateSyncState(
                    applicationContext,
                    CloudSyncManager.SyncState.FAILED,
                    if (destinationFailures[CloudSyncManager.Destination.SECONDARY]
                            ?.let(CloudStorageFailure::isQuotaExceeded) == true
                    ) {
                        "Cloud 2 storage is full. ${CloudStorageFailure.resolution}"
                    } else "Cloud 1 is current, but Cloud 2 failed. Tap retry to rebuild Cloud 2."
                )
                return Result.failure()
            }
            if (fullySynced) {
                CloudSyncManager.updateSyncState(
                    applicationContext,
                    CloudSyncManager.SyncState.COMPLETED,
                    if (secondaryConfigured) {
                        "Cloud 1 and Cloud 2 are current"
                    } else {
                        "Cloud 1 is current"
                    }
                )
                CloudSyncManager.reportUploadCompletion()
            } else {
                CloudSyncManager.markLocalChange(applicationContext, afterUpload = true)
            }
            Result.success()
        } catch (error: Exception) {
            failPreparation(error)
        } finally {
            stagedCheckpoint?.delete()
        }
    }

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
        entries: List<DeltaChangeJournal.Entry>
    ): DeltaCloudTransport.Stats {
        requireActiveUpload()
        val stats = DeltaCloudTransport.uploadDestination(
            applicationContext,
            folder,
            checkpoint,
            entries,
            ::requireActiveUpload
        )
        // Once the index is written, publish its matching revision before checking again.
        DeltaCloudTransport.writeText(
            applicationContext, folder, SyncRevisionStore.REMOTE_STATE_FILE,
            SyncRevisionStore.toJson(revision.copy(deltaIndexSha256 = stats.indexSha256)).toString(2)
        )
        return stats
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
