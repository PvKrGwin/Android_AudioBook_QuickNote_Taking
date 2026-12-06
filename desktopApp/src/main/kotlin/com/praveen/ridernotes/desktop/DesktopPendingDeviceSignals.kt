package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.PendingDeviceNotice
import org.json.JSONArray
import java.io.File

/**
 * Per-device advisory sidecars in the linked primary folder, with optional one-way
 * mirroring to Cloud 2. This class never edits the backup, manifests, journal,
 * dirty flag, or conflict-resolution state.
 */
internal class DesktopPendingDeviceSignals(
    private val cacheDirectory: File = File(System.getProperty("user.home"), "RiderNotesPC/pending-device-signals"),
    private val selfId: String = DesktopDeviceIdentity.id(),
    private val selfName: String = DesktopDeviceIdentity.name(),
    private val providerInSync: (File) -> Boolean? = { WindowsCloudFiles.placeholder(it)?.inSync }
) {
    data class Observation(
        val notices: List<PendingDeviceNotice>,
        val newEpisodes: List<PendingDeviceNotice>
    )

    private var scope: String? = null
    private var known: List<PendingDeviceNotice> = emptyList()

    private fun cacheFile(folder: String): File =
        File(cacheDirectory, "${DeltaContentHash.sha256(folder)}.json")

    private fun loadKnown(folder: String): List<PendingDeviceNotice> = runCatching {
        val file = cacheFile(folder)
        if (!file.isFile || file.length() > 1_048_576L) return emptyList()
        val array = JSONArray(file.readText())
        (0 until array.length()).mapNotNull { PendingDeviceNotice.decode(array.getString(it)) }
    }.getOrDefault(emptyList())

    private fun persist(folder: String) {
        runCatching {
            val array = JSONArray()
            known.forEach { array.put(it.encode()) }
            val bytes = array.toString().toByteArray(Charsets.UTF_8)
            DeviceStorage.writeAtomically(cacheFile(folder), bytes.size.toLong()) { it.write(bytes) }
        }
    }

    private fun read(file: File): PendingDeviceNotice? = runCatching {
        if (!PendingDeviceNotice.isNoticeFile(file.name) || !file.isFile ||
            file.length() > PendingDeviceNotice.MAX_BYTES) return null
        file.inputStream().use {
            PendingDeviceNotice.readBounded(it)?.let { text -> PendingDeviceNotice.decode(text, file.name) }
        }
    }.getOrNull()

    private fun writeNotice(root: File, notice: PendingDeviceNotice): Boolean = runCatching {
        val target = File(root, notice.fileName)
        require(target.canonicalFile.parentFile == root.canonicalFile)
        val bytes = notice.encode().toByteArray(Charsets.UTF_8)
        DeviceStorage.writeAtomically(target, bytes.size.toLong()) { it.write(bytes) }
        read(target) == notice
    }.getOrDefault(false)

    /**
     * Mirror the latest known Cloud 1 statuses, including clean tombstones.
     * Cloud 2 is never a source of local dirty state or Cloud 1 revisions.
     * Do not regress a newer Cloud 2 status if provider listings are delayed.
     * Each poll retries missing or stale copies; a mirror failure is advisory only.
     */
    private fun mirrorNotices(primaryRoot: File, secondaryZip: File, notices: List<PendingDeviceNotice>) {
        val secondaryRoot = secondaryZip.absoluteFile.parentFile ?: return
        if (!secondaryRoot.isDirectory || secondaryRoot.canonicalFile == primaryRoot.canonicalFile) return
        notices.forEach { notice ->
            runCatching {
                val target = File(secondaryRoot, notice.fileName)
                // Never write through a link outside the configured cloud folder.
                if (target.canonicalFile.parentFile != secondaryRoot.canonicalFile) return@runCatching
                val existing = read(target)
                if (existing == notice) return@runCatching
                // An unreadable existing file could be a newer provider write in progress.
                // Retry the next poll rather than replacing unknown bytes.
                if (existing == null && target.exists()) return@runCatching
                if (existing != null &&
                    PendingDeviceNotice.mergeKnown(listOf(existing), listOf(notice)).single() != notice
                ) return@runCatching
                writeNotice(secondaryRoot, notice)
            }
        }
    }

    @Synchronized
    fun exchange(
        primaryZip: File,
        localPending: Boolean,
        secondaryZip: File? = null,
        mirrorEnabled: Boolean = false
    ): Observation {
        val root = primaryZip.absoluteFile.parentFile
            ?: return Observation(emptyList(), emptyList())
        val folder = root.absoluteFile.normalize().path
        if (scope != folder) {
            scope = folder
            known = loadKnown(folder)
        }
        val before = known
        val oldOthers = PendingDeviceNotice.pendingOthers(before, selfId)
        val files = runCatching { root.listFiles() }.getOrNull()
            ?: return Observation(oldOthers, emptyList())
        val received = files.mapNotNull(::read)
        known = PendingDeviceNotice.mergeKnown(known, received)
        val previous = known.firstOrNull { it.deviceId == selfId }
        // If the app has published the revision but the provider explicitly reports
        // its manifest is still pending, leave the prior notice visible for now.
        val awaitingProvider = !localPending && previous?.pending == true &&
            runCatching { providerInSync(File(root, SyncManifestCodec.SIBLING_FILE_NAME)) == false }
                .getOrDefault(false)
        val desired = PendingDeviceNotice.transition(
            previous, selfId, selfName, "WINDOWS_PC", localPending || awaitingProvider
        )
        var ownStatusStaged = true
        if (desired != null) {
            known = PendingDeviceNotice.mergeKnown(known, listOf(desired))
            val visible = received.firstOrNull { it.deviceId == selfId }
            if (visible != desired) {
                ownStatusStaged = writeNotice(root, desired)
            }
        }
        if (known != before) persist(folder)
        // Do not mirror our newly calculated status if we could not stage it in Cloud 1.
        // Other devices' last known states remain available for independent mirror repair.
        if (mirrorEnabled && secondaryZip != null) {
            val mirrorable = known.filter { it.deviceId != selfId || ownStatusStaged }
            runCatching { mirrorNotices(root, secondaryZip, mirrorable) }
        }
        val next = PendingDeviceNotice.pendingOthers(known, selfId)
        return Observation(next, PendingDeviceNotice.newEpisodes(oldOthers, next))
    }
}
