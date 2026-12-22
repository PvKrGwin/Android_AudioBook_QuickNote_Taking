package com.praveen.ridernotes.recording

import android.content.Context
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.concurrent.TimeUnit

/** Only completed, explicitly shared ZIPs enter the FileProvider directory.
 * Receivers can open a stream after the chooser returns. Never reuse the
 * previous URI or evict an active share to make room for another one. */
internal object WakeShareCache {
    private val generated = Regex("WakeLog-[0-9]{8}-[0-9]{6}-[0-9a-f]{8}[.]zip")
    private const val LIFETIME_MS = 60 * 60 * 1000L
    private const val MAX_FILES = 8
    private const val MAX_BYTES = 256L * 1024 * 1024

    /** Called on the export IO worker. Schedule cleanup before moving the ZIP
     * so a scheduling error cannot leave a newly published file behind. */
    fun publish(context: Context, archive: File, name: String): File =
        publish(context.cacheDir, archive, name, System.currentTimeMillis()) {
            val cleanup = OneTimeWorkRequestBuilder<WakeShareCleanupWorker>()
                .setInitialDelay(LIFETIME_MS, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context).enqueue(cleanup).result.get(10, TimeUnit.SECONDS)
        }

    @Synchronized
    internal fun publish(cache: File, archive: File, name: String, now: Long, schedule: () -> Unit): File {
        require(generated.matches(name))
        val root = cache.canonicalFile
        require(archive.parentFile?.canonicalFile == File(root, "wake-exports") &&
            archive.name.endsWith(".tmp") && Files.isRegularFile(archive.toPath(), NOFOLLOW_LINKS))
        val bytes = archive.length()
        require(bytes in 1L..MAX_BYTES)
        val directory = File(root, "wake-shares")
        check(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS) || directory.mkdir())
        val target = File(directory, name)
        check(!Files.exists(target.toPath(), NOFOLLOW_LINKS))
        check(removeExpired(cache, now))
        val active = copies(directory)
        check(active.size < MAX_FILES && active.sumOf { it.length() } <= MAX_BYTES - bytes)
        check(archive.setLastModified(now))
        schedule()
        // Same cache filesystem. No overwrite or fallback to an older ZIP.
        Files.move(archive.toPath(), target.toPath())
        return target
    }

    private fun copies(directory: File): List<File> = checkNotNull(directory.listFiles()).filter {
        generated.matches(it.name) && Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS)
    }

    /** A delayed worker for a previous share must respect all newer lifetimes. */
    @Synchronized
    internal fun removeExpired(cache: File, now: Long): Boolean {
        val directory = File(cache.canonicalFile, "wake-shares")
        if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return true
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) return false
        var complete = true
        for (file in copies(directory)) {
            if (file.lastModified() <= now - LIFETIME_MS && !file.delete() && file.exists()) complete = false
        }
        return complete
    }
}

class WakeShareCleanupWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val complete = runCatching {
            WakeShareCache.removeExpired(applicationContext.cacheDir, System.currentTimeMillis())
        }.getOrDefault(false)
        return when {
            complete -> Result.success()
            runAttemptCount < 3 -> Result.retry()
            else -> Result.failure()
        }
    }
}
