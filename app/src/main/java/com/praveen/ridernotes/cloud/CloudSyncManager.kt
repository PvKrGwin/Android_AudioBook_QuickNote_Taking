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
import java.util.UUID
import java.util.concurrent.TimeUnit

object CloudSyncManager {
    // Send to one active foreground listener, with no pending chime to replay on resume.
    private val uploadCompletions = Channel<Unit>()
    internal val completedUploads = uploadCompletions.receiveAsFlow()
    private var runningManualUpload: UUID? = null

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
        ),
        val lastUploadTiming: String? = null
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
        expireQueuedUpload(context)
        val uri = destinationUri(context)
        val secondaryUri = destinationUri(context, Destination.SECONDARY)
        val selectedMode = mode(context)
        val online = isNetworkReady(context, selectedMode)
        // Status is read on every UI preference refresh. Never call a cloud provider here.
        val name = cachedDestinationName(context, Destination.PRIMARY, uri)
        val secondaryName = cachedDestinationName(context, Destination.SECONDARY, secondaryUri)
        val dirty = SyncRevisionStore.syncRecommended(context)
        val prefs = preferences(context)
        val uploadPause = prefs.getString(KEY_UPLOAD_PAUSE, null)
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
            uploadPause != null -> SyncState.FAILED
            prefs.contains(KEY_MANUAL_UPLOAD_ID) &&
                storedState in setOf(SyncState.QUEUED, SyncState.SYNCING) -> storedState
            storedState == SyncState.FAILED || destinationFailed -> SyncState.FAILED
            dirty && storedState !in setOf(SyncState.QUEUED, SyncState.SYNCING) ->
                if (online) SyncState.RECOMMENDED
                else SyncState.OFFLINE_PENDING
            destinationPending && storedState !in setOf(SyncState.QUEUED, SyncState.SYNCING) ->
                if (online) SyncState.RECOMMENDED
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
            message = if (effectiveState == SyncState.FAILED && uploadPause != null) uploadPause
                else prefs.getString(KEY_STATUS, "").orEmpty(),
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
            secondaryUpload = secondaryUpload,
            lastUploadTiming = prefs.getString(KEY_LAST_UPLOAD_TIMING, null)?.let { summary ->
                ScopedUploadTiming(
                    CloudUploadTimingScope(
                        prefs.getString(KEY_TIMING_PRIMARY_URI, null),
                        prefs.getString(KEY_TIMING_SECONDARY_URI, null)
                    ), summary
                ).visibleFor(CloudUploadTimingScope(uri?.toString(), secondaryUri?.toString()))
            }
        )
    }

    private fun cachedDestinationName(context: Context, destination: Destination, uri: Uri?): String? {
        val prefs = preferences(context)
        return prefs.getString(destinationNameKey(destination), null)
            .takeIf { uri != null && prefs.getString(destinationNameUriKey(destination), null) == uri.toString() }
    }

    /** Called only by cloud workers after opening the folder, not by status/UI readers. */
    internal fun rememberDestinationName(context: Context, uri: Uri, name: String?) {
        if (name.isNullOrBlank()) return
        configuredDestinations(context).filter { it.second == uri }.forEach { (destination, _) ->
            if (cachedDestinationName(context, destination, uri) != name) {
                preferences(context).edit().putString(destinationNameKey(destination), name)
                    .putString(destinationNameUriKey(destination), uri.toString()).apply()
            }
        }
    }

    @Synchronized
    internal fun recordUploadTiming(context: Context, id: UUID, scope: CloudUploadTimingScope, summary: String) {
        // A failed attempt can clear its manual-upload preference while still owning
        // the worker slot. Keep its useful timings, but never cross a folder change.
        if (runningManualUpload != id || uploadTimingScope(context) != scope) return
        preferences(context).edit()
            .putString(KEY_LAST_UPLOAD_TIMING, summary)
            .putString(KEY_TIMING_PRIMARY_URI, scope.primaryUri)
            .putString(KEY_TIMING_SECONDARY_URI, scope.secondaryUri)
            .apply()
    }

    internal fun uploadTimingScope(context: Context) = CloudUploadTimingScope(
        destinationUri(context)?.toString(), destinationUri(context, Destination.SECONDARY)?.toString()
    )

    internal fun queuedUploadDelayMs(context: Context): Long =
        preferences(context).getLong(KEY_MANUAL_UPLOAD_QUEUED_AT, 0L).takeIf { it > 0L }
            ?.let { (System.currentTimeMillis() - it).coerceAtLeast(0L) } ?: 0L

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
        if (previous != uri) cancelManualUpload(context)
        preferences(context).edit()
            .putString(treeUriKey(destination), uri.toString())
            .apply {
                if (previous != uri) {
                    remove(destinationNameKey(destination))
                    remove(destinationNameUriKey(destination))
                    remove(KEY_LAST_UPLOAD_TIMING)
                    remove(KEY_TIMING_PRIMARY_URI)
                    remove(KEY_TIMING_SECONDARY_URI)
                }
            }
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
            if (destination == Destination.PRIMARY) {
                requestFullCheckpointUpload(context)
                SyncRevisionStore.markLocalModified(context, contentChanged = false)
            }
        }
        schedule(context)
        PendingDeviceSignals.configure(context)
    }

    fun removeDestination(
        context: Context,
        destination: Destination = Destination.PRIMARY
    ) {
        val previous = destinationUri(context, destination)
        if (previous != null) cancelManualUpload(context)
        preferences(context).edit()
            .remove(treeUriKey(destination))
            .remove(webUrlKey(destination))
            .remove(destinationStateKey(destination))
            .remove(destinationMessageKey(destination))
            .remove(destinationUpdatedAtKey(destination))
            .remove(destinationNameKey(destination))
            .remove(destinationNameUriKey(destination))
            .remove(KEY_LAST_UPLOAD_TIMING)
            .remove(KEY_TIMING_PRIMARY_URI)
            .remove(KEY_TIMING_SECONDARY_URI)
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
        if (this.mode(context) != mode) cancelManualUpload(context)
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

    fun enqueueNow(context: Context) = enqueueUpload(context, quotaRetry = false)

    internal fun enqueueQuotaRetryIfDue(context: Context) = enqueueUpload(context, quotaRetry = true)

    @Synchronized
    private fun enqueueUpload(context: Context, quotaRetry: Boolean) {
        val selectedMode = mode(context)
        if (destinationUri(context, Destination.PRIMARY) == null || selectedMode == Mode.OFF) return
        expireQueuedUpload(context)
        val prefs = preferences(context)
        if (runningManualUpload != null || prefs.contains(KEY_MANUAL_UPLOAD_ID)) return
        if (quotaRetry && !ManualUploadPolicy.quotaRetryDue(
                prefs.getLong(KEY_QUOTA_RETRY_AT, 0L), System.currentTimeMillis()
            )
        ) return
        val connectionProblem = connectionProblem(context, selectedMode)
        if (connectionProblem != null) {
            if (!quotaRetry) recordUploadPause(context, connectionProblem)
            return
        }
        val request = OneTimeWorkRequestBuilder<CloudSyncWorker>()
            .setConstraints(constraints(selectedMode))
            .setInputData(workDataOf(CloudSyncWorker.KEY_MANUAL_UPLOAD to true))
            .build()
        prefs.edit()
            .putString(KEY_MANUAL_UPLOAD_ID, request.id.toString())
            .putLong(KEY_MANUAL_UPLOAD_QUEUED_AT, System.currentTimeMillis())
            .putString(KEY_SYNC_STATE, SyncState.QUEUED.name)
            .putString(KEY_STATUS, "Upload queued")
            .remove(KEY_UPLOAD_PAUSE)
            .remove(KEY_QUOTA_RETRY_AT)
            .putBoolean(KEY_RUNNING_QUOTA_RETRY, quotaRetry)
            .apply { if (!quotaRetry) remove(KEY_QUOTA_FAILURES) }
            .apply()
        configuredDestinations(context).forEach { (destination, _) ->
            updateDestinationWaitingState(
                context,
                destination,
                DestinationSyncState.QUEUED,
                "Upload queued"
            )
        }
        val timeout = OneTimeWorkRequestBuilder<CloudUploadQueueTimeoutWorker>()
            .setInputData(workDataOf(CloudUploadQueueTimeoutWorker.KEY_UPLOAD_ID to request.id.toString()))
            .setInitialDelay(ManualUploadPolicy.START_WINDOW_MS, TimeUnit.MILLISECONDS)
            .build()
        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.REPLACE, request)
        workManager.enqueueUniqueWork(UPLOAD_TIMEOUT_WORK, ExistingWorkPolicy.REPLACE, timeout)
    }

    @Synchronized
    internal fun scheduleQuotaRetry(context: Context, id: UUID) {
        if (!ownsManualUpload(context, id)) return
        val prefs = preferences(context)
        val failures = prefs.getInt(KEY_QUOTA_FAILURES, 0).coerceIn(0, 3)
        prefs.edit()
            .putLong(KEY_QUOTA_RETRY_AT, System.currentTimeMillis() + ManualUploadPolicy.quotaRetryDelayMs(failures))
            .putInt(KEY_QUOTA_FAILURES, minOf(failures + 1, 3))
            .apply()
    }

    @Synchronized
    internal fun expireQueuedUpload(context: Context, expectedId: String? = null) {
        val prefs = preferences(context)
        val state = prefs.getString(KEY_SYNC_STATE, null)
        val id = prefs.getString(KEY_MANUAL_UPLOAD_ID, null)
        if (expectedId != null && id != expectedId) return
        if (id == null) {
            if (state != SyncState.QUEUED.name && state != SyncState.SYNCING.name) return
            recordUploadPause(context, "The previous upload was interrupted.")
            WorkManager.getInstance(context).cancelUniqueWork(IMMEDIATE_WORK)
            return
        }
        if (runningManualUpload?.toString() == id) return
        val problem = ManualUploadPolicy.expirationProblem(
            prefs.getLong(KEY_MANUAL_UPLOAD_QUEUED_AT, 0), System.currentTimeMillis(),
            orphanedUpload = state == SyncState.SYNCING.name
        ) ?: return
        pauseManualUpload(context, UUID.fromString(id), connectionProblem(context) ?: problem)
    }

    @Synchronized
    internal fun beginManualUpload(context: Context, id: UUID, runAttemptCount: Int): Boolean {
        val prefs = preferences(context)
        if (prefs.getString(KEY_MANUAL_UPLOAD_ID, null) != id.toString() || runningManualUpload != null) {
            expireQueuedUpload(context)
            return false
        }
        val problem = ManualUploadPolicy.startProblem(
            runAttemptCount, prefs.getLong(KEY_MANUAL_UPLOAD_QUEUED_AT, 0), System.currentTimeMillis(),
            connectionProblem(context)
        )
        if (problem != null) {
            pauseManualUpload(context, id, problem)
            return false
        }
        runningManualUpload = id
        updateSyncState(context, SyncState.SYNCING, "Checking the cloud before upload…")
        return true
    }

    internal fun ownsManualUpload(context: Context, id: UUID): Boolean =
        preferences(context).getString(KEY_MANUAL_UPLOAD_ID, null) == id.toString()

    internal fun manualUploadPending(context: Context): Boolean =
        preferences(context).contains(KEY_MANUAL_UPLOAD_ID)

    @Synchronized
    internal fun pauseManualUpload(context: Context, id: UUID, reason: String) {
        if (!ownsManualUpload(context, id)) return
        recordUploadPause(context, reason)
        WorkManager.getInstance(context).cancelWorkById(id)
    }

    @Synchronized
    internal fun finishManualUpload(context: Context, id: UUID) {
        if (runningManualUpload == id) runningManualUpload = null
        if (ownsManualUpload(context, id)) {
            preferences(context).edit()
                .remove(KEY_MANUAL_UPLOAD_ID)
                .remove(KEY_MANUAL_UPLOAD_QUEUED_AT)
                .remove(KEY_RUNNING_QUOTA_RETRY)
                .apply()
            WorkManager.getInstance(context).cancelUniqueWork(UPLOAD_TIMEOUT_WORK)
        }
    }

    @Synchronized
    private fun cancelManualUpload(context: Context) {
        val editor = preferences(context).edit()
            .remove(KEY_MANUAL_UPLOAD_ID)
            .remove(KEY_MANUAL_UPLOAD_QUEUED_AT)
            .remove(KEY_UPLOAD_PAUSE)
            .remove(KEY_QUOTA_RETRY_AT)
            .remove(KEY_QUOTA_FAILURES)
            .remove(KEY_RUNNING_QUOTA_RETRY)
            .putString(KEY_SYNC_STATE, if (SyncRevisionStore.isDirty(context)) {
                SyncState.RECOMMENDED.name
            } else SyncState.UP_TO_DATE.name)
        setPendingAfterInterruption(context, editor, "Upload pending after sync settings changed")
        editor.apply()
        WorkManager.getInstance(context).apply {
            cancelUniqueWork(IMMEDIATE_WORK)
            cancelUniqueWork(UPLOAD_TIMEOUT_WORK)
        }
    }

    private fun recordUploadPause(context: Context, reason: String) {
        val prefs = preferences(context)
        val quotaRetry = prefs.getBoolean(KEY_RUNNING_QUOTA_RETRY, false)
        val retry = if (quotaRetry) "A background retry is scheduled. You can also tap Retry when ready."
            else "Tap Retry when ready."
        val message = "$reason Local changes are safe. $retry"
        val editor = prefs.edit()
            .remove(KEY_MANUAL_UPLOAD_ID)
            .remove(KEY_MANUAL_UPLOAD_QUEUED_AT)
            .remove(KEY_RUNNING_QUOTA_RETRY)
            .putString(KEY_UPLOAD_PAUSE, message)
            .putString(KEY_SYNC_STATE, SyncState.FAILED.name)
            .putLong(KEY_SYNC_STATE_AT, System.currentTimeMillis())
            .putString(KEY_STATUS, message)
        if (quotaRetry) {
            val delay = ManualUploadPolicy.quotaRetryDelayMs(prefs.getInt(KEY_QUOTA_FAILURES, 0))
            editor.putLong(KEY_QUOTA_RETRY_AT, System.currentTimeMillis() + delay)
        }
        setPendingAfterInterruption(context, editor, reason)
        editor.apply()
        if (isNetworkReady(context)) PendingDeviceSignals.requestExchange(context)
    }

    private fun setPendingAfterInterruption(context: Context, editor: SharedPreferences.Editor, reason: String) {
        configuredDestinations(context).forEach { (destination, _) ->
            if (destinationStatus(context, destination, configured = true).state in setOf(
                    DestinationSyncState.QUEUED, DestinationSyncState.SYNCING
                )
            ) {
                editor.putString(destinationStateKey(destination), DestinationSyncState.PENDING.name)
                    .putString(destinationMessageKey(destination), reason)
                    .putLong(destinationUpdatedAtKey(destination), System.currentTimeMillis())
            }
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
            .apply {
                if (state == SyncState.COMPLETED || state == SyncState.UP_TO_DATE) remove(KEY_UPLOAD_PAUSE)
            }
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

    @Synchronized
    fun markLocalChange(context: Context, afterUpload: Boolean = false) {
        val selectedMode = mode(context)
        if (destinationUri(context, Destination.PRIMARY) == null || selectedMode == Mode.OFF) return
        val prefs = preferences(context)
        if (prefs.contains(KEY_UPLOAD_PAUSE)) return
        if (!afterUpload && (manualUploadPending(context) ||
                prefs.getString(KEY_SYNC_STATE, null) == SyncState.FAILED.name)) return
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
        val online = isNetworkReady(context, selectedMode)
        updateSyncState(
            context,
            if (online) SyncState.RECOMMENDED
            else SyncState.OFFLINE_PENDING,
            if (online) {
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

    @Synchronized
    internal fun reportRemoteCheck(context: Context) {
        if (manualUploadPending(context) || preferences(context).getString(KEY_SYNC_STATE, null) == SyncState.FAILED.name) return
        if (SyncRevisionStore.isDirty(context)) markLocalChange(context)
        else updateSyncState(context, SyncState.UP_TO_DATE, "Up to date with cloud folder")
    }

    fun isNetworkReady(context: Context, selectedMode: Mode = mode(context)): Boolean =
        connectionProblem(context, selectedMode) == null

    internal fun connectionProblem(context: Context, selectedMode: Mode = mode(context)): String? {
        if (selectedMode == Mode.OFF) return "Cloud sync is turned off."
        val manager = context.getSystemService(ConnectivityManager::class.java)
            ?: return "An internet connection is unavailable."
        val capabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities)
        if (capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        ) return "An internet connection is unavailable."
        if (selectedMode == Mode.WIFI_ONLY &&
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        ) return "Connect to unmetered Wi-Fi to continue."
        return null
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

    internal fun destinationStatus(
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

    private fun destinationNameKey(destination: Destination): String = "destination_name:${destination.key}"
    private fun destinationNameUriKey(destination: Destination): String = "destination_name_uri:${destination.key}"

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
    private const val KEY_MANUAL_UPLOAD_ID = "manual_upload_id"
    private const val KEY_MANUAL_UPLOAD_QUEUED_AT = "manual_upload_queued_at"
    private const val KEY_LAST_UPLOAD_TIMING = "last_upload_timing"
    private const val KEY_TIMING_PRIMARY_URI = "last_upload_timing_primary_uri"
    private const val KEY_TIMING_SECONDARY_URI = "last_upload_timing_secondary_uri"
    private const val KEY_UPLOAD_PAUSE = "upload_pause"
    private const val KEY_QUOTA_RETRY_AT = "quota_retry_at"
    private const val KEY_QUOTA_FAILURES = "quota_retry_failures"
    private const val KEY_RUNNING_QUOTA_RETRY = "running_quota_retry"
    private const val KEY_WEB_URL = "web_url"
    private const val KEY_SECONDARY_WEB_URL = "secondary_web_url"
    private const val KEY_FULL_CHECKPOINT_PENDING = "full_checkpoint_pending"
    private const val MARKER_PREFIX = "uploaded:"
    private const val PERIODIC_WORK = "rider-notes-cloud-periodic"
    private const val IMMEDIATE_WORK = "rider-notes-cloud-now"
    private const val UPLOAD_TIMEOUT_WORK = "rider-notes-cloud-upload-timeout"
    private const val FULL_BACKUP_NAME = "RiderNotes_Full_Backup.zip"
    private const val COMPLETION_CONFIRMATION_MS = 5_000L
    private val SYNCED_EXTENSIONS = setOf("m4a", "wav", "json", "txt", "vtt", "srt")
}
