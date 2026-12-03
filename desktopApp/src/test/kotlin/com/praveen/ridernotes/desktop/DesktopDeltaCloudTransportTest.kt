package com.praveen.ridernotes.desktop

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopDeltaCloudTransportTest {
    @Test
    fun ordinaryPublishLeavesCheckpointUntouchedAndReloadsDeltaOverlay() {
        val cloud = createTempDirectory("rider-delta-cloud-").toFile()
        val zip = File(cloud, "RiderNotes_Full_Backup.zip")
        ZipOutputStream(zip.outputStream()).use { output ->
            output.entry(
                "library.json",
                """{"version":2,"groups":[{"id":"g1","name":"Old name","parentId":null,"order":0}],"items":[],"placements":[],"colorLegend":{}}"""
            )
            output.entry(
                "recordings/n1.json",
                """{"recordedAtEpochMs":1,"title":"Test","sourceApp":"Standalone"}"""
            )
            output.entry("recordings/n1.m4a", "audio")
        }
        val checkpointHash = sha256(zip)
        val opened = BackupImporter.import(zip)
        val changed = BackupEditor.saveLibrary(
            opened,
            groups = opened.groups.map { it.copy(name = "New name") }
        )

        BackupPublisher.publishDetailed(changed)

        assertEquals(checkpointHash, sha256(zip), "ordinary sync must not rewrite the full ZIP")
        assertTrue(File(cloud, DesktopDeltaCloudTransport.INDEX_FILE).isFile)
        val index = File(cloud, DesktopDeltaCloudTransport.INDEX_FILE)
        assertEquals(sha256(index), BackupPublisher.remoteManifestFor(zip)?.deltaIndexSha256)
        assertTrue(
            File(cloud, DesktopDeltaCloudTransport.OBJECT_DIRECTORY)
                .listFiles().orEmpty().isEmpty(),
            "the initial index must reuse identical files already in the checkpoint"
        )
        val reloaded = BackupImporter.import(zip)
        assertEquals("New name", reloaded.groups.single().name)
        assertTrue(reloaded.notes.single().audioFile?.isFile == true)
        val metadataOnlyChange = BackupEditor.saveLibrary(
            reloaded,
            groups = reloaded.groups.map { it.copy(name = "Newest name") }
        )
        BackupPublisher.publishDetailed(metadataOnlyChange)
        assertTrue(
            File(cloud, DesktopDeltaCloudTransport.OBJECT_DIRECTORY)
                .listFiles().orEmpty().isEmpty(),
            "a metadata-only edit must not duplicate baseline recordings"
        )
    }

    @Test
    fun publishingRepairsMissingPreviouslySyncedRecording() {
        val cloud = createTempDirectory("rider-missing-recording-").toFile()
        val zip = File(cloud, "RiderNotes_Full_Backup.zip")
        ZipOutputStream(zip.outputStream()).use { output ->
            output.entry("library.json", """{"version":2,"groups":[],"items":[],"placements":[],"colorLegend":{}}""")
            output.entry("recordings/n1.json", """{"recordedAtEpochMs":1,"title":"Test","sourceApp":"Standalone"}""")
            output.entry("recordings/n1.wav", "checkpoint audio")
        }
        val snapshot = BackupImporter.import(zip)
        val audio = File(snapshot.extractedRoot, "recordings/n1.wav")
        audio.writeText("new PC recording bytes")
        val published = BackupPublisher.publishDetailed(snapshot).snapshot
        val objectFile = File(cloud, "${DesktopDeltaCloudTransport.OBJECT_DIRECTORY}/${sha256(audio)}.wav")
        assertTrue(objectFile.delete())
        assertTrue(DesktopDeltaJournal.reconcile(published).none { it.pendingUpload })

        BackupPublisher.publishDetailed(published)

        assertEquals("new PC recording bytes", objectFile.readText())
        assertEquals(
            sha256(File(cloud, DesktopDeltaCloudTransport.INDEX_FILE)),
            BackupPublisher.remoteManifestFor(zip)?.deltaIndexSha256
        )
    }

    @Test
    fun resendingPublishedRecordingRepairsBothFoldersWithoutCreatingARevision() {
        val root = createTempDirectory("rider-resend-recording-").toFile()
        val primary = File(root, "primary").apply { mkdirs() }
        val secondary = File(root, "secondary").apply { mkdirs() }
        val zip = File(primary, "RiderNotes_Full_Backup.zip")
        val secondaryZip = File(secondary, zip.name)
        ZipOutputStream(zip.outputStream()).use { output ->
            output.entry("library.json", """{"version":2,"groups":[],"items":[],"placements":[],"colorLegend":{}}""")
            output.entry("recordings/n1.json", """{"recordedAtEpochMs":1,"title":"Test","sourceApp":"Standalone"}""")
            output.entry("recordings/n1.wav", "checkpoint audio")
        }
        val snapshot = BackupImporter.import(zip)
        val audio = File(snapshot.extractedRoot, "recordings/n1.wav").apply {
            writeText("new PC recording bytes")
        }
        val entries = DesktopDeltaJournal.reconcile(snapshot)
        DesktopDeltaCloudTransport.publish(snapshot, entries, SyncManifestCodec.next(snapshot.syncManifest), secondaryZip)
        val indexBefore = listOf(primary, secondary).map {
            sha256(File(it, DesktopDeltaCloudTransport.INDEX_FILE))
        }
        val revisionsBefore = listOf(zip, secondaryZip).map(BackupPublisher::remoteManifestFor)
        val objectName = "${sha256(audio)}.wav"
        val primaryObject = File(primary, "${DesktopDeltaCloudTransport.OBJECT_DIRECTORY}/$objectName")
        val secondaryObject = File(secondary, "${DesktopDeltaCloudTransport.OBJECT_DIRECTORY}/$objectName")
        assertTrue(primaryObject.delete())
        assertTrue(secondaryObject.delete())
        val wrongLocalRoot = File(root, "wrong-local-copy").apply { mkdirs() }
        File(wrongLocalRoot, "recordings/n1.wav").apply {
            parentFile.mkdirs()
            writeText("wrong PC recording")
        }
        assertFailsWith<IllegalStateException> {
            DesktopDeltaCloudTransport.resendPublishedRecording(
                zip, secondaryZip, audio.name, sequenceOf(wrongLocalRoot)
            )
        }
        assertFalse(primaryObject.exists())
        assertFalse(secondaryObject.exists())

        val result = DesktopDeltaCloudTransport.resendPublishedRecording(
            zip, secondaryZip, audio.name, sequenceOf(wrongLocalRoot, snapshot.extractedRoot)
        )

        assertTrue(result.contains("both cloud folders"), result)
        assertEquals(sha256(audio), sha256(primaryObject))
        assertEquals(sha256(audio), sha256(secondaryObject))
        assertEquals(revisionsBefore, listOf(zip, secondaryZip).map(BackupPublisher::remoteManifestFor))
        assertEquals(indexBefore, listOf(primary, secondary).map {
            sha256(File(it, DesktopDeltaCloudTransport.INDEX_FILE))
        })
    }

    @Test
    fun secondaryFailureIsReportedWhilePrimaryStoreRemainsAvailable() {
        val root = createTempDirectory("rider-partial-cloud-").toFile()
        val primary = File(root, "primary").apply { mkdirs() }
        val zip = File(primary, "RiderNotes_Full_Backup.zip")
        ZipOutputStream(zip.outputStream()).use { output ->
            output.entry(
                "library.json",
                """{"version":2,"groups":[],"items":[],"placements":[],"colorLegend":{}}"""
            )
        }
        val snapshot = BackupImporter.import(zip)
        val entries = DesktopDeltaJournal.reconcile(snapshot)
        val manifest = SyncManifestCodec.next(snapshot.syncManifest)
        val blockedParent = File(root, "not-a-folder").apply { writeText("blocked") }
        val impossibleSecondary = File(blockedParent, "RiderNotes_Full_Backup.zip")

        val result = DesktopDeltaCloudTransport.publish(
            snapshot = snapshot,
            entries = entries,
            manifest = manifest,
            secondaryZip = impossibleSecondary
        )

        assertTrue(File(primary, DesktopDeltaCloudTransport.INDEX_FILE).isFile)
        assertFalse(result.secondaryMirrored)
        assertNotNull(result.secondaryError)
        assertTrue(result.secondaryError!!.isNotBlank())
    }

    @Test
    fun staleSecondaryIsRebuiltFromAuthoritativePrimary() {
        val root = createTempDirectory("rider-stale-secondary-").toFile()
        val primary = File(root, "primary").apply { mkdirs() }
        val secondary = File(root, "secondary").apply { mkdirs() }
        val primaryZip = File(primary, "RiderNotes_Full_Backup.zip")
        ZipOutputStream(primaryZip.outputStream()).use { output ->
            output.entry(
                "library.json",
                """{"version":2,"groups":[],"items":[],"placements":[],"colorLegend":{}}"""
            )
            output.entry("recordings/n1.m4a", "authoritative-audio")
        }
        val secondaryZip = File(secondary, "RiderNotes_Full_Backup.zip")
        ZipOutputStream(secondaryZip.outputStream()).use { output ->
            output.entry("library.json", """{"version":2,"groups":[],"items":[],"placements":[],"colorLegend":{}}""")
            output.entry("recordings/n1.m4a", "stale-audio")
        }
        DesktopDeltaJournal.write(File(secondary, DesktopDeltaCloudTransport.INDEX_FILE), emptyList())
        SyncManifestCodec.write(
            File(secondary, SyncManifestCodec.SIBLING_FILE_NAME),
            SyncManifest(
                revisionId = "unrelated-cloud-2-revision",
                parentRevisionId = null,
                modifiedAtEpochMs = 1L,
                deviceId = "old-device",
                deviceName = "Old device",
                deviceType = "WINDOWS_PC"
            )
        )
        val snapshot = BackupImporter.import(primaryZip)
        val entries = DesktopDeltaJournal.reconcile(snapshot)
        val manifest = SyncManifestCodec.next(snapshot.syncManifest)

        val result = DesktopDeltaCloudTransport.publish(
            snapshot = snapshot,
            entries = entries,
            manifest = manifest,
            secondaryZip = secondaryZip
        )

        assertTrue(result.secondaryMirrored)
        assertTrue(result.secondaryRepaired)
        assertEquals(sha256(primaryZip), sha256(secondaryZip))
        assertEquals(
            manifest.revisionId,
            SyncManifestCodec.read(File(secondary, SyncManifestCodec.SIBLING_FILE_NAME))?.revisionId
        )
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes())
        .joinToString("") { "%02x".format(it) }

    private fun ZipOutputStream.entry(path: String, content: String) {
        putNextEntry(ZipEntry(path))
        write(content.toByteArray())
        closeEntry()
    }
}
