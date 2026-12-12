package com.praveen.ridernotes.desktop

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DesktopMediaStorageTest {
    @Test
    fun cloud1DownloadVerifiesCheckpointAndDeltaBytesIndependently() {
        val temp = createTempDirectory("rider-browser-verification-").toFile()
        val source = File(temp, "cloud1/RiderNotes_Full_Backup.zip").apply { parentFile.mkdirs() }
        val downloads = File(temp, "downloads").apply { mkdirs() }
        val originalSettings = DesktopMediaStorage.settings()
        val originalSecondary = DesktopDeviceIdentity.secondaryBackupPath()
        val originalPrimary = DesktopDeviceIdentity.lastBackupPath()
        try {
            DesktopDeviceIdentity.rememberSecondaryBackupPath(null)
            DesktopMediaStorage.saveSettings(originalSettings.copy(enabled = true, days = 7))
            ZipOutputStream(source.outputStream()).use { archive ->
                val metadata = """{"title":"Test","sourceApp":"PC","recordedAtEpochMs":1,"transcriptionStatus":"COMPLETED"}"""
                val checkpoint = mapOf(
                    "library.json" to """{"groups":[],"items":[],"placements":[]}""",
                    "recordings/baseline.json" to metadata,
                    "recordings/changed.json" to metadata,
                    "recordings/baseline.wav" to "baseline audio",
                    "recordings/changed.wav" to "original audio"
                )
                checkpoint.forEach { (name, data) ->
                    archive.putNextEntry(ZipEntry(name))
                    archive.write(data.toByteArray())
                    archive.closeEntry()
                }
            }
            val initial = BackupPublisher.publish(BackupImporter.import(source))
            val changed = requireNotNull(initial.notes.single { it.id == "changed" }.audioFile)
            changed.writeText("modified audio")
            val current = BackupPublisher.publish(initial)
            val baselineFile = requireNotNull(current.notes.single { it.id == "baseline" }.audioFile)
            val changedFile = requireNotNull(current.notes.single { it.id == "changed" }.audioFile)
            fun cleanup() = DesktopMediaStorage.cleanup(
                current, mayRemove = { true }, activeFile = { null }, status = {},
                networkAllowed = { true }, networkPresent = { true }, placeholder = { null }
            )

            assertFailsWith<IllegalArgumentException> { DesktopMediaStorage.verifyCloud1Download(current, source) }
            assertFalse(cleanup())
            val downloadedCheckpoint = source.copyTo(File(downloads, source.name))
            DesktopMediaStorage.verifyCloud1Download(current, downloadedCheckpoint)
            assertFalse(cleanup())
            assertFalse(baselineFile.exists())
            assertTrue(changedFile.isFile)

            val downloadedFolder = File(downloads, "Rider Notes.zip")
            ZipOutputStream(downloadedFolder.outputStream()).use { archive ->
                source.parentFile.walkTopDown().filter(File::isFile).forEach { file ->
                    archive.putNextEntry(ZipEntry("Rider Notes/${file.relativeTo(source.parentFile).invariantSeparatorsPath}"))
                    file.inputStream().use { it.copyTo(archive) }
                    archive.closeEntry()
                }
            }
            DesktopMediaStorage.verifyCloud1Download(current, downloadedFolder)
            assertTrue(cleanup())
            assertFalse(changedFile.exists())
        } finally {
            if (originalPrimary != null) DesktopDeviceIdentity.rememberBackupPath(originalPrimary)
            DesktopDeviceIdentity.rememberSecondaryBackupPath(originalSecondary)
            DesktopMediaStorage.saveSettings(originalSettings)
            temp.deleteRecursively()
        }
    }

    @Test
    fun cleanupRequiresBothCloudsAndAcceptsAnInSyncWindowsPlaceholder() {
        val temp = createTempDirectory("rider-storage-test-").toFile()
        val zip = File(temp, "RiderNotes_Full_Backup.zip")
        val mirror = File(temp, "OneDrive/RiderNotes_Full_Backup.zip")
        val mediaBytes = ByteArray(150) { (it + 1).toByte() }
        val originalSettings = DesktopMediaStorage.settings()
        val originalSecondary = DesktopDeviceIdentity.secondaryBackupPath()
        val originalPrimary = DesktopDeviceIdentity.lastBackupPath()
        try {
            DesktopDeviceIdentity.rememberSecondaryBackupPath(mirror.absolutePath)
            DesktopMediaStorage.saveSettings(originalSettings.copy(enabled = true, days = 7))
            ZipOutputStream(zip.outputStream()).use { archive ->
                val entries = mapOf(
                    "library.json" to """{"groups":[],"items":[],"placements":[]}""".toByteArray(),
                    "recordings/voice.json" to
                        """{"title":"Test","sourceApp":"PC","recordedAtEpochMs":1,"transcriptionStatus":"COMPLETED"}""".toByteArray(),
                    "recordings/voice.wav" to mediaBytes
                )
                entries.forEach { (entry, bytes) ->
                    archive.putNextEntry(ZipEntry(entry))
                    archive.write(bytes)
                    archive.closeEntry()
                }
            }
            val published = BackupPublisher.publish(BackupImporter.import(zip))
            val file = requireNotNull(published.notes.single().audioFile)
            val reference = requireNotNull(DesktopMediaStorage.reference(published, file))
            var message = ""
            var mirrorPlaceholder: WindowsCloudFiles.Placeholder? = null
            var primaryStillSyncing = false
            var restartPrimarySyncDuringMirrorCheck = false
            fun cleanup(snapshot: BackupSnapshot = published) = DesktopMediaStorage.cleanup(
                snapshot, mayRemove = { true }, activeFile = { null }, status = { message = it },
                networkAllowed = { true }, networkPresent = { true },
                placeholder = { file ->
                    if (file.toPath().startsWith(mirror.parentFile.toPath())) {
                        if (restartPrimarySyncDuringMirrorCheck) primaryStillSyncing = true
                        mirrorPlaceholder
                    } else if (primaryStillSyncing) WindowsCloudFiles.Placeholder(false, 3L, 4L)
                    else null
                }
            )

            assertFalse(cleanup())
            assertTrue(file.isFile)
            assertContains(message, "Cloud 1 · 1 without provider confirmation")
            assertContains(message, "Cloud 2 · 1 without provider confirmation")
            val receipt = File(temp, "RiderNotes_Media_Receipts/${reference.sha256}.verified")
            receipt.parentFile.mkdirs()
            receipt.writeText("${published.syncManifest!!.revisionId}\n${reference.sha256}\n${reference.sizeBytes}")

            mirrorPlaceholder = WindowsCloudFiles.Placeholder(inSync = false, fileId = 1L, syncRootId = 2L)
            assertFalse(cleanup())
            assertTrue(file.isFile)
            assertContains(message, "Cloud 2 · 1 still waiting for the provider to finish syncing")
            assertFalse(message.contains("Cloud 1"))

            mirrorPlaceholder = requireNotNull(mirrorPlaceholder).copy(inSync = true)
            val mirrorFiles = listOf(mirror) + File(mirror.parentFile, DesktopDeltaCloudTransport.OBJECT_DIRECTORY)
                .listFiles().orEmpty().filter { it.name.startsWith("${reference.sha256}.") }
            val originalBytes = mirrorFiles.associateWith(File::readBytes)
            originalBytes.forEach { (target, bytes) -> target.writeBytes(ByteArray(bytes.size)) }
            assertFalse(cleanup())
            assertTrue(file.isFile)
            assertContains(message, "Cloud 2 · 1 with missing, unreadable, or different contents")
            originalBytes.forEach { (target, bytes) -> target.writeBytes(bytes) }

            // A rewritten index must not be trusted just because the older head is still visible.
            val mirrorIndex = File(mirror.parentFile, DesktopDeltaCloudTransport.INDEX_FILE)
            val committedIndex = mirrorIndex.readText()
            mirrorIndex.appendText("\n")
            assertFalse(cleanup())
            assertContains(message, "Cloud 2 has an incomplete change index")
            assertTrue(file.isFile)
            mirrorIndex.writeText(committedIndex)

            val journal = File(published.extractedRoot, DesktopDeltaJournal.FILE_NAME)
            val committedEntries = DesktopDeltaJournal.read(journal)
            DesktopDeltaJournal.write(journal, committedEntries.map { entry ->
                if (entry.revision == reference) entry.copy(pendingUpload = true) else entry
            })
            assertFalse(cleanup())
            assertContains(message, "Upload pending changes")
            assertTrue(file.isFile)
            DesktopDeltaJournal.write(journal, committedEntries)

            val sharedNote = published.notes.single().copy(id = "shared", recordedAtEpochMs = System.currentTimeMillis())
            val sharedRevision = reference.copy(entityId = "recording-audio:shared", revisionId = "shared-revision")
            DesktopDeltaJournal.write(journal, committedEntries + DesktopDeltaJournal.Entry(sharedRevision, false))
            assertTrue(cleanup(published.copy(notes = published.notes + sharedNote)))
            assertTrue(file.isFile)
            assertFalse(cleanup(published.copy(notes = published.notes + sharedNote.copy(recordedAtEpochMs = 1L))))
            assertContains(message, "missing or different in the cloud index")
            assertTrue(file.isFile)
            DesktopDeltaJournal.write(journal, committedEntries)

            restartPrimarySyncDuringMirrorCheck = true
            assertFalse(cleanup())
            assertContains(message, "kept after the final safety check")
            assertTrue(file.isFile)
            assertFalse(DesktopMediaStorage.isEvicted(zip, reference))
            restartPrimarySyncDuringMirrorCheck = false
            primaryStillSyncing = false

            DesktopDeviceIdentity.rememberSecondaryBackupPath(File(temp, "AnotherBackup.zip").absolutePath)
            assertFalse(cleanup())
            assertContains(message, "separate folders")
            assertTrue(file.isFile)
            DesktopDeviceIdentity.rememberSecondaryBackupPath(mirror.absolutePath)

            DesktopMediaStorage.togglePin(published, file)
            assertTrue(cleanup())
            assertTrue(file.isFile)
            DesktopMediaStorage.togglePin(published, file)
            assertTrue(cleanup())
            assertFalse(file.exists())

            val reloaded = BackupImporter.import(zip)
            assertEquals("voice", reloaded.notes.single().id)
            assertTrue(DesktopMediaStorage.isCloudOnly(reloaded, reloaded.notes.single().audioFile!!))
            val retained = DesktopDeltaJournal.reconcile(reloaded)
                .single { it.revision.entityId == reference.entityId }
            assertEquals(DeltaOperation.UPSERT, retained.revision.operation)
            assertFalse(retained.pendingUpload)
        } finally {
            if (originalPrimary != null) DesktopDeviceIdentity.rememberBackupPath(originalPrimary)
            DesktopDeviceIdentity.rememberSecondaryBackupPath(originalSecondary)
            DesktopMediaStorage.saveSettings(originalSettings)
            temp.deleteRecursively()
        }
    }
}
