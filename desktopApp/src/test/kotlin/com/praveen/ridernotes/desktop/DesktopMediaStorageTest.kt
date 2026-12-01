package com.praveen.ridernotes.desktop

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopMediaStorageTest {
    @Test
    fun unverifiedOrPinnedMediaStaysLocalAndEvictionKeepsTheCloudRevision() {
        val temp = createTempDirectory("rider-storage-test-").toFile()
        val zip = File(temp, "RiderNotes_Full_Backup.zip")
        val mediaBytes = ByteArray(150) { (it + 1).toByte() }
        val originalSettings = DesktopMediaStorage.settings()
        val originalSecondary = DesktopDeviceIdentity.secondaryBackupPath()
        val originalPrimary = DesktopDeviceIdentity.lastBackupPath()
        try {
            DesktopDeviceIdentity.rememberSecondaryBackupPath(null)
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
            fun cleanup() = DesktopMediaStorage.cleanup(
                published, mayRemove = { true }, activeFile = { null }, status = {},
                networkAllowed = { true }, networkPresent = { true }
            )

            assertFalse(cleanup())
            assertTrue(file.isFile)
            val receipt = File(temp, "RiderNotes_Media_Receipts/${reference.sha256}.verified")
            receipt.parentFile.mkdirs()
            receipt.writeText("${published.syncManifest!!.revisionId}\n${reference.sha256}\n${reference.sizeBytes}")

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
