package com.praveen.ridernotes.cloud

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.praveen.ridernotes.common.CloudStorageFailure
import com.praveen.ridernotes.recording.PhoneBattery
import com.praveen.ridernotes.topics.TopicLibraryRepository

class CloudSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {
    override fun doWork(): Result {
        val manualUploadAuthorized = inputData.getBoolean(KEY_MANUAL_UPLOAD, false)
        val checkOnly = inputData.getBoolean(KEY_CHECK_ONLY, false) || !manualUploadAuthorized
        if (CloudSyncManager.mode(applicationContext) == CloudSyncManager.Mode.OFF) {
            return Result.success()
        }
        if (CloudSyncManager.destinationUri(
                applicationContext,
                CloudSyncManager.Destination.PRIMARY
            ) == null
        ) {
            return Result.success()
        }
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

        return try {
            val remoteRevision = CloudSyncManager.remoteRevision(applicationContext)
            val lastSynced = SyncRevisionStore.lastSyncedRevision(applicationContext)
            val dirty = SyncRevisionStore.isDirty(applicationContext)
            if (remoteRevision != null && SyncRevisionStore.shouldBlockForRemote(
                    remoteRevisionId = remoteRevision.revisionId,
                    lastSyncedRevisionId = lastSynced,
                    remoteDeviceId = remoteRevision.deviceId,
                    localDeviceId = SyncRevisionStore.deviceId(applicationContext),
                    localDirty = dirty,
                    localParentRevisionId = SyncRevisionStore.revisionForDisplay(applicationContext)
                        ?.parentRevisionId
                )
            ) {
                val local = if (dirty) SyncRevisionStore.currentOrNextRevision(applicationContext) else null
                if (!dirty || local?.parentRevisionId != remoteRevision.revisionId) {
                    SyncRevisionStore.setPendingRemote(applicationContext, remoteRevision)
                    CloudSyncManager.updateSyncState(
                        applicationContext,
                        CloudSyncManager.SyncState.CLOUD_UPDATE_AVAILABLE,
                        "Cloud update available from ${remoteRevision.deviceName}; open Rider Notes to choose"
                    )
                    return Result.success()
                }
            }
            if (checkOnly) {
                if (dirty) {
                    CloudSyncManager.markLocalChange(applicationContext)
                } else {
                    CloudSyncManager.updateSyncState(
                        applicationContext,
                        CloudSyncManager.SyncState.UP_TO_DATE,
                        "Up to date with cloud folder"
                    )
                }
                return Result.success()
            }
            if (PhoneBattery.lowPercent(applicationContext) != null) {
                destinations.forEach { (destination, _) ->
                    CloudSyncManager.updateDestinationWaitingState(
                        applicationContext, destination, CloudSyncManager.DestinationSyncState.PENDING,
                        "Sync paused for low battery. Connect a charger to continue."
                    )
                }
                CloudSyncManager.updateSyncState(
                    applicationContext, CloudSyncManager.SyncState.RECOMMENDED,
                    "Sync paused for low battery. Your local changes are safe."
                )
                return Result.retry()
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
                SyncRevisionStore.markLocalModified(applicationContext)
            }
            val checkpoint = if (primaryNeedsCheckpoint || secondaryNeedsRebuild) {
                TopicLibraryRepository.createFreshBackup(applicationContext).getOrThrow()
            } else null
            val localRevision = checkpoint?.let(SyncRevisionStore::revisionInside)
                ?: SyncRevisionStore.currentOrNextRevision(applicationContext)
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
                    localRevision
                )
            }
            primaryResult.onSuccess { stats ->
                destinationStats[CloudSyncManager.Destination.PRIMARY] = stats
                CloudSyncManager.updateDestinationSyncState(
                    applicationContext,
                    CloudSyncManager.Destination.PRIMARY,
                    CloudSyncManager.DestinationSyncState.COMPLETED,
                    "Cloud 1 updated: ${stats.uploadedObjects} object(s) uploaded"
                )
            }.onFailure { error ->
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
                        localRevision
                    )
                }.onSuccess { stats ->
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
                    destinationFailures[CloudSyncManager.Destination.SECONDARY] = error
                    recordFailure(CloudSyncManager.Destination.SECONDARY, error)
                }
            } else if (secondaryConfigured) {
                destinationFailures[CloudSyncManager.Destination.SECONDARY] =
                    IllegalStateException("Cloud 2 provider or folder is unavailable")
            }

            // Cloud 1 is the authority. Once it succeeds, local deltas are acknowledged even
            // when the optional mirror fails; the next retry rebuilds Cloud 2 from Cloud 1.
            DeltaCloudTransport.acknowledgeUploaded(applicationContext)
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
            } else {
                CloudSyncManager.markLocalChange(applicationContext)
            }
            Result.success()
        } catch (error: Exception) {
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
                "Upload failed: ${error.javaClass.simpleName}. Press retry to upload everything again."
            )
            Result.failure()
        }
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
        checkpoint: java.io.File?,
        revision: CloudRevision
    ): DeltaCloudTransport.Stats {
        val stats = DeltaCloudTransport.uploadDestination(
            applicationContext,
            folder,
            checkpoint
        )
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
}
