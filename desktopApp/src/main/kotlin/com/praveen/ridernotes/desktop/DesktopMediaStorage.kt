package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.DeviceStorage

import com.praveen.ridernotes.common.MediaRetentionSettings
import com.praveen.ridernotes.common.storageSize
import org.json.JSONObject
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

    fun verifyCloud1Download(snapshot: BackupSnapshot, download: File): String = synchronized(gate) {
        val source = snapshot.sourceZip.absoluteFile
        val archive = download.canonicalFile
        val localAppData = File(System.getProperty("user.home"), "RiderNotesPC").canonicalFile.toPath()
        val linkedFolders = locations(snapshot).map { it.canonicalFile.parentFile.toPath() }
        require(archive.isFile && archive.extension.equals("zip", ignoreCase = true)) { "Choose the ZIP downloaded from Google Drive." }
        require(!archive.toPath().startsWith(localAppData) && linkedFolders.none { archive.toPath().startsWith(it) }) {
            "Choose the browser download from your Downloads folder, outside the linked cloud folders and Rider Notes app data."
        }

        val state = requireNotNull(BackupPublisher.remoteManifestFor(source)) { "Open the current Cloud 1 backup first." }
        require(state.revisionId == snapshot.syncManifest?.revisionId) {
            "Cloud 1 changed. Open the latest version before verifying a download."
        }
        val indexFile = File(source.parentFile, DesktopDeltaCloudTransport.INDEX_FILE)
        val checkpointHash = DeltaContentHash.sha256(source)
        var checkpointMatches = archive.length() == source.length() && DeltaContentHash.sha256(archive) == checkpointHash
        val verifiedObjects = mutableSetOf<String>()
        var verifiedIndexHash: String? = null
        if (!checkpointMatches) {
            ZipFile(archive).use { zip ->
                val checkpointNames = zip.entries().asSequence().filter {
                    !it.isDirectory && it.name.substringAfterLast('/') == source.name &&
                        it.size == source.length()
                }
                checkpointMatches = checkpointNames.any {
                    zip.getInputStream(it).buffered().use(DeltaContentHash::sha256) == checkpointHash
                }
                if (indexFile.isFile) {
                    val indexHash = DeltaContentHash.sha256(indexFile)
                    val prefix = matchingDownloadedIndex(zip, state, indexHash, indexFile.length())
                    if (prefix != null) {
                        verifiedIndexHash = indexHash
                        references(snapshot).forEach { revision ->
                            val hash = requireNotNull(revision.sha256)
                            val name = deltaFile(source, revision).name
                            val entry = zip.getEntry("$prefix${DesktopDeltaCloudTransport.OBJECT_DIRECTORY}/$name")
                            if (entry != null && !entry.isDirectory && entry.size == revision.sizeBytes &&
                                zip.getInputStream(entry).buffered().use(DeltaContentHash::sha256) == hash
                            ) verifiedObjects.add(hash)
                        }
                    }
                }
            }
        }
        require(checkpointMatches || verifiedObjects.isNotEmpty()) {
            "The download does not match the linked Cloud 1 backup. Download the current Rider Notes folder from Google Drive and try again."
        }
        check(BackupPublisher.remoteManifestFor(source) == state) {
            "Cloud 1 changed during verification. Download the latest copy and retry."
        }
        val store = ledger(source)
        if (checkpointMatches) store.put(WEB_CHECKPOINT_HASH, checkpointHash)
        val indexHash = verifiedIndexHash
        if (indexHash != null) {
            verifiedObjects.forEach { hash -> store.put(webObjectKey(hash), "${state.revisionId}:$indexHash") }
        }
        store.flush()
        if (checkpointMatches) "Cloud 1 checkpoint verified from your download."
        else "${verifiedObjects.size} Cloud 1 media objects verified from your download."
    }

    private fun matchingDownloadedIndex(zip: ZipFile, state: SyncManifest, indexHash: String, indexSize: Long): String? {
        if (state.deltaIndexSha256 != null && state.deltaIndexSha256 != indexHash) return null
        val stateName = SyncManifestCodec.SIBLING_FILE_NAME
        return zip.entries().asSequence().filter {
            it.name.substringAfterLast('/') == stateName && it.size in 1L..8192L
        }.firstNotNullOfOrNull { manifest ->
            val prefix = manifest.name.removeSuffix(stateName)
            val remoteState = runCatching {
                zip.getInputStream(manifest).bufferedReader().use { SyncManifestCodec.fromJson(JSONObject(it.readText())) }
            }.getOrNull()
            val index = zip.getEntry("$prefix${DesktopDeltaCloudTransport.INDEX_FILE}")
            prefix.takeIf {
                remoteState == state && index != null && !index.isDirectory && index.size == indexSize &&
                    zip.getInputStream(index).buffered().use(DeltaContentHash::sha256) == indexHash
            }
        }
    }

    private const val WEB_CHECKPOINT_HASH = "web-checkpoint-hash"
    private fun webObjectKey(hash: String) = "web-object:$hash"

    fun cleanup(
        snapshot: BackupSnapshot,
        mayRemove: () -> Boolean,
        activeFile: () -> File?,
        status: (String) -> Unit,
        networkAllowed: () -> Boolean = ::connectionAllowed,
        networkPresent: () -> Boolean = ::connected,
        placeholder: (File) -> WindowsCloudFiles.Placeholder? = WindowsCloudFiles::placeholder
    ): Boolean = synchronized(gate) {
        pruneCache(activeFile())
        val settings = settings()
        if (!settings.enabled) return true
        if (!networkAllowed()) {
            status("Waiting for the selected connection. Local copies are safe.")
            return false
        }
        val head = snapshot.syncManifest?.revisionId ?: return false
        val clouds = locations(snapshot)
        val behind = clouds.mapIndexedNotNull { index, zip ->
            "Cloud ${index + 1}".takeIf { BackupPublisher.remoteManifestFor(zip)?.revisionId != head }
        }
        if (behind.isNotEmpty()) {
            status("${behind.joinToString()} waiting for the current revision. Local copies are safe.")
            return false
        }
        val checks = clouds.map { zip ->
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
        var localChecksChanged = 0
        val cloudIssues = List(checks.size) { linkedMapOf<Verification, Int>() }
        val recalledBackups = mutableMapOf<File, Pair<Long, Long>>()
        val cloud1Proofs = ledger(snapshot.sourceZip)
        val webCheckpointMatches by lazy {
            val hash = cloud1Proofs.get(WEB_CHECKPOINT_HASH, null)
            hash != null && runCatching { DeltaContentHash.sha256(snapshot.sourceZip) == hash }.getOrDefault(false)
        }
        val cloud1IndexHash by lazy {
            runCatching {
                DeltaContentHash.sha256(File(snapshot.sourceZip.absoluteFile.parentFile, DesktopDeltaCloudTransport.INDEX_FILE))
            }.getOrNull()
        }
        var freed = 0L
        candidates.forEachIndexed { index, revision ->
            if (!settings().enabled || !networkPresent() || !mayRemove()) {
                status("Cleanup paused. Remaining local copies are safe.")
                return false
            }
            val local = localFile(snapshot.extractedRoot, revision) ?: return@forEachIndexed
            if (local == activeFile() || pinned(snapshot, local)) return@forEachIndexed
            status("Verifying media ${index + 1} of ${candidates.size}. Keep your connection active.")
            var verified = true
            checks.forEachIndexed { cloudIndex, (zip, entries) ->
                val remote = entries[revision.entityId]
                val result = if (remote != null && remote.operation == DeltaOperation.UPSERT &&
                    remote.relativePath == revision.relativePath && remote.sha256 == revision.sha256 &&
                    remote.sizeBytes == revision.sizeBytes
                ) verifyRemote(zip, head, revision, placeholder, recalledBackups) { file ->
                    if (cloudIndex != 0) false
                    else if (file == zip) webCheckpointMatches
                    else {
                        val objectProof = revision.sha256?.let { cloud1Proofs.get(webObjectKey(it), null) }
                        objectProof != null && cloud1IndexHash?.let { objectProof == "$head:$it" } == true
                    }
                }
                else Verification.INDEX_MISMATCH
                if (result != Verification.VERIFIED) {
                    verified = false
                    val issues = cloudIssues[cloudIndex]
                    issues[result] = (issues[result] ?: 0) + 1
                }
            }
            if (!verified) {
                pending++
                return@forEachIndexed
            }
            if (!networkPresent() || !mayRemove() || !settings().enabled || local == activeFile() ||
                local.length() != revision.sizeBytes || DeltaContentHash.sha256(local) != revision.sha256 ||
                checks.any { (zip, _) -> BackupPublisher.remoteManifestFor(zip)?.revisionId != head }) {
                localChecksChanged++
                return@forEachIndexed
            }
            val store = ledger(snapshot.sourceZip)
            val evictionKey = "e:${fileKey(archivePath(revision))}"
            store.put(evictionKey, requireNotNull(revision.sha256))
            store.flush()
            if (local.delete()) {
                removed++
                freed += revision.sizeBytes ?: 0L
            } else {
                store.remove(evictionKey)
                store.flush()
                localChecksChanged++
            }
        }
        if (pending > 0 || localChecksChanged > 0) {
            status(buildString {
                append("$removed files freed · ${storageSize(freed)}.")
                if (pending > 0) append(" $pending waiting for cloud verification.")
                cloudIssues.forEachIndexed { index, issues ->
                    if (issues.isNotEmpty()) {
                        append("\nCloud ${index + 1} · ")
                        append(issues.entries.joinToString(", ") { (reason, count) -> "$count ${reason.description}" })
                    }
                }
                if (cloudIssues.firstOrNull()?.containsKey(Verification.PROOF_UNAVAILABLE) == true) {
                    append("\nDownload the Rider Notes folder from Google Drive on the web, then choose Verify Cloud 1 download.")
                }
                if (localChecksChanged > 0) append("\n$localChecksChanged kept after the final safety check.")
            })
        } else {
            status("Checked media before ${settings.cutoffDate()} against ${checks.size} linked cloud folder(s). $removed files freed · ${storageSize(freed)}.")
        }
        return pending == 0 && localChecksChanged == 0
    }

    private enum class Verification(val description: String) {
        VERIFIED("verified"),
        INDEX_MISMATCH("missing or different in the cloud index"),
        PROVIDER_PENDING("still waiting for the provider to finish syncing"),
        PROOF_UNAVAILABLE("without provider confirmation"),
        CONTENT_UNAVAILABLE("with missing, unreadable, or different contents")
    }

    private fun verifyRemote(
        zip: File,
        head: String,
        revision: DeltaEntityRevision,
        placeholder: (File) -> WindowsCloudFiles.Placeholder?,
        recalledBackups: MutableMap<File, Pair<Long, Long>>,
        verifiedFromDownload: (File) -> Boolean
    ): Verification {
        val hash = revision.sha256 ?: return Verification.CONTENT_UNAVAILABLE
        val proof = File(zip.absoluteFile.parentFile, "RiderNotes_Media_Receipts/$hash.verified")
        val expected = "$head\n$hash\n${revision.sizeBytes}"
        val receipt = runCatching {
            proof.isFile && proof.length() < 512L && proof.readText() == expected
        }.getOrDefault(false)
        val objectFile = deltaFile(zip, revision)
        var pendingProvider = false
        var unconfirmed = false
        var corrupt = false
        for (file in listOf(objectFile, zip).filter(File::isFile)) {
            val before = placeholder(file)
            if (before?.inSync == false) {
                pendingProvider = true
                continue
            }
            val onlineOnly = before == null && WindowsCloudFiles.isOnlineOnly(file)
            val fingerprint = file.length() to file.lastModified()
            val recalledDuringCheck = file == zip && recalledBackups[file] == fingerprint
            if (!receipt && before == null && !onlineOnly && !recalledDuringCheck && !verifiedFromDownload(file)) {
                unconfirmed = true
                continue
            }
            // Validate the contents of the exact source whose provider status was checked.
            val valid = runCatching {
                readMedia(file, zip, revision) { DeltaContentHash.sha256(it) == hash }
            }.getOrDefault(false)
            if (!valid) {
                corrupt = true
                continue
            }
            if (fingerprint != (file.length() to file.lastModified()) ||
                (before != null && placeholder(file) != before)
            ) {
                pendingProvider = true
                continue
            }
            if (file == zip && onlineOnly) recalledBackups[file] = fingerprint
            if (!receipt && (onlineOnly || recalledDuringCheck)) runCatching {
                proof.parentFile.mkdirs()
                proof.writeText(expected)
            }
            return Verification.VERIFIED
        }
        return when {
            pendingProvider -> Verification.PROVIDER_PENDING
            corrupt -> Verification.CONTENT_UNAVAILABLE
            unconfirmed -> Verification.PROOF_UNAVAILABLE
            else -> Verification.CONTENT_UNAVAILABLE
        }
    }

    private fun deltaFile(zip: File, revision: DeltaEntityRevision): File =
        File(zip.absoluteFile.parentFile, "${DesktopDeltaCloudTransport.OBJECT_DIRECTORY}/${revision.sha256}.${archivePath(revision).substringAfterLast('.')}")

    private fun copyVerified(zip: File, revision: DeltaEntityRevision, target: File): Boolean {
        fun verify(input: InputStream): Boolean {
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
        return (objectFile.isFile && readMedia(objectFile, zip, revision, ::verify)) ||
            readMedia(zip, zip, revision, ::verify)
    }

    private fun readMedia(
        source: File,
        zip: File,
        revision: DeltaEntityRevision,
        read: (InputStream) -> Boolean
    ): Boolean {
        if (source != zip) {
            return source.length() == revision.sizeBytes && source.inputStream().buffered().use(read)
        }
        return ZipFile(zip).use { archive ->
            val entry = archive.getEntry(archivePath(revision)) ?: return false
            !entry.isDirectory && entry.size == revision.sizeBytes && archive.getInputStream(entry).buffered().use(read)
        }
    }
}
