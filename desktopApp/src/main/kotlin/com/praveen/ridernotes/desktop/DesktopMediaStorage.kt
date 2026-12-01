package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.DeviceStorage

import com.praveen.ridernotes.common.MediaRetentionSettings
import com.praveen.ridernotes.common.storageSize
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.WString
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalTime
import java.util.concurrent.TimeUnit
import java.util.prefs.Preferences
import java.util.zip.ZipFile

internal object DesktopMediaStorage {
    private const val CACHE_TTL_MS = 2 * 60 * 60 * 1000L
    private val cache = File(System.getProperty("user.home"), "RiderNotesPC/media-cache")
    private val prefs = Preferences.userRoot().node("com/praveen/ridernotes/desktop/media")
    private val gate = Any()

    fun settings() = MediaRetentionSettings(
        prefs.getBoolean("enabled", false), prefs.getInt("days", 7).coerceIn(1, 7),
        LocalTime.ofSecondOfDay(prefs.getInt("time", 0).coerceIn(0, 86399).toLong()),
        prefs.getBoolean("unmetered", true)
    )

    fun saveSettings(value: MediaRetentionSettings) {
        prefs.putBoolean("enabled", value.enabled)
        prefs.putInt("days", value.days)
        prefs.putInt("time", value.dailyTime.toSecondOfDay())
        prefs.putBoolean("unmetered", value.unmeteredOnly)
    }

    private fun ledger(zip: File) = prefs.node(DeltaContentHash.sha256(zip.absoluteFile.normalize().path))
    private fun fileKey(path: String) = DeltaContentHash.sha256(path)
    private fun archivePath(revision: DeltaEntityRevision) = revision.relativePath.orEmpty().removePrefix("topic_library/")
    private fun localFile(root: File, revision: DeltaEntityRevision): File? =
        File(root, archivePath(revision)).canonicalFile.takeIf {
            it.path.startsWith(root.canonicalPath + File.separator)
        }

    private fun isMedia(revision: DeltaEntityRevision) =
        revision.kind in setOf(DeltaEntityKind.RECORDING_AUDIO, DeltaEntityKind.ATTACHMENT) &&
            revision.operation == DeltaOperation.UPSERT && revision.sha256 != null &&
            revision.relativePath != null && (revision.sizeBytes ?: 0L) > 0L

    fun isEvicted(zip: File, revision: DeltaEntityRevision): Boolean =
        isMedia(revision) &&
            ledger(zip).get("e:${fileKey(archivePath(revision))}", null) == revision.sha256

    fun reference(snapshot: BackupSnapshot, file: File): DeltaEntityRevision? =
        references(snapshot).firstOrNull { localFile(snapshot.extractedRoot, it) == file.canonicalFile }

    private fun references(snapshot: BackupSnapshot): List<DeltaEntityRevision> =
        DesktopDeltaJournal.read(File(snapshot.extractedRoot, DesktopDeltaJournal.FILE_NAME))
            .map(DesktopDeltaJournal.Entry::revision).filter(::isMedia)

    fun isCloudOnly(snapshot: BackupSnapshot, file: File): Boolean =
        !file.isFile && reference(snapshot, file)?.let { isEvicted(snapshot.sourceZip, it) } == true

    fun pinned(snapshot: BackupSnapshot, file: File): Boolean =
        ledger(snapshot.sourceZip).getBoolean("p:${pathKey(snapshot, file)}", false)

    private fun pathKey(snapshot: BackupSnapshot, file: File): String =
        fileKey(file.canonicalFile.relativeTo(snapshot.extractedRoot.canonicalFile).invariantSeparatorsPath)

    fun togglePin(snapshot: BackupSnapshot, file: File) = synchronized(gate) {
        val pin = !pinned(snapshot, file)
        if (pin && !file.isFile) restore(snapshot, file)
        ledger(snapshot.sourceZip).putBoolean("p:${pathKey(snapshot, file)}", pin)
    }

    fun evictedAudio(zip: File, root: File): Map<String, File> =
        DesktopDeltaJournal.read(File(root, DesktopDeltaJournal.FILE_NAME))
            .map(DesktopDeltaJournal.Entry::revision)
            .filter { it.kind == DeltaEntityKind.RECORDING_AUDIO && isEvicted(zip, it) }
            .mapNotNull { localFile(root, it) }.associateBy { it.nameWithoutExtension }

    private fun locations(snapshot: BackupSnapshot): List<File> =
        listOfNotNull(snapshot.sourceZip, DesktopDeviceIdentity.secondaryBackupPath()?.let(::File))
            .distinctBy { it.absoluteFile.normalize().path }

    fun statistics(snapshot: BackupSnapshot): List<String> {
        val local = snapshot.extractedRoot.walkTopDown().filter(File::isFile).sumOf(File::length)
        val temp = cache.walkTopDown().filter(File::isFile).sumOf(File::length)
        return listOf("On this PC  ${storageSize(local)}", "Temporary cache  ${storageSize(temp)}") +
            locations(snapshot).mapIndexed { index, zip ->
                val root = zip.absoluteFile.parentFile
                val siblings = listOf(DesktopDeltaCloudTransport.INDEX_FILE, SyncManifestCodec.SIBLING_FILE_NAME)
                val objects = File(root, DesktopDeltaCloudTransport.OBJECT_DIRECTORY)
                val bytes = zip.length() + siblings.sumOf { File(root, it).length() } +
                    objects.listFiles().orEmpty().filter(File::isFile).sumOf(File::length)
                "Cloud ${index + 1} folder  ${storageSize(bytes)}"
            }
    }

    fun connected(): Boolean = DesktopSyncMonitor.isOnline()

    fun connectionAllowed(): Boolean {
        if (!connected()) return false
        val unmetered = settings().unmeteredOnly
        return runCatching {
            val command = """
                ${'$'}profile = [Windows.Networking.Connectivity.NetworkInformation, Windows.Networking.Connectivity, ContentType=WindowsRuntime]::GetInternetConnectionProfile()
                if (${'$'}null -eq ${'$'}profile -or ${'$'}profile.GetNetworkConnectivityLevel().ToString() -ne 'InternetAccess') { exit 1 }
                if (${if (unmetered) "\$true" else "\$false"} -and ${'$'}profile.GetConnectionCost().NetworkCostType.ToString() -ne 'Unrestricted') { exit 2 }
            """.trimIndent()
            val process = ProcessBuilder("powershell.exe", "-NoProfile", "-Command", command)
                .redirectErrorStream(true).start()
            if (!process.waitFor(4, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                false
            } else process.exitValue() == 0
        }.getOrDefault(false)
    }

    fun obtain(snapshot: BackupSnapshot, file: File): File {
        if (file.isFile) return file
        val revision = downloadableRevision(snapshot, file)
        cachedCopy(file, revision)?.let { return it }
        val target = File(cache, "${revision.sha256}/${file.name}")
        download(snapshot, revision, target)
        target.setLastModified(System.currentTimeMillis())
        return target
    }

    private fun downloadableRevision(snapshot: BackupSnapshot, file: File): DeltaEntityRevision =
        reference(snapshot, file)?.takeIf { isEvicted(snapshot.sourceZip, it) }
            ?: error("The original media file is unavailable.")

    private fun cachedCopy(file: File, revision: DeltaEntityRevision): File? {
        val target = File(cache, "${revision.sha256}/${file.name}")
        if (target.isFile && System.currentTimeMillis() - target.lastModified() < CACHE_TTL_MS) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        return null
    }

    private fun download(snapshot: BackupSnapshot, revision: DeltaEntityRevision, target: File) {
        check(connectionAllowed()) { "No allowed internet connection. Tap again when you’re back online." }
        DeviceStorage.requireSpace(target, revision.sizeBytes ?: 1L)
        check(locations(snapshot).any { zip ->
            runCatching { copyVerified(zip, revision, target) }.getOrElse {
                if (DeviceStorage.isFull(it)) throw DeviceStorage.Full(it)
                false
            }
        }) { "The verified cloud copy could not be opened. Try again after cloud sync finishes." }
    }

    fun pruneCache(activeFile: File?) {
        val cutoff = System.currentTimeMillis() - CACHE_TTL_MS
        cache.walkTopDown().filter { it.isFile && it != activeFile && it.lastModified() <= cutoff }
            .forEach(File::delete)
    }

    private fun restore(snapshot: BackupSnapshot, file: File) {
        if (!file.isFile) {
            val revision = downloadableRevision(snapshot, file)
            val cached = cachedCopy(file, revision)
            if (cached != null) DeviceStorage.copy(cached, file)
            else download(snapshot, revision, file)
        }
        ledger(snapshot.sourceZip).remove("e:${pathKey(snapshot, file)}")
    }

    fun restoreAll(snapshot: BackupSnapshot, status: (String) -> Unit) = synchronized(gate) {
        val files = references(snapshot).filter { isEvicted(snapshot.sourceZip, it) }
            .mapNotNull { localFile(snapshot.extractedRoot, it) }
        files.forEachIndexed { index, file ->
            status("Downloading media ${index + 1} of ${files.size}…")
            restore(snapshot, file)
        }
        status("All media is available on this PC.")
    }

    fun cleanup(
        snapshot: BackupSnapshot,
        mayRemove: () -> Boolean,
        activeFile: () -> File?,
        status: (String) -> Unit,
        networkAllowed: () -> Boolean = ::connectionAllowed,
        networkPresent: () -> Boolean = ::connected
    ): Boolean = synchronized(gate) {
        pruneCache(activeFile())
        val settings = settings()
        if (!settings.enabled) return true
        if (!networkAllowed()) {
            status("Waiting for the selected connection. Local copies are safe.")
            return false
        }
        val head = snapshot.syncManifest?.revisionId ?: return false
        val checks = locations(snapshot).map { zip ->
            if (BackupPublisher.remoteManifestFor(zip)?.revisionId != head) {
                status("Waiting for each linked cloud folder to reach the current revision.")
                return false
            }
            val root = zip.absoluteFile.parentFile
            zip to DesktopDeltaJournal.read(File(root, DesktopDeltaCloudTransport.INDEX_FILE))
                .associate { it.revision.entityId to it.revision }
        }
        val cutoff = settings.cutoffMillis()
        val notes = snapshot.notes.associateBy(DesktopNote::id)
        val topics = snapshot.items.associateBy(DesktopTopicItem::id)
        val candidates = references(snapshot).filter { revision ->
            val local = localFile(snapshot.extractedRoot, revision) ?: return@filter false
            if (!local.isFile || pinned(snapshot, local)) return@filter false
            val id = revision.entityId.substringAfter(':')
            val created = if (revision.kind == DeltaEntityKind.ATTACHMENT) topics[id]?.createdAt
            else notes[id]?.takeUnless { it.transcriptionStatus in setOf("PENDING", "QUEUED", "TRANSCRIBING") }?.recordedAtEpochMs
            created != null && created in 1L until cutoff
        }
        var removed = 0
        var pending = 0
        var freed = 0L
        candidates.forEachIndexed { index, revision ->
            if (!settings().enabled || !networkPresent() || !mayRemove()) {
                status("Cleanup paused. Remaining local copies are safe.")
                return false
            }
            val local = localFile(snapshot.extractedRoot, revision) ?: return@forEachIndexed
            if (local == activeFile() || pinned(snapshot, local)) return@forEachIndexed
            status("Verifying media ${index + 1} of ${candidates.size}. Keep your connection active.")
            val verified = checks.all { (zip, entries) ->
                val remote = entries[revision.entityId]
                remote != null && remote.operation == DeltaOperation.UPSERT &&
                    remote.relativePath == revision.relativePath && remote.sha256 == revision.sha256 &&
                    remote.sizeBytes == revision.sizeBytes &&
                    runCatching { verifyRemote(zip, head, revision) }.getOrDefault(false)
            }
            if (!verified || !networkPresent() || !mayRemove() || !settings().enabled || local == activeFile() ||
                local.length() != revision.sizeBytes || DeltaContentHash.sha256(local) != revision.sha256 ||
                checks.any { (zip, _) -> BackupPublisher.remoteManifestFor(zip)?.revisionId != head }) {
                pending++
                return@forEachIndexed
            }
            val store = ledger(snapshot.sourceZip)
            store.put("e:${fileKey(archivePath(revision))}", requireNotNull(revision.sha256))
            store.flush()
            if (local.delete()) {
                removed++
                freed += revision.sizeBytes ?: 0L
            }
        }
        if (pending > 0) {
            status("$removed files freed · ${storageSize(freed)}. $pending waiting for provider verification.")
        } else {
            status("Checked media before ${settings.cutoffDate()} against ${checks.size} linked cloud folder(s). $removed files freed · ${storageSize(freed)}.")
        }
        return pending == 0
    }

    private fun verifyRemote(zip: File, head: String, revision: DeltaEntityRevision): Boolean {
        val hash = revision.sha256 ?: return false
        val proof = File(zip.absoluteFile.parentFile, "RiderNotes_Media_Receipts/$hash.verified")
        val expected = "$head\n$hash\n${revision.sizeBytes}"
        val remoteFile = deltaFile(zip, revision).takeIf(File::isFile) ?: zip
        // A provider receipt or an online-only file recalled by Windows establishes
        // remote availability. A synced directory's ordinary local bytes do not.
        val providerVerified = proof.isFile && proof.length() < 512L && proof.readText() == expected
        if (!providerVerified && !isOnlineOnly(remoteFile)) return false
        return copyVerified(zip, revision, null).also { valid ->
            if (valid && !providerVerified) runCatching {
                proof.parentFile.mkdirs()
                proof.writeText(expected)
            }
        }
    }

    private fun isOnlineOnly(file: File): Boolean = runCatching {
        val windows = Native.load("kernel32", FileAttributes::class.java)
        val flags = windows.GetFileAttributesW(WString(file.absolutePath))
        flags != -1 && flags and 0x00400000 != 0 && flags and 0x00000400 != 0
    }.getOrDefault(false)

    private interface FileAttributes : Library {
        fun GetFileAttributesW(path: WString): Int
    }

    private fun deltaFile(zip: File, revision: DeltaEntityRevision): File =
        File(zip.absoluteFile.parentFile, "${DesktopDeltaCloudTransport.OBJECT_DIRECTORY}/${revision.sha256}.${archivePath(revision).substringAfterLast('.')}")

    private fun copyVerified(zip: File, revision: DeltaEntityRevision, target: File?): Boolean {
        fun verify(input: InputStream): Boolean {
            if (target == null) return DeltaContentHash.sha256(input) == revision.sha256
            target.parentFile.mkdirs()
            val staged = File.createTempFile("media-cache-", ".tmp", target.parentFile)
            try {
                staged.outputStream().use(input::copyTo)
                if (staged.length() != revision.sizeBytes || DeltaContentHash.sha256(staged) != revision.sha256) return false
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                return true
            } finally { staged.delete() }
        }
        val objectFile = deltaFile(zip, revision)
        if (objectFile.isFile && objectFile.length() == revision.sizeBytes &&
            objectFile.inputStream().buffered().use(::verify)) return true
        return ZipFile(zip).use { archive ->
            val entry = archive.getEntry(archivePath(revision)) ?: return false
            !entry.isDirectory && entry.size == revision.sizeBytes && archive.getInputStream(entry).buffered().use(::verify)
        }
    }
}
