package com.praveen.ridernotes.desktop

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopPendingChangesTest {
    @Test
    fun restartReopensAnUnsyncedNoteWhileTheBackupIsUnavailable() {
        val temp = createTempDirectory("rider-local-recovery-").toFile()
        try {
            val imports = File(temp, "imports")
            val tags = File(temp, "pending-edits")
            val zip = File(temp, "backup.zip").apply { writeText("backup fingerprint") }
            val original = SyncManifestCodec.next(null)
            val base = BackupImporter.reopen(zip, importRoot(imports, "base", original))
            val working = BackupImporter.reopen(zip, importRoot(imports, "working", original))
            val edited = BackupEditor.addTypedMediaNote(
                working, CapturedMedia("Test source", null, "Offline note", null, null),
                "Keep this through restart"
            )
            DesktopPendingChanges(tags, imports).remember(edited, base, 42L)
            assertTrue(zip.renameTo(File(temp, "backup-unavailable.zip")))

            val afterRestart = DesktopPendingChanges(tags, imports)
            val recovered = assertNotNull(afterRestart.recover(zip))
            assertEquals(42L, recovered.changedAt)
            assertEquals(edited.notes.single().id, recovered.working.notes.single().id)
            assertEquals("Keep this through restart", recovered.working.notes.single().typedNote)
            assertEquals(original.revisionId, recovered.working.syncManifest?.revisionId)
            val recoveredBase = assertNotNull(recovered.base)
            assertEquals(base.extractedRoot.canonicalFile, recoveredBase.extractedRoot.canonicalFile)
            assertEquals(original.revisionId, recoveredBase.syncManifest?.revisionId)
            assertTrue(recoveredBase.notes.isEmpty())
            assertEquals(edited.sourceZipLength, recovered.working.sourceZipLength)
            assertTrue(DesktopSyncMonitor.inspect(recovered.working).health in setOf(
                DesktopSyncHealth.OFFLINE_UNVERIFIED, DesktopSyncHealth.DRIVE_UNVERIFIED
            ))
            assertNull(afterRestart.recover(File(temp, "different.zip")))

            afterRestart.clear(zip)
            assertNull(afterRestart.recover(zip))
            assertTrue(edited.extractedRoot.isDirectory)
        } finally {
            DesktopUndoStore.clear()
            temp.deleteRecursively()
        }
    }

    @Test
    fun recoveryRetainsTheOriginalRevisionAndDetectsANewerCloudCopy() {
        val temp = createTempDirectory("rider-pending-conflict-").toFile()
        try {
            val imports = File(temp, "imports")
            val zip = File(temp, "backup.zip").apply { writeText("backup fingerprint") }
            val tags = File(temp, "pending-edits")
            val original = SyncManifestCodec.next(null)
            val working = BackupImporter.reopen(zip, importRoot(imports, "working", original))
            DesktopPendingChanges(tags, imports).remember(working, null, 42L)
            SyncManifestCodec.write(File(working.extractedRoot, SyncManifestCodec.FILE_NAME), SyncManifestCodec.next(original))
            val remote = SyncManifestCodec.next(original)
            SyncManifestCodec.write(File(temp, SyncManifestCodec.SIBLING_FILE_NAME), remote)

            val recovered = assertNotNull(DesktopPendingChanges(tags, imports).recover(zip)).working
            assertEquals(original.revisionId, recovered.syncManifest?.revisionId)
            assertEquals(DesktopSyncHealth.NEW_CLOUD_VERSION, DesktopSyncMonitor.inspect(recovered).health)
            assertFailsWith<IllegalArgumentException> { BackupPublisher.publish(recovered) }
            assertNotNull(DesktopPendingChanges(tags, imports).recover(zip))
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun importRoot(imports: File, name: String, manifest: SyncManifest): File =
        File(imports, name).apply {
            mkdirs()
            File(this, "library.json").writeText("""{"groups":[],"items":[],"placements":[]}""")
            SyncManifestCodec.write(File(this, SyncManifestCodec.FILE_NAME), manifest)
        }
}
