package com.praveen.ridernotes.desktop

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Reopens the exact local working copy that was marked as awaiting Cloud 1 sync. */
internal class DesktopPendingChanges(
    private val markerDirectory: File = File(System.getProperty("user.home"), "RiderNotesPC/pending-edits"),
    private val importsDirectory: File = BackupImporter.importsDirectory()
) {
    data class Recovery(val working: BackupSnapshot, val base: BackupSnapshot?, val changedAt: Long)

    fun remember(working: BackupSnapshot, base: BackupSnapshot?, changedAt: Long) {
        val source = sourcePath(working.sourceZip)
        val workingRoot = validateRoot(working.extractedRoot)
        val baseRoot = base?.extractedRoot?.canonicalFile?.takeIf { it != workingRoot }
        val marker = JSONObject()
            .put("source", source)
            .put("workingRoot", workingRoot.path)
            .put("baseRoot", baseRoot?.path ?: JSONObject.NULL)
            .put("changedAt", changedAt)
            .put("openedRevision", working.syncManifest?.let(SyncManifestCodec::toJson) ?: JSONObject.NULL)
            .put("zipLastModified", working.sourceZipLastModified)
            .put("zipLength", working.sourceZipLength)
        Files.createDirectories(markerDirectory.toPath())
        val temp = File.createTempFile("pending-", ".tmp", markerDirectory)
        try {
            FileOutputStream(temp).use { output ->
                output.write(marker.toString().toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(temp.toPath(), markerFor(working.sourceZip).toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    fun recover(zip: File): Recovery? {
        val file = markerFor(zip)
        if (!file.exists()) return null
        val marker = JSONObject(file.readText())
        check(marker.getString("source") == sourcePath(zip)) { "The saved working copy belongs to a different backup." }
        val root = validateRoot(File(marker.getString("workingRoot")))
        val openedRevision = marker.optJSONObject("openedRevision")?.let(SyncManifestCodec::fromJson)
        val lastModified = marker.getLong("zipLastModified")
        val length = marker.getLong("zipLength")
        val working = BackupImporter.reopen(zip, root).copy(
            syncManifest = openedRevision,
            sourceZipLastModified = lastModified,
            sourceZipLength = length
        )
        val base = marker.optString("baseRoot", "").takeIf { it.isNotBlank() && !marker.isNull("baseRoot") }
            ?.let { path ->
                runCatching {
                    val baseRoot = validateRoot(File(path))
                    check(baseRoot != root)
                    BackupImporter.reopen(zip, baseRoot).takeIf { it.syncManifest?.revisionId == openedRevision?.revisionId }
                }.getOrNull()
            }
        return Recovery(working, base, marker.getLong("changedAt"))
    }

    fun clear(zip: File) {
        Files.deleteIfExists(markerFor(zip).toPath())
    }

    private fun validateRoot(root: File): File {
        val directory = root.canonicalFile
        require(directory.parentFile == importsDirectory.canonicalFile && directory.isDirectory) {
            "The local working folder could not be found at ${root.path}."
        }
        return directory
    }

    private fun sourcePath(zip: File): String = zip.absoluteFile.normalize().path
    private fun markerFor(zip: File): File = File(markerDirectory, "${DeltaContentHash.sha256(sourcePath(zip))}.json")
}
