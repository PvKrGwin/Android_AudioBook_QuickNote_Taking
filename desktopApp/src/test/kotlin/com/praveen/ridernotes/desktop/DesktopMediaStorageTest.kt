package com.praveen.ridernotes.desktop

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopMediaStorageTest {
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
            fun cleanup() = DesktopMediaStorage.cleanup(
                published, mayRemove = { true }, activeFile = { null }, status = { message = it },
                networkAllowed = { true }, networkPresent = { true },
                placeholder = { file ->
                    mirrorPlaceholder.takeIf { file.toPath().startsWith(mirror.parentFile.toPath()) }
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
