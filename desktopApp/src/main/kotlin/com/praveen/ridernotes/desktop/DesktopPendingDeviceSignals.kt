package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.PendingDeviceNotice
import org.json.JSONArray
import java.io.File

/**
 * Each device advertises its own pending state to every linked cloud. Optional
 * primary-to-secondary mirroring relays other devices' statuses independently.
 * No backup, manifests, journal, dirty flag, or conflict-resolution state is edited.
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

    private val knownByFolder = mutableMapOf<String, List<PendingDeviceNotice>>()

    private fun cacheFile(folder: String): File =
        File(cacheDirectory, "${DeltaContentHash.sha256(folder)}.json")

    private fun loadKnown(folder: String): List<PendingDeviceNotice> = runCatching {
        val file = cacheFile(folder)
        if (!file.isFile || file.length() > 1_048_576L) return emptyList()
        val array = JSONArray(file.readText())
        (0 until array.length()).mapNotNull { PendingDeviceNotice.decode(array.getString(it)) }
    }.getOrDefault(emptyList())

    private fun persist(folder: String, known: List<PendingDeviceNotice>) {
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

    private fun folderKey(root: File): String = root.absoluteFile.normalize().path

    private fun cached(root: File): List<PendingDeviceNotice> =
        knownByFolder.getOrPut(folderKey(root)) { loadKnown(folderKey(root)) }

    private fun remember(root: File, notices: List<PendingDeviceNotice>) {
        val key = folderKey(root)
        if (cached(root) != notices) {
            knownByFolder[key] = notices
            persist(key, notices)
        }
    }

    private fun readFolder(root: File): List<PendingDeviceNotice> =
        runCatching { root.listFiles()?.mapNotNull(::read) }.getOrNull().orEmpty()

    /**
     * A direct writer can repair its own unreadable marker; a relay must never
     * replace unreadable foreign bytes or a newer status from the other cloud.
     */
    private fun publish(root: File, notice: PendingDeviceNotice, own: Boolean): Boolean = runCatching {
        if (!root.isDirectory) return false
        val target = File(root, notice.fileName)
        if (target.canonicalFile.parentFile != root.canonicalFile) return false
        val existing = read(target)
        if (existing == notice) return true
        if (!own && existing == null && target.exists()) return false
        if (!PendingDeviceNotice.shouldWrite(existing, notice)) return false
        writeNotice(root, notice)
    }.getOrDefault(false)

    @Synchronized
    fun exchange(
        primaryZip: File,
        localPending: Boolean,
        secondaryZip: File? = null,
        mirrorEnabled: Boolean = false
    ): Observation {
        val primary = primaryZip.absoluteFile.parentFile ?: return Observation(emptyList(), emptyList())
        val secondary = secondaryZip?.absoluteFile?.parentFile?.takeUnless {
            runCatching { it.canonicalFile == primary.canonicalFile }.getOrDefault(it == primary)
        }
        val roots = listOfNotNull(primary, secondary)
        val before = roots.fold(emptyList<PendingDeviceNotice>()) { acc, root ->
            PendingDeviceNotice.mergeKnown(acc, cached(root))
        }
        val oldOthers = PendingDeviceNotice.pendingOthers(before, selfId)
        val observed = roots.associateWith { root ->
            PendingDeviceNotice.mergeKnown(cached(root), readFolder(root))
        }
        val combined = observed.values.fold(emptyList<PendingDeviceNotice>()) { acc, notices ->
            PendingDeviceNotice.mergeKnown(acc, notices)
        }
        val previous = combined.firstOrNull { it.deviceId == selfId }
        // Keep pending while the authoritative primary revision is explicitly awaiting
        // provider upload. An unavailable secondary never changes the primary dirty flag.
        val awaitingProvider = !localPending && previous?.pending == true &&
            runCatching { providerInSync(File(primary, SyncManifestCodec.SIBLING_FILE_NAME)) == false }
                .getOrDefault(false)
        val desired = PendingDeviceNotice.desiredOwnStatus(
            combined, selfId, selfName, "WINDOWS_PC", localPending || awaitingProvider
        )

        // Stage the exact same own notice in both clouds, even if relay is disabled
        // or one destination is unavailable. Cache desired state for later retries.
        roots.forEach { root ->
            var known = observed.getValue(root)
            if (desired != null) {
                known = PendingDeviceNotice.mergeKnown(known, listOf(desired))
            }
            remember(root, known)
        }
        if (desired != null) publish(primary, desired, own = true)

        if (secondary != null) {
            val targets = PendingDeviceNotice.secondaryTargets(
                observed.getValue(primary), desired, mirrorEnabled, selfId
            )
            targets.forEach { notice ->
                val own = notice.deviceId == selfId
                if (publish(secondary, notice, own = own) && !own) {
                    remember(secondary, PendingDeviceNotice.mergeKnown(cached(secondary), listOf(notice)))
                }
            }
        }
        val next = PendingDeviceNotice.pendingOthers(
            roots.fold(emptyList<PendingDeviceNotice>()) { acc, root ->
                PendingDeviceNotice.mergeKnown(acc, cached(root))
            }, selfId
        )
        return Observation(next, PendingDeviceNotice.newEpisodes(oldOthers, next))
    }
}
