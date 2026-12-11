package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.topic.TopicFolderNode
import com.praveen.ridernotes.common.topic.TopicFolderTree
import org.json.JSONObject
import java.io.File

/** Conservative merge: retain every independently identified note and Topic point. */
object BackupMerger {
    fun keepBoth(
        base: BackupSnapshot,
        local: BackupSnapshot,
        cloud: BackupSnapshot
    ): BackupSnapshot {
        copyLocalOnlyRecordings(local, cloud)
        copyLocalOnlyAssets(local, cloud)
        mergeNoteEdits(base, local, cloud)

        val groups = mergeById(base.groups, local.groups, cloud.groups) { it.id }
        val displaced = TopicFolderTree.displacedRoots(groups.map {
            TopicFolderNode(it.id, it.name, it.parentId, it.order)
        })
        val items = mergeById(base.items, local.items, cloud.items) { it.id }
        val placements = mergeById(base.placements, local.placements, cloud.placements) { it.id }
            .groupBy { it.groupId }
            .values
            .flatMap { values ->
                values.sortedBy { it.order }.mapIndexed { index, value -> value.copy(order = index) }
            }
        return BackupEditor.saveLibrary(
            snapshot = cloud,
            groups = groups.map { if (it.id in displaced) it.copy(parentId = null) else it },
            items = items,
            placements = placements,
            legend = cloud.colorLegend + local.colorLegend
        )
    }

    private fun mergeNoteEdits(base: BackupSnapshot, local: BackupSnapshot, cloud: BackupSnapshot) {
        val commonIds = local.notes.map(DesktopNote::id).intersect(cloud.notes.map(DesktopNote::id).toSet())
        val transcriptKeys = listOf("editedTranscript", "editedTranscriptSegments")
        fun metadata(snapshot: BackupSnapshot, id: String): File? =
            snapshot.extractedRoot.walkTopDown().firstOrNull { it.isFile && it.name == "$id.json" }
        commonIds.forEach { id ->
            val baseFile = metadata(base, id) ?: return@forEach
            val localFile = metadata(local, id) ?: return@forEach
            val cloudFile = metadata(cloud, id) ?: return@forEach
            val original = JSONObject(baseFile.readText())
            val edited = JSONObject(localFile.readText())
            val edits = buildList {
                if (transcriptKeys.any { original.opt(it)?.toString() != edited.opt(it)?.toString() }) {
                    addAll(transcriptKeys)
                }
                if (original.optBoolean("topicOnly", false) != edited.optBoolean("topicOnly", false)) {
                    add("topicOnly")
                }
            }
            if (edits.isEmpty()) return@forEach
            val latest = JSONObject(cloudFile.readText())
            edits.forEach { key ->
                if (edited.has(key)) latest.put(key, edited.get(key)) else latest.remove(key)
            }
            cloudFile.writeText(latest.toString(2))
        }
    }

    private fun copyLocalOnlyRecordings(local: BackupSnapshot, cloud: BackupSnapshot) {
        val cloudIds = cloud.notes.mapTo(mutableSetOf()) { it.id }
        local.notes.filter { it.id !in cloudIds }.forEach { note ->
            note.audioFile?.takeIf { DesktopMediaStorage.isCloudOnly(local, it) }?.let { reference ->
                val target = File(cloud.extractedRoot, "recordings/${reference.name}")
                target.parentFile?.mkdirs()
                DesktopMediaStorage.obtain(local, reference).copyTo(target, overwrite = false)
            }
            local.extractedRoot.walkTopDown()
                .filter { it.isFile && it.nameWithoutExtension == note.id }
                .forEach { source ->
                    val target = File(cloud.extractedRoot, "recordings/${source.name}")
                    target.parentFile?.mkdirs()
                    if (!target.exists()) source.copyTo(target)
                }
        }
    }

    private fun copyLocalOnlyAssets(local: BackupSnapshot, cloud: BackupSnapshot) {
        val localAssets = File(local.libraryRoot, "assets")
        localAssets.walkTopDown().filter(File::isFile).forEach { source ->
            val relative = source.relativeTo(local.libraryRoot).invariantSeparatorsPath
            val target = File(cloud.libraryRoot, relative)
            if (!target.exists()) {
                target.parentFile?.mkdirs()
                source.copyTo(target)
            }
        }

        val placedIds = local.placements.mapTo(hashSetOf()) { it.itemId }
        val cloudRoot = cloud.libraryRoot.canonicalFile
        val sources = listOfNotNull(local.sourceZip, DesktopDeviceIdentity.secondaryBackupPath()?.let(::File))
            .distinctBy { it.canonicalFile }
        local.items.asSequence()
            .filter { it.type == "ATTACHMENT" && it.id in placedIds }
            .mapNotNull { it.target }
            .distinct()
            .forEach { relative ->
                val source = File(local.libraryRoot, relative)
                if (source.isFile) return@forEach
                val revision = DesktopMediaStorage.reference(local, source)?.takeIf {
                    DesktopMediaStorage.isEvicted(local.sourceZip, it)
                } ?: return@forEach
                val target = File(cloudRoot, relative).canonicalFile
                require(target != cloudRoot && target.toPath().startsWith(cloudRoot.toPath())) {
                    "Unsafe Topic attachment path."
                }
                if (target.isFile || DesktopMediaStorage.reference(cloud, target) != null) return@forEach
                // A peer removed the previous cloud reference while this PC still has a placement.
                // Restore verified bytes from a checkpoint or delta object before adopting the merge.
                check(sources.any { DesktopDeltaCloudTransport.copyVerifiedFromCloud(it, revision, target) }) {
                    "Could not recover ${target.name}, which is still linked in Topics on this PC. " +
                        "Check the cloud copies and retry."
                }
            }
    }

    private fun <T> mergeById(
        base: List<T>,
        local: List<T>,
        cloud: List<T>,
        id: (T) -> String
    ): List<T> {
        val baseMap = base.associateBy(id)
        val localMap = local.associateBy(id)
        val cloudMap = cloud.associateBy(id)
        return (localMap.keys + cloudMap.keys).mapNotNull { key ->
            val original = baseMap[key]
            val localValue = localMap[key]
            val cloudValue = cloudMap[key]
            when {
                localValue == null -> cloudValue // Safe keep-both: do not propagate deletion.
                cloudValue == null -> localValue
                localValue == cloudValue -> localValue
                localValue == original -> cloudValue
                cloudValue == original -> localValue
                else -> localValue // Same entity edited twice: local preference, never delete cloud-only IDs.
            }
        }
    }
}
