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

/** Exchanges only advisory metadata with the existing Cloud 1 SAF folder. */
object PendingDeviceSignals {
    private const val PREFS = "rider_notes_pending_device_signals"
    private const val IMMEDIATE = "rider_pending_device_signal_now"
    private const val PERIODIC = "rider_pending_device_signal_periodic"
    private const val CHANNEL = "rider_pending_device_signal"
    private const val NOTIFICATION_ID = 1601
    private val current = MutableStateFlow<List<PendingDeviceNotice>>(emptyList())
    val notices = current.asStateFlow()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun scope(context: Context): String? =
        CloudSyncManager.destinationUri(context)?.toString()
            ?.takeIf { CloudSyncManager.mode(context) != CloudSyncManager.Mode.OFF }

    private fun readKnown(context: Context, folder: String): List<PendingDeviceNotice> {
        val p = prefs(context)
        if (p.getString("scope", null) != folder) return emptyList()
        return runCatching {
            val array = JSONArray(p.getString("known", "[]"))
            (0 until array.length()).mapNotNull { PendingDeviceNotice.decode(array.getString(it)) }
        }.getOrDefault(emptyList())
    }

    private fun constraints(context: Context): Constraints =
        Constraints.Builder().setRequiredNetworkType(
            if (CloudSyncManager.mode(context) == CloudSyncManager.Mode.WIFI_ONLY) NetworkType.UNMETERED
            else NetworkType.CONNECTED
        ).build()

    /** Called at startup or when cloud configuration changes. Never changes sync settings. */
    fun configure(context: Context) {
        val app = context.applicationContext
        runCatching {
            val folder = scope(app)
            val manager = WorkManager.getInstance(app)
            if (folder == null) {
                current.value = emptyList()
                manager.cancelUniqueWork(IMMEDIATE)
                manager.cancelUniqueWork(PERIODIC)
                return@runCatching
            }
            val self = SyncRevisionStore.deviceId(app)
            current.value = PendingDeviceNotice.pendingOthers(readKnown(app, folder), self)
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
            if (scope(app) == null) return@runCatching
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

    /** A failed advisory read/write must not affect Rider Notes data or normal sync. */
    @Synchronized
    internal fun exchange(context: Context): Boolean {
        val folder = scope(context) ?: return true
        val mode = CloudSyncManager.mode(context)
        if (!CloudSyncManager.isNetworkReady(context, mode)) return false
        val root = CloudSyncManager.destinationDocument(context) ?: return false
        val self = SyncRevisionStore.deviceId(context)
        val oldKnown = readKnown(context, folder)
        val dirty = SyncRevisionStore.isDirty(context)
        val children = runCatching { root.listFiles() }.getOrNull() ?: return false
        val received = children.mapNotNull { read(context, it) }
        var known = PendingDeviceNotice.mergeKnown(oldKnown, received)
        val previous = known.firstOrNull { it.deviceId == self }
        val desired = PendingDeviceNotice.transition(
            previous, self, SyncRevisionStore.deviceName(), "ANDROID", dirty
        )
        var written = true
        if (desired != null) {
            known = PendingDeviceNotice.mergeKnown(known, listOf(desired))
            val visible = received.firstOrNull { it.deviceId == self }
            if (visible != desired) {
                if (scope(context) != folder) return false
                written = runCatching {
                    DeltaCloudTransport.writeText(context, root, desired.fileName, desired.encode())
                }.isSuccess
            }
        }
        if (scope(context) != folder) return false
        val oldOthers = PendingDeviceNotice.pendingOthers(oldKnown, self)
        val others = PendingDeviceNotice.pendingOthers(known, self)
        val array = JSONArray()
        known.forEach { array.put(it.encode()) }
        prefs(context).edit().putString("scope", folder).putString("known", array.toString()).apply()
        current.value = others
        runCatching { notifyChanges(context, oldOthers, others) }
        // If a recording or sync changed local state while I/O was in progress, exchange again.
        return written && dirty == SyncRevisionStore.isDirty(context)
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
        PendingDeviceNotice.newEpisodes(old, next).forEach { notice ->
            val message = "${notice.displayName} has local changes waiting for sync. You can continue editing here."
            manager.notify(
                "pending-device-${notice.deviceId}", NOTIFICATION_ID,
                NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_rider_record)
                    .setContentTitle("Rider Notes — changes on another device")
                    .setContentText(message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                    .setContentIntent(intent)
                    .setAutoCancel(true)
                    .build()
            )
        }
    }
}

class PendingDeviceSignalWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val completed = runCatching { PendingDeviceSignals.exchange(applicationContext) }.getOrDefault(false)
        return if (!completed && runAttemptCount < 3) Result.retry() else Result.success()
    }
}
