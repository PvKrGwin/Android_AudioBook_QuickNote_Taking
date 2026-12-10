package com.praveen.ridernotes.cloud

import com.praveen.ridernotes.common.DeviceStorage

import com.praveen.ridernotes.recording.PhoneBattery

import android.content.Context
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
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.praveen.ridernotes.common.MediaRetentionSettings
import com.praveen.ridernotes.common.storageSize
import com.praveen.ridernotes.recording.SavedVoiceNoteRepository
import com.praveen.ridernotes.topics.TopicLibraryRepository
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

object PhoneMediaStorage {
    private const val DAILY = "rider-media-daily"
    private const val IMMEDIATE = "rider-media-immediate"
    private const val SIX_HOURS = 6 * 60 * 60 * 1000L
    @Volatile private var protectedPlayback: File? = null
    private val operationLock = Any()

    private fun prefs(context: Context) = context.getSharedPreferences("rider_media_storage", Context.MODE_PRIVATE)
    private fun cache(context: Context) = File(context.cacheDir, "rider_media")

    fun settings(context: Context): MediaRetentionSettings = prefs(context).let { p ->
        MediaRetentionSettings(p.getBoolean("enabled", false), p.getInt("days", 7).coerceIn(1, 7),
            LocalTime.ofSecondOfDay(p.getInt("time", 0).coerceIn(0, 86399).toLong()), p.getBoolean("wifi", true))
    }

    fun saveSettings(context: Context, settings: MediaRetentionSettings) {
        prefs(context).edit().putBoolean("enabled", settings.enabled).putInt("days", settings.days)
            .putInt("time", settings.dailyTime.toSecondOfDay()).putBoolean("wifi", settings.unmeteredOnly).apply()
        val work = WorkManager.getInstance(context)
        if (!settings.enabled) {
            work.cancelUniqueWork(DAILY)
            work.cancelUniqueWork(IMMEDIATE)
            setStatus(context, "Automatic cleanup is off.")
            return
        }
        val now = ZonedDateTime.now()
        val today = now.toLocalDate().atTime(settings.dailyTime).atZone(now.zone)
        val next = if (today.isAfter(now)) today else today.plusDays(1)
        val daily = PeriodicWorkRequestBuilder<PhoneMediaStorageWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(Duration.between(now, next).toMillis(), TimeUnit.MILLISECONDS)
            .setConstraints(constraints(settings)).build()
        work.enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, daily)
        runNow(context)
    }

    fun runNow(context: Context) {
        val settings = settings(context)
        if (!settings.enabled) return
        if (!connected(context)) {
            setStatus(context, "Cleanup is waiting for the selected connection. Local copies are safe.")
            return
        }
        setStatus(context, "Cleanup queued. Waiting for the selected connection.")
        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<PhoneMediaStorageWorker>()
                .setConstraints(constraints(settings)).build()
        )
    }

    private fun constraints(settings: MediaRetentionSettings) = Constraints.Builder()
        .setRequiredNetworkType(if (settings.unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .build()

    fun connected(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            (!settings(context).unmeteredOnly || capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }

    fun status(context: Context): String = prefs(context).getString("status", "No cleanup has run.")!!
    private fun setStatus(context: Context, status: String) = prefs(context).edit().putString("status", status).apply()
    private fun key(context: Context, file: File): String =
        file.canonicalFile.relativeTo(context.filesDir.canonicalFile).invariantSeparatorsPath

    private fun destinationFile(context: Context, revision: DeltaEntityRevision): File? {
        val path = revision.relativePath ?: return null
        val local = when {
            path.startsWith("recordings/") -> File(context.filesDir, "voice_notes/${path.substringAfterLast('/')}")
            path.startsWith("topic_library/") -> File(context.filesDir, path)
            else -> return null
        }.canonicalFile
        return local.takeIf { it.path.startsWith(context.filesDir.canonicalPath + File.separator) }
    }

    fun mediaEntries(context: Context): List<DeltaEntityRevision> = DeltaChangeJournal.entries(context)
        .map(DeltaChangeJournal.Entry::revision).filter {
            it.operation == DeltaOperation.UPSERT && it.sha256 != null && it.sizeBytes != null &&
                it.kind in setOf(DeltaEntityKind.RECORDING_AUDIO, DeltaEntityKind.ATTACHMENT)
        }

    private fun reference(context: Context, file: File) =
        mediaEntries(context).firstOrNull { destinationFile(context, it) == file.canonicalFile }

    fun isCloudOnly(context: Context, file: File): Boolean =
        !file.isFile && prefs(context).contains("evicted:${key(context, file)}") &&
            reference(context, file)?.let { prefs(context).getString("evicted:${key(context, file)}", null) == it.sha256 } == true

    fun wasEvicted(context: Context, revision: DeltaEntityRevision): Boolean =
        revision.kind in setOf(DeltaEntityKind.RECORDING_AUDIO, DeltaEntityKind.ATTACHMENT) &&
            revision.sha256 != null &&
            destinationFile(context, revision)?.let { file ->
                !isPinned(context, file) &&
                    prefs(context).getString("evicted:${key(context, file)}", null) == revision.sha256
            } == true

    fun isPinned(context: Context, file: File): Boolean = prefs(context).getBoolean("pin:${key(context, file)}", false)

    fun togglePin(context: Context, file: File) = synchronized(operationLock) {
        val pin = !isPinned(context, file)
        if (pin && !file.isFile) restore(context, file)
        check(prefs(context).edit().putBoolean("pin:${key(context, file)}", pin).commit())
    }

    fun evictedRecordings(context: Context): List<File> = mediaEntries(context)
        .filter { it.kind == DeltaEntityKind.RECORDING_AUDIO }.mapNotNull { destinationFile(context, it) }
        .filter { isCloudOnly(context, it) }

    fun evictedAttachments(context: Context): List<File> = mediaEntries(context)
        .filter { it.kind == DeltaEntityKind.ATTACHMENT }.mapNotNull { destinationFile(context, it) }
        .filter { isCloudOnly(context, it) }

    fun keepRevisionForMissingFile(context: Context, revision: DeltaEntityRevision): Boolean =
        revision.kind == DeltaEntityKind.RECORDING_AUDIO && revision.sha256 != null &&
            destinationFile(context, revision)?.let { file ->
                val metadata = File(file.parentFile, "${file.nameWithoutExtension}.json")
                metadata.isFile && prefs(context).getString("evicted:${key(context, file)}", null) == revision.sha256
            } == true

    fun protectPlayback(file: File?) {
        protectedPlayback?.takeIf(File::isFile)?.setLastModified(System.currentTimeMillis())
        protectedPlayback = file
    }

    fun pruneCache(context: Context) {
        val cutoff = System.currentTimeMillis() - SIX_HOURS
        cache(context).walkTopDown().filter { it.isFile && it != protectedPlayback && it.lastModified() < cutoff }
            .forEach(File::delete)
    }

    fun obtain(context: Context, file: File): File {
        if (file.isFile) return file
        val revision = downloadableRevision(context, file)
        cachedCopy(context, file, revision)?.let { return it }
        val target = File(cache(context), "${revision.sha256}/${file.name}")
        download(context, revision, target)
        target.setLastModified(System.currentTimeMillis())
        return target
    }

    private fun downloadableRevision(context: Context, file: File): DeltaEntityRevision =
        reference(context, file)?.takeIf {
            prefs(context).getString("evicted:${key(context, file)}", null) == it.sha256
        }
            ?: error("The original file is unavailable.")

    private fun cachedCopy(context: Context, file: File, revision: DeltaEntityRevision): File? {
        val target = File(cache(context), "${revision.sha256}/${file.name}")
        if (target.isFile && (target == protectedPlayback || System.currentTimeMillis() - target.lastModified() < SIX_HOURS)) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        return null
    }

    private fun download(context: Context, revision: DeltaEntityRevision, target: File) {
        check(connected(context)) { "No allowed internet connection. Tap again when you’re back online." }
        DeviceStorage.requireSpace(target, revision.sizeBytes ?: 1L)
        val locations = CloudSyncManager.configuredDestinations(context).mapNotNull { (destination, _) ->
            CloudSyncManager.destinationDocument(context, destination)
        }
        require(locations.any { root ->
            runCatching { copyVerified(context, root, revision, target) }.getOrElse {
                if (DeviceStorage.isFull(it)) throw DeviceStorage.Full(it)
                false
            }
        }) {
            "The verified media file is unavailable. Try again after cloud sync finishes."
        }
    }

    fun restore(context: Context, file: File) = synchronized(operationLock) {
        if (!file.isFile) {
            val revision = downloadableRevision(context, file)
            val cached = cachedCopy(context, file, revision)
            if (cached != null) DeviceStorage.copy(cached, file)
            else download(context, revision, file)
        }
        prefs(context).edit().remove("evicted:${key(context, file)}").apply()
    }

    fun restoreAll(context: Context) {
        val files = evictedRecordings(context) + evictedAttachments(context)
        for ((index, file) in files.withIndex()) {
            setStatus(context, "Downloading media ${index + 1} of ${files.size}…")
            try { restore(context, file) } catch (error: Exception) {
                setStatus(context, error.message ?: "Download paused. Try again to continue.")
                throw error
            }
        }
        setStatus(context, "All media is available on this device.")
    }

    fun statistics(context: Context): List<String> {
        val local = listOf(File(context.filesDir, "voice_notes"), File(context.filesDir, "topic_library"))
            .sumOf { root -> root.walkTopDown().filter { it.isFile && it.extension !in setOf("zip", "tmp") }.sumOf(File::length) }
        val temporary = cache(context).walkTopDown().filter(File::isFile).sumOf(File::length)
        return listOf("On this device  ${storageSize(local)}", "Temporary cache  ${storageSize(temporary)}") +
            CloudSyncManager.configuredDestinations(context).map { (destination, _) ->
                val bytes = prefs(context).getLong("size:${destination.key}", -1)
                "${destination.label}  ${if (bytes < 0) "Size not checked" else storageSize(bytes)}"
            }
    }

    fun cleanup(context: Context, stopped: () -> Boolean): Boolean = synchronized(operationLock) {
        pruneCache(context)
        val settings = settings(context)
        if (!settings.enabled) return true
        if (PhoneBattery.lowPercent(context) != null) {
            setStatus(context, "Cleanup paused for low battery. Local copies are safe.")
            return false
        }
        if (!connected(context)) {
            setStatus(context, "Waiting for the selected connection. Local copies are safe.")
            return false
        }
        if (SyncRevisionStore.pendingRemote(context) != null) {
            setStatus(context, "Review the newer cloud version to continue. Local copies are safe.")
            return false
        }
        val linked = CloudSyncManager.configuredDestinations(context)
        if (linked.isEmpty()) {
            setStatus(context, "Link a cloud folder to free up space.")
            return true
        }
        val unsupported = linked.firstOrNull { (_, uri) ->
            val authority = uri.authority.orEmpty()
            !authority.startsWith("com.google.android.apps.docs.") && !authority.startsWith("com.microsoft.skydrive.")
        }
        if (unsupported != null) {
            setStatus(context, "${unsupported.first.label} needs a direct Drive or OneDrive link for verification. Local copies are safe.")
            return true
        }
        val cloud = CloudSyncManager.status(context)
        if (listOf(cloud.primaryUpload, cloud.secondaryUpload).any {
                it.state == CloudSyncManager.DestinationSyncState.STORAGE_FULL
            }
        ) {
            setStatus(context, "Cloud storage is full. Free space and retry sync before cleanup. Local copies are safe.")
            return false
        }
        if (SyncRevisionStore.isDirty(context) || cloud.syncState in setOf(
                CloudSyncManager.SyncState.QUEUED, CloudSyncManager.SyncState.SYNCING,
                CloudSyncManager.SyncState.OFFLINE_PENDING, CloudSyncManager.SyncState.FAILED
            )) {
            if (cloud.mode == CloudSyncManager.Mode.OFF || cloud.destinationName == null) {
                setStatus(context, "Enable Cloud 1 sync to protect pending changes. Local copies are safe.")
                return false
            }
            val uploading = cloud.syncState in setOf(CloudSyncManager.SyncState.QUEUED, CloudSyncManager.SyncState.SYNCING)
            if (uploading) {
                setStatus(context, "Cleanup is waiting for the current upload. Local copies are safe.")
            } else {
                setStatus(context, "Upload pending changes before freeing up media. Local copies are safe.")
            }
            return !uploading
        }
        val head = SyncRevisionStore.lastSyncedRevision(context) ?: run {
            setStatus(context, "Sync a cloud backup first. Local copies are safe.")
            return false
        }
        val locations = linked.map { (destination, _) ->
            val root = CloudSyncManager.destinationDocument(context, destination)
                ?: return false
            if (CloudSyncManager.remoteRevision(context, destination)?.revisionId != head) {
                setStatus(context, "Waiting for ${destination.label} to reach the current revision.")
                return false
            }
            val index = root.findFile(DeltaCloudTransport.INDEX_FILE) ?: return false
            val raw = context.contentResolver.openInputStream(index.uri)?.bufferedReader()?.use { it.readText() }
                ?: return false
            val entries = DeltaChangeJournal.decode(raw).associate { it.revision.entityId to it.revision }
            val storedBytes = root.listFiles().filter { it.isFile }.sumOf(DocumentFile::length) +
                (root.findFile(DeltaCloudTransport.OBJECT_DIRECTORY)?.listFiles()?.filter { it.isFile }
                    ?.sumOf(DocumentFile::length) ?: 0L)
            prefs(context).edit().putLong("size:${destination.key}", storedBytes).apply()
            Triple(destination, root, entries)
        }
        val notes = SavedVoiceNoteRepository.load(context, includeTopicOnly = true).associateBy { it.audioFile.name }
        val topics = TopicLibraryRepository.load(context).items.associateBy { it.id }
        val cutoff = settings.cutoffMillis()
        val candidates = mediaEntries(context).mapNotNull { revision ->
            val file = destinationFile(context, revision) ?: return@mapNotNull null
            if (!file.isFile || file.length() <= 0L || isPinned(context, file)) return@mapNotNull null
            val created = if (revision.kind == DeltaEntityKind.RECORDING_AUDIO) {
                val note = notes[file.name] ?: return@mapNotNull null
                if (note.textOnly || note.transcriptionStatus in setOf("PENDING", "QUEUED", "TRANSCRIBING")) return@mapNotNull null
                note.recordedAtEpochMs
            } else topics[revision.entityId.substringAfter(':')]?.createdAt ?: return@mapNotNull null
            (revision to file).takeIf { created in 1L until cutoff }
        }
        var removed = 0
        var freed = 0L
        var pending = 0
        for ((index, candidate) in candidates.withIndex()) {
            if (stopped() || !settings(context).enabled || !connected(context)) {
                setStatus(context, "Cleanup paused. Remaining local copies are safe.")
                return false
            }
            val (revision, file) = candidate
            if (file == protectedPlayback || isPinned(context, file)) continue
            setStatus(context, "Verifying media ${index + 1} of ${candidates.size}. Keep your connection active.")
            val verified = locations.all { (_, root, entries) ->
                val remote = entries[revision.entityId]
                remote != null && remote.operation == DeltaOperation.UPSERT &&
                    remote.relativePath == revision.relativePath && remote.sha256 == revision.sha256 &&
                    remote.sizeBytes == revision.sizeBytes &&
                    runCatching {
                        copyVerified(context, root, revision, null).also { valid ->
                            if (valid) runCatching { rememberVerified(context, root, head, revision) }
                        }
                    }.getOrDefault(false)
            }
            if (!verified || !connected(context) || stopped() || PhoneBattery.lowPercent(context) != null ||
                SyncRevisionStore.isDirty(context) ||
                !settings(context).enabled || SyncRevisionStore.pendingRemote(context) != null ||
                file == protectedPlayback || file.length() != revision.sizeBytes || DeltaContentHash.sha256(file) != revision.sha256 ||
                locations.any { (dest, _, _) -> CloudSyncManager.remoteRevision(context, dest)?.revisionId != head }) {
                pending++
                continue
            }
            val marker = "evicted:${key(context, file)}"
            if (prefs(context).edit().putString(marker, revision.sha256).commit() && file.delete()) {
                removed++
                freed += revision.sizeBytes ?: 0L
            }
        }
        val clouds = locations.joinToString { it.first.label.substringBefore('(').trim() }
        setStatus(context, if (pending == 0) {
            "Checked media before ${settings.cutoffDate()} against $clouds. $removed files freed · ${storageSize(freed)}."
        } else "$removed files freed · ${storageSize(freed)}. $pending waiting for cloud verification.")
        return pending == 0
    }

    private fun rememberVerified(context: Context, root: DocumentFile, head: String, revision: DeltaEntityRevision) {
        val directory = root.findFile("RiderNotes_Media_Receipts") ?: root.createDirectory("RiderNotes_Media_Receipts")
            ?: return
        val hash = revision.sha256 ?: return
        val name = "$hash.verified"
        val file = directory.findFile(name) ?: directory.createFile("application/octet-stream", name) ?: return
        val text = "$head\n$hash\n${revision.sizeBytes}"
        context.contentResolver.openOutputStream(file.uri, "wt")?.bufferedWriter()?.use { it.write(text) }
    }

    private fun copyVerified(context: Context, root: DocumentFile, revision: DeltaEntityRevision, target: File?): Boolean {
        val path = revision.relativePath ?: return false
        val hash = revision.sha256 ?: return false
        val name = "$hash.${path.substringAfterLast('.')}"
        val objects = root.findFile(DeltaCloudTransport.OBJECT_DIRECTORY)
        val source = objects?.findFile(name)
        val size = revision.sizeBytes ?: return false
        if (source != null) {
            val input = context.contentResolver.openInputStream(source.uri) ?: return false
            return input.use { verifyOrSave(it, size, hash, target) }
        }
        val zip = root.findFile(DeltaCloudTransport.FULL_BACKUP_NAME) ?: return false
        val input = context.contentResolver.openInputStream(zip.uri) ?: return false
        return ZipInputStream(input.buffered()).use { archive ->
            val wanted = path.removePrefix("topic_library/")
            var entry = archive.nextEntry
            while (entry != null && entry.name != wanted) entry = archive.nextEntry
            entry != null && !entry.isDirectory && verifyOrSave(archive, size, hash, target)
        }
    }

    private fun verifyOrSave(input: InputStream, size: Long, hash: String, target: File?): Boolean {
        target?.parentFile?.mkdirs()
        val staged = target?.let { File.createTempFile("verified-media-", ".tmp", it.parentFile) }
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            staged?.outputStream().use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    bytes += read
                    if (bytes > size) return false
                    digest.update(buffer, 0, read)
                    output?.write(buffer, 0, read)
                }
            }
            if (bytes != size || digest.digest().joinToString("") { "%02x".format(it) } != hash) return false
            if (staged != null && target != null) {
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
            return true
        } finally { staged?.delete() }
    }
}

class PhoneMediaStorageWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val complete = runCatching { PhoneMediaStorage.cleanup(applicationContext) { isStopped } }
            .getOrDefault(false)
        return if (!complete && runAttemptCount < 2 && PhoneMediaStorage.connected(applicationContext)) {
            Result.retry()
        } else Result.success()
    }
}
