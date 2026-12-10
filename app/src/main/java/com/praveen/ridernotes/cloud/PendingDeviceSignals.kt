package com.praveen.ridernotes.cloud

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.praveen.ridernotes.MainActivity
import com.praveen.ridernotes.R
import com.praveen.ridernotes.common.PendingDeviceNotice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.util.concurrent.TimeUnit

/** Directly exchanges advisory metadata with every configured cloud folder. */
object PendingDeviceSignals {
    private const val PREFS = "rider_notes_pending_device_signals"
    private const val IMMEDIATE = "rider_pending_device_signal_now"
    private const val PERIODIC = "rider_pending_device_signal_periodic"
    private const val CHANNEL = "rider_pending_device_signal"
    private const val NOTIFICATION_ID = 1601
    private val current = MutableStateFlow<List<PendingDeviceNotice>>(emptyList())
    val notices = current.asStateFlow()
    private val devices = MutableStateFlow<List<PendingDeviceNotice>>(emptyList())
    val deviceStatuses = devices.asStateFlow()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun destinations(context: Context): List<Pair<CloudSyncManager.Destination, android.net.Uri>> =
        if (CloudSyncManager.mode(context) == CloudSyncManager.Mode.OFF) emptyList()
        else CloudSyncManager.configuredDestinations(context).distinctBy { it.second.toString() }

    private fun readKnown(context: Context, folder: String): List<PendingDeviceNotice> {
        val p = prefs(context)
        // Migrate the original Cloud 1 cache lazily; each destination now has its own cache.
        val encoded = p.getString("known:$folder", null)
            ?: p.getString("known", "[]").takeIf { p.getString("scope", null) == folder }
            ?: "[]"
        return runCatching {
            val array = JSONArray(encoded)
            (0 until array.length()).mapNotNull { PendingDeviceNotice.decode(array.getString(it)) }
        }.getOrDefault(emptyList())
    }

    private fun remember(context: Context, folder: String, known: List<PendingDeviceNotice>) {
        val array = JSONArray()
        known.forEach { array.put(it.encode()) }
        prefs(context).edit().putString("known:$folder", array.toString()).apply()
    }

    private fun combinedKnown(context: Context, folders: List<String>): List<PendingDeviceNotice> =
        PendingDeviceNotice.mergeDestinations(folders.map { readKnown(context, it) })

    private fun constraints(context: Context): Constraints =
        Constraints.Builder().setRequiredNetworkType(
            if (CloudSyncManager.mode(context) == CloudSyncManager.Mode.WIFI_ONLY) NetworkType.UNMETERED
            else NetworkType.CONNECTED
        ).build()

    /** Called at startup or when cloud configuration changes. Never changes sync settings. */
    fun configure(context: Context) {
        val app = context.applicationContext
        runCatching {
            val folders = destinations(app).map { it.second.toString() }
            val manager = WorkManager.getInstance(app)
            if (folders.isEmpty()) {
                runCatching { notifyChanges(app, current.value, emptyList()) }
                current.value = emptyList()
                devices.value = emptyList()
                manager.cancelUniqueWork(IMMEDIATE)
                manager.cancelUniqueWork(PERIODIC)
                return@runCatching
            }
            val self = SyncRevisionStore.deviceId(app)
            val known = combinedKnown(app, folders)
            val others = PendingDeviceNotice.pendingOthers(known, self)
            runCatching { notifyChanges(app, current.value, others) }
            current.value = others
            devices.value = PendingDeviceNotice.visibleOthers(known, self)
            manager.enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<PendingDeviceSignalWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(constraints(app)).build()
            )
            requestExchange(app)
        }
    }

    /** Coalesce edit events; a disconnected phone will send its latest state after reconnecting. */
    fun requestExchange(context: Context) {
        val app = context.applicationContext
        runCatching {
            if (destinations(app).isEmpty()) return@runCatching
            WorkManager.getInstance(app).enqueueUniqueWork(
                IMMEDIATE, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<PendingDeviceSignalWorker>()
                    .setInitialDelay(2, TimeUnit.SECONDS)
                    .setConstraints(constraints(app)).build()
            )
        }
    }

    private fun read(context: Context, file: DocumentFile): PendingDeviceNotice? = runCatching {
        val name = file.name ?: return null
        if (!PendingDeviceNotice.isNoticeFile(name)) return null
        context.contentResolver.openInputStream(file.uri)?.use {
            PendingDeviceNotice.readBounded(it)?.let { text -> PendingDeviceNotice.decode(text, name) }
        }
    }.getOrNull()

    private data class FolderObservation(
        val key: String,
        val root: DocumentFile?,
        val listingAvailable: Boolean,
        val known: List<PendingDeviceNotice>
    )

    /** Retire the old folder's marker before revoking its SAF permission. */
    @Synchronized
    fun retireAndRelease(context: Context, uri: android.net.Uri, flags: Int) {
        val app = context.applicationContext
        if (CloudSyncManager.configuredDestinations(app).any { it.second == uri }) return
        try {
            val root = DocumentFile.fromTreeUri(app, uri) ?: return
            val self = SyncRevisionStore.deviceId(app)
            val previous = PendingDeviceNotice.mergeKnown(
                readKnown(app, uri.toString()),
                root.findFile("${PendingDeviceNotice.PREFIX}$self.json")?.let { read(app, it) }?.let { listOf(it) }.orEmpty()
            ).firstOrNull { it.deviceId == self } ?: return
            if (CloudSyncManager.isNetworkReady(app) &&
                CloudSyncManager.configuredDestinations(app).none { it.second == uri }) {
                val retired = PendingDeviceNotice.retire(previous)
                if (publish(app, root, retired)) {
                    remember(app, uri.toString(), PendingDeviceNotice.mergeKnown(
                        readKnown(app, uri.toString()), listOf(retired)
                    ))
                }
            }
        } catch (_: Exception) {
            // If the former provider is inaccessible, the peer's last report will age.
        } finally {
            if (CloudSyncManager.configuredDestinations(app).none { it.second == uri }) {
                runCatching { app.contentResolver.releasePersistableUriPermission(uri, flags) }
            }
        }
    }

    /** Only write this device's own notice; never relay another device's notice from Android. */
    private fun publish(context: Context, root: DocumentFile, desired: PendingDeviceNotice): Boolean =
        runCatching {
            val existingFile = root.findFile(desired.fileName)
            val existing = existingFile?.let { read(context, it) }
            if (existing == desired) return@runCatching true
            if (!PendingDeviceNotice.shouldWrite(existing, desired)) return@runCatching false
            DeltaCloudTransport.writeText(context, root, desired.fileName, desired.encode())
            true
        }.getOrDefault(false)

    private fun ownState(context: Context, configured: List<Pair<CloudSyncManager.Destination, android.net.Uri>>): String {
        val dirty = SyncRevisionStore.isDirty(context)
        val primaryLinked = configured.any { it.first == CloudSyncManager.Destination.PRIMARY }
        val secondaryLinked = configured.any { it.first == CloudSyncManager.Destination.SECONDARY }
        val primary = CloudSyncManager.destinationStatus(context, CloudSyncManager.Destination.PRIMARY, primaryLinked).state
        val secondary = CloudSyncManager.destinationStatus(context, CloudSyncManager.Destination.SECONDARY, secondaryLinked).state
        val mirrorPending = !dirty &&
            secondary in setOf(CloudSyncManager.DestinationSyncState.PENDING,
                CloudSyncManager.DestinationSyncState.FAILED, CloudSyncManager.DestinationSyncState.QUEUED)
        return PendingDeviceNotice.statusFor(
            localPending = dirty,
            uploading = primary == CloudSyncManager.DestinationSyncState.SYNCING ||
                secondary == CloudSyncManager.DestinationSyncState.SYNCING,
            storageFull = primary == CloudSyncManager.DestinationSyncState.STORAGE_FULL ||
                secondary == CloudSyncManager.DestinationSyncState.STORAGE_FULL,
            mirrorPending = mirrorPending,
            uploadFailed = primary == CloudSyncManager.DestinationSyncState.FAILED
        )
    }

    /** A failed advisory read/write must not affect Rider Notes data or normal sync. */
    @Synchronized
    internal fun exchange(context: Context): Boolean {
        val configured = destinations(context)
        if (configured.isEmpty()) return true
        val mode = CloudSyncManager.mode(context)
        if (!CloudSyncManager.isNetworkReady(context, mode)) return false
        val self = SyncRevisionStore.deviceId(context)
        val keys = configured.map { it.second.toString() }
        val oldKnown = combinedKnown(context, keys)

        val observations = configured.map { (_, uri) ->
            val key = uri.toString()
            val root = runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull()
            val files = runCatching { root?.listFiles() }.getOrNull()
            val received = files?.mapNotNull { read(context, it) }.orEmpty()
            FolderObservation(
                key, root, files != null,
                PendingDeviceNotice.mergeKnown(readKnown(context, key), received)
            )
        }
        val combined = observations.fold(emptyList<PendingDeviceNotice>()) { acc, folder ->
            PendingDeviceNotice.mergeKnown(acc, folder.known)
        }
        val state = ownState(context, configured)
        val desired = PendingDeviceNotice.detailedStatus(
            combined, self, SyncRevisionStore.deviceName(), "ANDROID", state
        )
        var allSucceeded = true
        observations.forEach { folder ->
            if (destinations(context) != configured || ownState(context, configured) != state) return false
            val known = if (desired == null) folder.known
                else PendingDeviceNotice.mergeKnown(folder.known, listOf(desired))
            remember(context, folder.key, known)
            val root = folder.root
            if (!folder.listingAvailable || root == null) {
                allSucceeded = false
            } else if (desired != null && !publish(context, root, desired)) {
                allSucceeded = false
            }
        }
        if (destinations(context) != configured) return false
        val oldOthers = PendingDeviceNotice.pendingOthers(oldKnown, self)
        val visible = combinedKnown(context, keys)
        val others = PendingDeviceNotice.pendingOthers(visible, self)
        current.value = others
        devices.value = PendingDeviceNotice.visibleOthers(visible, self)
        runCatching { notifyChanges(context, oldOthers, others) }
        // A state change during provider I/O may have coalesced with this work request.
        return allSucceeded && ownState(context, configured) == state
    }

    private fun notifyChanges(
        context: Context,
        old: List<PendingDeviceNotice>,
        next: List<PendingDeviceNotice>
    ) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val remaining = next.map { it.deviceId }.toSet()
        old.filter { it.deviceId !in remaining }.forEach {
            manager.cancel("pending-device-${it.deviceId}", NOTIFICATION_ID)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Other devices' pending changes", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val intent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val previousByDevice = old.associateBy { it.deviceId }
        next.forEach { notice ->
            val previous = previousByDevice[notice.deviceId]
            val existingEpisode = previous?.episodeId == notice.episodeId
            if (existingEpisode && previous?.state == notice.state) return@forEach
            val message = "${notice.displayName}: ${notice.statusLabel()}. You can continue editing here."
            manager.notify(
                "pending-device-${notice.deviceId}", NOTIFICATION_ID,
                NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_rider_record)
                    .setContentTitle("Rider Notes — changes on another device")
                    .setContentText(message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                    .setContentIntent(intent)
                    .setOnlyAlertOnce(existingEpisode)
                    .setAutoCancel(false)
                    .build()
            )
        }
    }
}

class PendingDeviceSignalWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val completed = runCatching { PendingDeviceSignals.exchange(applicationContext) }.getOrDefault(false)
        // The advisory worker is also a bounded repair-request poller. It does not
        // change local note data, and remains independent of the normal upload worker.
        runCatching { PhoneCloudRepair.process(applicationContext) }
        return if (!completed && runAttemptCount < 3) Result.retry() else Result.success()
    }
}
