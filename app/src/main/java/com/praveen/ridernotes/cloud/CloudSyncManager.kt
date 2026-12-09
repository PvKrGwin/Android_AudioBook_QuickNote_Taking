package com.praveen.ridernotes.cloud

import com.praveen.ridernotes.common.DeviceStorage

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import java.io.File
import java.util.concurrent.TimeUnit

object CloudSyncManager {
    // Send to one active foreground listener, with no pending chime to replay on resume.
    private val uploadCompletions = Channel<Unit>()
    internal val completedUploads = uploadCompletions.receiveAsFlow()

    internal fun reportUploadCompletion() {
        uploadCompletions.trySend(Unit)
    }

    enum class Destination(val label: String, internal val key: String) {
        PRIMARY("Cloud 1 (primary)", "primary"),
        SECONDARY("Cloud 2 (secondary mirror)", "secondary")
    }

    enum class Mode(val label: String) {
        OFF("Off"),
        WIFI_ONLY("Wi-Fi only"),
        ANY_NETWORK("Wi-Fi or mobile data")
    }

    enum class SyncState {
        DISABLED,
        UP_TO_DATE,
        RECOMMENDED,
        OFFLINE_PENDING,
        QUEUED,
        SYNCING,
        FAILED,
        COMPLETED,
        CLOUD_UPDATE_AVAILABLE
    }

    enum class DestinationSyncState {
        NOT_CONFIGURED,
        PENDING,
        QUEUED,
        SYNCING,
        COMPLETED,
        FAILED,
        STORAGE_FULL;

        val failed: Boolean get() = this == FAILED || this == STORAGE_FULL
    }

    data class DestinationStatus(
        val state: DestinationSyncState,
        val message: String,
        val updatedAtEpochMs: Long? = null
    )

    data class Status(
        val destinationName: String?,
        val mode: Mode,
        val message: String,
        val destinationPath: String? = null,
        val destinationWebUrl: String? = null,
        val secondaryDestinationName: String? = null,
        val secondaryDestinationPath: String? = null,
        val secondaryDestinationWebUrl: String? = null,
        val syncRecommended: Boolean = false,
        val pendingRemote: CloudRevision? = null,
        val localRevision: CloudRevision? = null,
        val cloudRevision: CloudRevision? = null,
        val syncState: SyncState = SyncState.DISABLED,
        val primaryUpload: DestinationStatus = DestinationStatus(
            DestinationSyncState.NOT_CONFIGURED,
            "Not configured"
        ),
        val secondaryUpload: DestinationStatus = DestinationStatus(
            DestinationSyncState.NOT_CONFIGURED,
            "Not configured"
        )
    )

    fun destinationUri(
        context: Context,
        destination: Destination = Destination.PRIMARY
    ): Uri? = preferences(context)
        .getString(treeUriKey(destination), null)
        ?.let(Uri::parse)

    fun configuredDestinations(context: Context): List<Pair<Destination, Uri>> =
        Destination.values().mapNotNull { destination ->
            destinationUri(context, destination)?.let { destination to it }
        }

    internal fun destinationDocument(
        context: Context,
        destination: Destination = Destination.PRIMARY
    ): DocumentFile? = destinationUri(context, destination)
        ?.let { DocumentFile.fromTreeUri(context, it) }

    fun status(context: Context): Status {
        val uri = destinationUri(context)
        val secondaryUri = destinationUri(context, Destination.SECONDARY)
        val name = uri?.let {
            runCatching { DocumentFile.fromTreeUri(context, it)?.name }.getOrNull()
        }
        val secondaryName = secondaryUri?.let {
            runCatching { DocumentFile.fromTreeUri(context, it)?.name }.getOrNull()
        }
        val selectedMode = mode(context)
        val dirty = SyncRevisionStore.syncRecommended(context)
        val prefs = preferences(context)
        val storedState = if (!prefs.contains(KEY_SYNC_STATE)) {
            if (dirty) SyncState.RECOMMENDED else SyncState.UP_TO_DATE
        } else runCatching {
            SyncState.valueOf(prefs.getString(KEY_SYNC_STATE, SyncState.DISABLED.name)!!)
        }.getOrDefault(SyncState.DISABLED)
        val primaryUpload = destinationStatus(context, Destination.PRIMARY, uri != null)
        val secondaryUpload = destinationStatus(
            context,
            Destination.SECONDARY,
            secondaryUri != null
        )
        val destinationFailed = primaryUpload.state.failed || secondaryUpload.state.failed
        val destinationPending = primaryUpload.state == DestinationSyncState.PENDING ||
            secondaryUpload.state == DestinationSyncState.PENDING
        val effectiveState = when {
            uri == null || selectedMode == Mode.OFF -> SyncState.DISABLED
            SyncRevisionStore.pendingRemote(context) != null -> SyncState.CLOUD_UPDATE_AVAILABLE
            destinationFailed && storedState in setOf(SyncState.QUEUED, SyncState.SYNCING) -> storedState
            storedState == SyncState.FAILED || destinationFailed -> SyncState.FAILED
            dirty && storedState !in setOf(SyncState.QUEUED, SyncState.SYNCING) ->
                if (isNetworkReady(context, selectedMode)) SyncState.RECOMMENDED
                else SyncState.OFFLINE_PENDING
            destinationPending && storedState !in setOf(SyncState.QUEUED, SyncState.SYNCING) ->
                if (isNetworkReady(context, selectedMode)) SyncState.RECOMMENDED
                else SyncState.OFFLINE_PENDING
            !dirty && storedState in setOf(
                SyncState.RECOMMENDED,
                SyncState.OFFLINE_PENDING,
                SyncState.QUEUED,
                SyncState.SYNCING,
                SyncState.CLOUD_UPDATE_AVAILABLE
            ) -> SyncState.UP_TO_DATE
            else -> storedState
        }
        return Status(
            destinationName = name ?: uri?.lastPathSegment,
            mode = selectedMode,
            message = preferences(context).getString(KEY_STATUS, "").orEmpty(),
            destinationPath = name,
            destinationWebUrl = preferences(context)
                .getString(webUrlKey(Destination.PRIMARY), null)
                ?.takeIf(String::isNotBlank),
            secondaryDestinationName = secondaryName ?: secondaryUri?.lastPathSegment,
            secondaryDestinationPath = secondaryName,
            secondaryDestinationWebUrl = preferences(context)
                .getString(webUrlKey(Destination.SECONDARY), null)
                ?.takeIf(String::isNotBlank),
            syncRecommended = dirty,
            pendingRemote = SyncRevisionStore.pendingRemote(context),
            localRevision = SyncRevisionStore.localRevisionForDisplay(context),
            cloudRevision = SyncRevisionStore.cloudRevisionForDisplay(context),
            syncState = effectiveState,
            primaryUpload = primaryUpload,
            secondaryUpload = secondaryUpload
        )
    }

    fun setDestinationWebUrl(
        context: Context,
        value: String,
        destination: Destination = Destination.PRIMARY
    ): Boolean {
        val normalized = value.trim()
        val valid = runCatching {
            val uri = Uri.parse(normalized)
            uri.scheme in setOf("https", "http") && !uri.host.isNullOrBlank()
        }.getOrDefault(false)
        if (!valid) return false
        preferences(context).edit().putString(webUrlKey(destination), normalized).apply()
        return true
    }

    fun setDestination(
        context: Context,
        uri: Uri,
        destination: Destination = Destination.PRIMARY
    ) {
        val previous = destinationUri(context, destination)
        preferences(context).edit()
            .putString(treeUriKey(destination), uri.toString())
            .putString(
                KEY_STATUS,
                "${destination.label} selected — upload the baseline to finish setup"
            )
            .putString(KEY_SYNC_STATE, SyncState.RECOMMENDED.name)
            .apply()
        if (previous != uri) {
            if (destination == Destination.PRIMARY) {
                SyncRevisionStore.clearRemoteReviewForDestinationChange(context)
            }
            preferences(context).edit().remove(webUrlKey(destination)).apply()
            clearUploadMarkers(context, destination)
            updateDestinationSyncState(
                context,
                destination,
                DestinationSyncState.PENDING,
                "Baseline upload required"
            )
            requestFullCheckpointUpload(context)
            SyncRevisionStore.markLocalModified(context)
        }
        schedule(context)
        PendingDeviceSignals.configure(context)
    }

    fun removeDestination(
        context: Context,
        destination: Destination = Destination.PRIMARY
    ) {
        val previous = destinationUri(context, destination)
        preferences(context).edit()
            .remove(treeUriKey(destination))
            .remove(webUrlKey(destination))
            .remove(destinationStateKey(destination))
            .remove(destinationMessageKey(destination))
            .remove(destinationUpdatedAtKey(destination))
            .apply()
        if (destination == Destination.PRIMARY && previous != null) {
            SyncRevisionStore.clearRemoteReviewForDestinationChange(context)
        }
        clearUploadMarkers(context, destination)
        if (configuredDestinations(context).isEmpty()) {
            WorkManager.getInstance(context).apply {
                cancelUniqueWork(PERIODIC_WORK)
                cancelUniqueWork(IMMEDIATE_WORK)
            }
        } else {
            schedule(context)
        }
        PendingDeviceSignals.configure(context)
    }

    fun mode(context: Context): Mode = runCatching {
        Mode.valueOf(preferences(context).getString(KEY_MODE, Mode.OFF.name)!!)
    }.getOrDefault(Mode.OFF)

    fun setMode(context: Context, mode: Mode) {
        preferences(context).edit()
            .putString(KEY_MODE, mode.name)
            .putString(
                KEY_SYNC_STATE,
                if (mode == Mode.OFF) SyncState.DISABLED.name
                else if (SyncRevisionStore.isDirty(context)) SyncState.RECOMMENDED.name
                else SyncState.UP_TO_DATE.name
            )
            .apply()
        schedule(context)
        PendingDeviceSignals.configure(context)
    }

    fun enqueueNow(context: Context, replaceQueuedWork: Boolean = true) {
        val selectedMode = mode(context)
        if (destinationUri(context, Destination.PRIMARY) == null || selectedMode == Mode.OFF) return
        val request = OneTimeWorkRequestBuilder<CloudSyncWorker>()
            .setConstraints(constraints(selectedMode))
            .setInputData(workDataOf(CloudSyncWorker.KEY_MANUAL_UPLOAD to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_WORK,
            if (replaceQueuedWork) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request
        )
        if (isNetworkReady(context, selectedMode)) {
            configuredDestinations(context).forEach { (destination, _) ->
                updateDestinationWaitingState(
                    context,
                    destination,
                    DestinationSyncState.QUEUED,
                    "Upload queued"
                )
            }
            updateSyncState(context, SyncState.QUEUED, "Sync queued")
        } else {
            configuredDestinations(context).forEach { (destination, _) ->
                updateDestinationWaitingState(
                    context,
                    destination,
                    DestinationSyncState.PENDING,
                    "Waiting for the required network"
                )
            }
            updateSyncState(
                context,
                SyncState.OFFLINE_PENDING,
                "Offline — sync will start automatically when the required connection returns"
            )
        }
    }

    fun noteFiles(context: Context): List<File> {
        val folder = File(context.filesDir, "voice_notes")
        val voiceFiles = folder.listFiles().orEmpty()
            .filter { it.isFile && it.extension.lowercase() in SYNCED_EXTENSIONS }
        val topicBackup = File(context.filesDir, "topic_library/RiderNotes_Topics_Backup.zip")
        val fullBackup = File(context.filesDir, "topic_library/RiderNotes_Full_Backup.zip")
        return (voiceFiles + listOfNotNull(
            topicBackup.takeIf(File::exists),
            fullBackup.takeIf(File::exists)
        ))
            .sortedBy { it.name.lowercase() }
    }

    internal fun signature(file: File): String = "${file.length()}:${file.lastModified()}"

    internal fun uploadedSignature(
        context: Context,
        destination: Destination,
        fileName: String
    ): String? = preferences(context).getString(markerKey(destination, fileName), null)

    internal fun markUploaded(context: Context, destination: Destination, file: File) {
        preferences(context).edit()
            .putString(markerKey(destination, file.name), signature(file))
            .apply()
    }

    internal fun updateStatus(context: Context, message: String) {
        preferences(context).edit().putString(KEY_STATUS, message).apply()
    }

    internal fun updateSyncState(context: Context, state: SyncState, message: String) {
        preferences(context).edit()
            .putString(KEY_SYNC_STATE, state.name)
            .putLong(KEY_SYNC_STATE_AT, System.currentTimeMillis())
            .putString(KEY_STATUS, message)
            .apply()
    }

    internal fun updateDestinationSyncState(
        context: Context,
        destination: Destination,
        state: DestinationSyncState,
        message: String,
        updatedAtEpochMs: Long = System.currentTimeMillis()
    ) {
        preferences(context).edit()
            .putString(destinationStateKey(destination), state.name)
            .putString(destinationMessageKey(destination), message)
            .putLong(destinationUpdatedAtKey(destination), updatedAtEpochMs)
            .apply()
        PendingDeviceSignals.requestExchange(context)
    }

    /**
     * Keeps the green completion acknowledgement visible briefly, then returns the idle
     * control to the ordinary up-to-date state. A new local edit always wins and prevents
     * this transition from hiding the recommended/offline state.
     *
     * @return milliseconds remaining before the completion state can settle, or 0 when
     * no delayed refresh is needed.
     */
    fun settleCompletedIfReady(context: Context): Long {
        val prefs = preferences(context)
        val state = runCatching {
            SyncState.valueOf(prefs.getString(KEY_SYNC_STATE, SyncState.DISABLED.name)!!)
        }.getOrDefault(SyncState.DISABLED)
        if (state != SyncState.COMPLETED || SyncRevisionStore.isDirty(context)) return 0L
        val elapsed = System.currentTimeMillis() - prefs.getLong(
            KEY_SYNC_STATE_AT,
            System.currentTimeMillis()
        )
        val remaining = COMPLETION_CONFIRMATION_MS - elapsed
        if (remaining > 0L) return remaining
        updateSyncState(context, SyncState.UP_TO_DATE, "Up to date with cloud folder")
        return 0L
    }

    internal fun prepareCompleteRetry(context: Context) {
        clearUploadMarkers(context)
    }

    fun requestFullCheckpointUpload(context: Context) {
        preferences(context).edit().putBoolean(KEY_FULL_CHECKPOINT_PENDING, true).apply()
    }

    internal fun fullCheckpointUploadPending(context: Context): Boolean =
        preferences(context).getBoolean(KEY_FULL_CHECKPOINT_PENDING, false)

    internal fun markFullCheckpointUploaded(context: Context) {
        preferences(context).edit().putBoolean(KEY_FULL_CHECKPOINT_PENDING, false).apply()
    }

    fun markLocalChange(context: Context) {
        val selectedMode = mode(context)
        if (destinationUri(context, Destination.PRIMARY) == null || selectedMode == Mode.OFF) return
        configuredDestinations(context).forEach { (destination, _) ->
            val current = destinationStatus(context, destination, configured = true)
            if (!current.state.failed) {
                updateDestinationSyncState(
                    context,
                    destination,
                    DestinationSyncState.PENDING,
                    "Local changes are waiting for upload"
                )
            }
        }
        updateSyncState(
            context,
            if (isNetworkReady(context, selectedMode)) SyncState.RECOMMENDED
            else SyncState.OFFLINE_PENDING,
            if (isNetworkReady(context, selectedMode)) {
                "Local changes are ready — upload is recommended"
            } else {
                "Local changes are waiting — upload will be available when internet returns"
            }
        )
    }

    internal fun updateDestinationWaitingState(
        context: Context,
        destination: Destination,
        state: DestinationSyncState,
        message: String
    ) {
        if (destinationStatus(context, destination, configured = true).state != DestinationSyncState.STORAGE_FULL) {
            updateDestinationSyncState(context, destination, state, message)
        }
    }

    fun registerStatusListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) = preferences(context).registerOnSharedPreferenceChangeListener(listener)

    fun unregisterStatusListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) = preferences(context).unregisterOnSharedPreferenceChangeListener(listener)

    fun isNetworkReady(context: Context, selectedMode: Mode = mode(context)): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return selectedMode != Mode.WIFI_ONLY ||
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun remoteRevision(
        context: Context,
        destination: Destination = Destination.PRIMARY
    ): CloudRevision? {
        val treeUri = destinationUri(context, destination) ?: return null
        val folder = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        val state = folder.findFile(SyncRevisionStore.REMOTE_STATE_FILE) ?: return null
        return runCatching {
            context.contentResolver.openInputStream(state.uri)?.bufferedReader()?.use { reader ->
                SyncRevisionStore.parse(reader.readText())
            }
        }.getOrNull()?.also {
            if (destination == Destination.PRIMARY && destinationUri(context) == treeUri) {
                SyncRevisionStore.rememberCloudRevision(context, it)
            }
        }
    }

    fun inspectRemote(context: Context): CloudRevision? {
        val primaryUri = destinationUri(context) ?: return null
        return SyncRevisionStore.pendingRemoteReview(context, remoteRevision(context), primaryUri)
    }

    fun hasRemoteFullBackup(
        context: Context,
        destination: Destination = Destination.PRIMARY
    ): Boolean {
        val treeUri = destinationUri(context, destination) ?: return false
        val folder = DocumentFile.fromTreeUri(context, treeUri) ?: return false
        return folder.findFile(FULL_BACKUP_NAME)?.isFile == true
    }

    fun downloadRemoteFullBackup(
        context: Context,
        destination: Destination = Destination.PRIMARY,
        keepEvictedMedia: Boolean = false,
        expectedRevisionId: String? = null,
        downloadedRecordings: Map<String, Uri> = emptyMap()
    ): File? {
        val treeUri = destinationUri(context, destination) ?: return null
        val folder = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        val remote = folder.findFile(FULL_BACKUP_NAME) ?: return null
        val revision = remoteRevision(context, destination)
        if (expectedRevisionId != null && revision?.revisionId != expectedRevisionId) {
            throw CloudRevisionNotReady("The cloud version changed. Check for the latest version and retry.")
        }
        val index = DeltaCloudTransport.readPublishedIndex(context, folder, revision)
        val target = File(
            context.cacheDir,
            "remote_${destination.key}_${System.currentTimeMillis()}_$FULL_BACKUP_NAME"
        )
        return runCatching {
            DeviceStorage.writeAtomically(target, remote.length().takeIf { it > 0L }) { output ->
                val input = context.contentResolver.openInputStream(remote.uri) ?: error("Cloud backup could not be opened.")
                input.use { it.copyTo(output) }
            }
            if (expectedRevisionId != null && revision?.deltaIndexSha256 == null && index != null &&
                SyncRevisionStore.revisionInside(target)?.revisionId != expectedRevisionId &&
                PendingChangeSummaryBuilder.incomingEntries(DeltaChangeJournal.entries(context), index).isEmpty()
            ) {
                throw CloudRevisionNotReady("The cloud version is newer, but its changes are not visible yet. Wait for Drive to finish syncing, then refresh the preview.")
            }
            if (revision != null && remoteRevision(context, destination) != revision) {
                throw CloudRevisionNotReady("The cloud version changed while downloading. Check for the latest version and retry.")
            }
            DeltaCloudTransport.overlayRemoteOnBackup(
                context, folder, target, revision, index, keepEvictedMedia, downloadedRecordings
            ).also {
                if (revision != null && remoteRevision(context, destination) != revision) {
                    throw CloudRevisionNotReady("The cloud version changed while preparing the restore. Please retry.")
                }
            }
        }.getOrElse { error ->
            target.delete()
            if (DeviceStorage.isFull(error)) throw DeviceStorage.Full(error)
            throw error
        }
    }

    private fun schedule(context: Context) {
        val manager = WorkManager.getInstance(context)
        val selectedMode = mode(context)
        if (destinationUri(context, Destination.PRIMARY) == null || selectedMode == Mode.OFF) {
            manager.cancelUniqueWork(PERIODIC_WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<CloudSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints(selectedMode))
            .setInputData(workDataOf(CloudSyncWorker.KEY_CHECK_ONLY to true))
            .build()
        manager.enqueueUniquePeriodicWork(
            PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    private fun constraints(mode: Mode): Constraints = Constraints.Builder()
        .setRequiredNetworkType(
            if (mode == Mode.WIFI_ONLY) NetworkType.UNMETERED else NetworkType.CONNECTED
        )
        .build()

    private fun clearUploadMarkers(
        context: Context,
        destination: Destination? = null
    ) {
        val prefs = preferences(context)
        val editor = prefs.edit()
        val prefix = destination?.let { "$MARKER_PREFIX${it.key}:" } ?: MARKER_PREFIX
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach(editor::remove)
        editor.apply()
    }

    private fun markerKey(destination: Destination, fileName: String): String =
        "$MARKER_PREFIX${destination.key}:$fileName"

    private fun destinationStatus(
        context: Context,
        destination: Destination,
        configured: Boolean
    ): DestinationStatus {
        if (!configured) {
            return DestinationStatus(DestinationSyncState.NOT_CONFIGURED, "Not configured")
        }
        val prefs = preferences(context)
        val state = runCatching {
            DestinationSyncState.valueOf(
                prefs.getString(
                    destinationStateKey(destination),
                    DestinationSyncState.PENDING.name
                )!!
            )
        }.getOrDefault(DestinationSyncState.PENDING)
        return DestinationStatus(
            state = state,
            message = prefs.getString(destinationMessageKey(destination), null)
                ?: if (state == DestinationSyncState.COMPLETED) "Upload completed" else "Upload pending",
            updatedAtEpochMs = prefs.getLong(destinationUpdatedAtKey(destination), 0L)
                .takeIf { it > 0L }
        )
    }

    private fun destinationStateKey(destination: Destination): String =
        "destination_state:${destination.key}"

    private fun destinationMessageKey(destination: Destination): String =
        "destination_message:${destination.key}"

    private fun destinationUpdatedAtKey(destination: Destination): String =
        "destination_updated_at:${destination.key}"

    private fun treeUriKey(destination: Destination): String = when (destination) {
        Destination.PRIMARY -> KEY_TREE_URI
        Destination.SECONDARY -> KEY_SECONDARY_TREE_URI
    }

    private fun webUrlKey(destination: Destination): String = when (destination) {
        Destination.PRIMARY -> KEY_WEB_URL
        Destination.SECONDARY -> KEY_SECONDARY_WEB_URL
    }

    private fun preferences(context: Context) = context.getSharedPreferences(
        PREFS,
        Context.MODE_PRIVATE
    )

    private const val PREFS = "rider_notes_cloud_sync"
    private const val KEY_TREE_URI = "tree_uri"
    private const val KEY_SECONDARY_TREE_URI = "secondary_tree_uri"
    private const val KEY_MODE = "mode"
    private const val KEY_STATUS = "status"
    private const val KEY_SYNC_STATE = "sync_state"
    private const val KEY_SYNC_STATE_AT = "sync_state_at"
    private const val KEY_WEB_URL = "web_url"
    private const val KEY_SECONDARY_WEB_URL = "secondary_web_url"
    private const val KEY_FULL_CHECKPOINT_PENDING = "full_checkpoint_pending"
    private const val MARKER_PREFIX = "uploaded:"
    private const val PERIODIC_WORK = "rider-notes-cloud-periodic"
    private const val IMMEDIATE_WORK = "rider-notes-cloud-now"
    private const val FULL_BACKUP_NAME = "RiderNotes_Full_Backup.zip"
    private const val COMPLETION_CONFIRMATION_MS = 5_000L
    private val SYNCED_EXTENSIONS = setOf("m4a", "wav", "json", "txt", "vtt", "srt")
}
