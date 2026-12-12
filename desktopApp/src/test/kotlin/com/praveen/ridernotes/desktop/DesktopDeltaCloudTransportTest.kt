package com.praveen.ridernotes.desktop

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopDeltaCloudTransportTest {
    @Test
    fun firstDeletionFromLegacyCheckpointKeepsDeletedMediaOutOfTheSyncedView() {
        val cloud = createTempDirectory("rider-legacy-deletion-").toFile()
        val zip = File(cloud, "RiderNotes_Full_Backup.zip")
        try {
            ZipOutputStream(zip.outputStream()).use { output ->
                output.entry(
                    "library.json",
                    """{"groups":[{"id":"g","name":"Documents","order":0}],
                        "items":[{"id":"pdf","type":"ATTACHMENT","target":"assets/document.pdf"}],
                        "placements":[{"id":"p","groupId":"g","itemId":"pdf","order":0}]}"""
                )
                output.entry("assets/document.pdf", "PDF bytes")
                output.entry("recordings/n.json", """{"recordedAtEpochMs":1,"title":"Recording"}""")
                output.entry("recordings/n.wav", "Audio bytes")
            }
            val checkpointHash = sha256(zip)
            val initial = BackupImporter.import(zip)
            assertFalse(File(initial.extractedRoot, DesktopDeltaJournal.FILE_NAME).exists())
            val withoutNote = BackupEditor.deleteNotes(initial, setOf("n"))
            val deleted = BackupEditor.deleteGroup(withoutNote, "g")
            val entries = DesktopDeltaJournal.reconcile(deleted)
            DesktopDeltaCloudTransport.publish(deleted, entries, SyncManifestCodec.next(deleted.syncManifest), null)

            assertEquals(checkpointHash, sha256(zip))
            val reloaded = BackupImporter.import(zip)
            assertTrue(reloaded.notes.isEmpty())
            assertTrue(reloaded.groups.isEmpty())
            assertTrue(reloaded.items.isEmpty())
            assertTrue(reloaded.placements.isEmpty())
            assertFalse(File(reloaded.extractedRoot, "recordings/n.wav").exists())
            assertFalse(File(reloaded.libraryRoot, "assets/document.pdf").exists())
        } finally {
            DesktopUndoStore.clear()
            cloud.deleteRecursively()
        }
    }

    @Test
    fun removingANoteFromNotesKeepsItsCloudRecordingUntilTheLastTopicsPlacementIsGone() {
        val cloud = createTempDirectory("rider-shared-recording-deletion-").toFile()
        val zip = File(cloud, "primary/RiderNotes_Full_Backup.zip").apply { parentFile.mkdirs() }
        val mirror = File(cloud, "secondary/${zip.name}")
        val previousSettings = DesktopMediaStorage.settings()
        val previousSecondary = DesktopDeviceIdentity.secondaryBackupPath()
        try {
            DesktopDeviceIdentity.rememberSecondaryBackupPath(mirror.absolutePath)
            DesktopMediaStorage.saveSettings(previousSettings.copy(enabled = true, days = 7))
            ZipOutputStream(zip.outputStream()).use { output ->
                output.entry(
                    "library.json",
                    """{"groups":[{"id":"a","name":"Original"},{"id":"b","name":"Copy"}],
                        "items":[{"id":"r","type":"RECORDING","target":"note.wav"}],
                        "placements":[{"id":"source","groupId":"a","itemId":"r"},
                                      {"id":"copied","groupId":"b","itemId":"r"}]}"""
                )
                output.entry("recordings/note.json", """{"recordedAtEpochMs":1,"title":"Notes recording"}""")
                output.entry("recordings/note.wav", "Audio bytes")
                output.entry("recordings/note.txt", "Transcript")
            }
            fun publish(snapshot: BackupSnapshot) {
                val entries = DesktopDeltaJournal.reconcile(snapshot)
                assertTrue(DesktopDeltaCloudTransport.publish(
                    snapshot, entries, SyncManifestCodec.next(snapshot.syncManifest), mirror
                ).secondaryMirrored)
            }
            publish(BackupImporter.import(zip))

            val initial = BackupImporter.import(zip)
            val audio = requireNotNull(initial.notes.single().audioFile)
            assertTrue(DesktopMediaStorage.cleanup(
                initial, mayRemove = { true }, activeFile = { null }, status = {},
                networkAllowed = { true }, networkPresent = { true },
                placeholder = { WindowsCloudFiles.Placeholder(inSync = true, fileId = 1L, syncRootId = 2L) }
            ))
            assertTrue(DesktopMediaStorage.isCloudOnly(initial, audio))
            val removed = BackupEditor.deleteNotes(initial, setOf("note"))
            val retained = BackupEditor.removePlacement(removed, "source")
            assertTrue(retained.notes.single().topicOnly)
            assertTrue(DesktopMediaStorage.isCloudOnly(retained, audio))
            assertEquals("copied", retained.placements.single().id)
            publish(retained)

            val mirrored = BackupImporter.import(mirror)
            assertTrue(mirrored.notes.single().topicOnly)
            assertEquals("Audio bytes", requireNotNull(mirrored.notes.single().audioFile).readText())
            assertEquals("Transcript", File(mirrored.extractedRoot, "recordings/note.txt").readText())

            val updated = BackupImporter.import(zip)
            publish(BackupEditor.removePlacement(updated, "copied"))
            listOf(zip, mirror).forEach { source ->
                val reloaded = BackupImporter.import(source)
                assertTrue(reloaded.notes.isEmpty())
                assertFalse(File(reloaded.extractedRoot, "recordings/note.wav").exists())
                assertFalse(File(reloaded.extractedRoot, "recordings/note.txt").exists())
            }
        } finally {
            DesktopDeviceIdentity.rememberSecondaryBackupPath(previousSecondary)
            DesktopMediaStorage.saveSettings(previousSettings)
            DesktopUndoStore.clear()
            cloud.deleteRecursively()
        }
    }

    @Test
    fun keepingAnOfflineFolderCopyRecoversItsEvictedAttachmentAfterTheCloudDeletesTheSource() {
        val cloud = createTempDirectory("rider-offline-copy-merge-").toFile()
        val zip = File(cloud, "RiderNotes_Full_Backup.zip")
        val previousSettings = DesktopMediaStorage.settings()
        val previousSecondary = DesktopDeviceIdentity.secondaryBackupPath()
        val relative = "assets/offline-copy.pdf"
        val library = """{"groups":[{"id":"source","name":"Original"},{"id":"dest","name":"Destination"}],
            "items":[{"id":"pdf","type":"ATTACHMENT","target":"$relative","createdAt":1}],
            "placements":[{"id":"original","groupId":"source","itemId":"pdf"}]}"""
        try {
            DesktopDeviceIdentity.rememberSecondaryBackupPath(null)
            DesktopMediaStorage.saveSettings(previousSettings.copy(enabled = true, days = 7))
            ZipOutputStream(zip.outputStream()).use { output ->
                output.entry("library.json", library)
                output.entry(relative, "Unmodified shared PDF bytes")
            }
            fun publish(snapshot: BackupSnapshot) = DesktopDeltaCloudTransport.publish(
                snapshot, DesktopDeltaJournal.reconcile(snapshot), SyncManifestCodec.next(snapshot.syncManifest), null
            )
            publish(BackupImporter.import(zip))
            val base = BackupImporter.import(zip)
            val local = BackupImporter.import(zip)
            val pdf = File(local.libraryRoot, relative)
            assertTrue(DesktopMediaStorage.cleanup(
                local, mayRemove = { true }, activeFile = { null }, status = {},
                networkAllowed = { true }, networkPresent = { true },
                placeholder = { WindowsCloudFiles.Placeholder(inSync = true, fileId = 1L, syncRootId = 2L) }
            ))
            assertTrue(DesktopMediaStorage.isCloudOnly(local, pdf))
            val localCopy = BackupEditor.transferGroup(local, "source", "dest", TopicFolderTransferMode.COPY).first
            val peer = BackupImporter.import(zip)
            publish(BackupEditor.deleteGroup(peer, "source"))
            val remote = BackupImporter.import(zip)
            assertFalse(File(remote.libraryRoot, relative).exists())

            val merged = BackupMerger.keepBoth(base, localCopy, remote)
            assertEquals("Unmodified shared PDF bytes", File(merged.libraryRoot, relative).readText())
            assertTrue(merged.placements.any { it.id != "original" && it.itemId == "pdf" })
            assertFalse(pdf.exists())
            assertEquals(DeltaOperation.UPSERT, DesktopDeltaJournal.reconcile(merged)
                .single { it.revision.entityId == "attachment:pdf" }.revision.operation)

            ZipOutputStream(zip.outputStream()).use { output -> output.entry("library.json", library) }
            val unavailable = BackupImporter.import(zip)
            val failure = assertFailsWith<IllegalStateException> { BackupMerger.keepBoth(base, localCopy, unavailable) }
            assertTrue(failure.message.orEmpty().contains("Could not recover offline-copy.pdf"))
            assertTrue(DesktopMediaStorage.isCloudOnly(localCopy, pdf))
        } finally {
            DesktopDeviceIdentity.rememberSecondaryBackupPath(previousSecondary)
            DesktopMediaStorage.saveSettings(previousSettings)
            DesktopUndoStore.clear()
            cloud.deleteRecursively()
        }
    }

    @Test
    fun deletingAnImportedAttachmentAliasKeepsItsSharedFileInTheSyncedView() {
        val cloud = createTempDirectory("rider-shared-attachment-deletion-").toFile()
        val zip = File(cloud, "RiderNotes_Full_Backup.zip")
        try {
            ZipOutputStream(zip.outputStream()).use { output ->
                output.entry(
                    "library.json",
                    """{"groups":[{"id":"g","name":"Documents","order":0}],
                        "items":[{"id":"a","type":"ATTACHMENT","target":"assets/document.pdf"},
                                 {"id":"z","type":"ATTACHMENT","target":"assets/document.pdf"}],
                        "placements":[{"id":"keep","groupId":"g","itemId":"a","order":0},
                                      {"id":"remove","groupId":"g","itemId":"z","order":1}]}"""
                )
                output.entry("assets/document.pdf", "PDF bytes")
            }
            val initial = BackupImporter.import(zip)
            val retained = BackupEditor.removePlacement(initial, "remove")
            assertTrue(File(retained.libraryRoot, "assets/document.pdf").isFile)
            val entries = DesktopDeltaJournal.reconcile(retained)
            assertEquals(DeltaOperation.UPSERT, entries.single { it.revision.entityId == "attachment:a" }.revision.operation)
            assertEquals(DeltaOperation.DELETE, entries.single { it.revision.entityId == "attachment:z" }.revision.operation)
            DesktopDeltaCloudTransport.publish(retained, entries, SyncManifestCodec.next(retained.syncManifest), null)

            val reloaded = BackupImporter.import(zip)
            assertEquals("keep", reloaded.placements.single().id)
            assertEquals("PDF bytes", File(reloaded.libraryRoot, "assets/document.pdf").readText())
        } finally {
            DesktopUndoStore.clear()
            cloud.deleteRecursively()
        }
    }

    @Test
    fun deletingLastTopicsPlacementRemovesEvictedMediaFromBothCurrentCloudViews() {
        val cloud = createTempDirectory("rider-cloud-only-topic-deletion-").toFile()
        val zip = File(cloud, "primary/RiderNotes_Full_Backup.zip").apply { parentFile.mkdirs() }
        val mirror = File(cloud, "secondary/${zip.name}")
        val previousSettings = DesktopMediaStorage.settings()
        val previousSecondary = DesktopDeviceIdentity.secondaryBackupPath()
        try {
            DesktopDeviceIdentity.rememberSecondaryBackupPath(mirror.absolutePath)
            DesktopMediaStorage.saveSettings(previousSettings.copy(enabled = true, days = 7))
            ZipOutputStream(zip.outputStream()).use { output ->
                output.entry(
                    "library.json",
                    """{"groups":[{"id":"a","name":"One","order":0},{"id":"b","name":"Two","order":1}],
                        "items":[{"id":"r","type":"RECORDING","target":"topic.wav","createdAt":1},
                                 {"id":"n","type":"RECORDING","target":"note.wav","createdAt":1},
                                 {"id":"pdf","type":"ATTACHMENT","target":"assets/document.pdf","createdAt":1}],
                        "placements":[{"id":"r1","groupId":"a","itemId":"r","order":0},
                                      {"id":"r2","groupId":"b","itemId":"r","order":0},
                                      {"id":"n1","groupId":"a","itemId":"n","order":1},
                                      {"id":"p1","groupId":"a","itemId":"pdf","order":2},
                                      {"id":"p2","groupId":"b","itemId":"pdf","order":1}]}"""
                )
                output.entry("assets/document.pdf", "PDF bytes")
                output.entry(
                    "recordings/topic.json",
                    """{"recordedAtEpochMs":1,"title":"Topic audio","topicOnly":true}"""
                )
                output.entry("recordings/topic.wav", "Topic audio bytes")
                output.entry("recordings/topic.txt", "Topic transcript")
                output.entry("recordings/note.json", """{"recordedAtEpochMs":1,"title":"Notes original"}""")
                output.entry("recordings/note.wav", "Notes audio bytes")
            }
            val initial = BackupImporter.import(zip)
            val base = SyncManifestCodec.next(initial.syncManifest)
            val baseline = DesktopDeltaJournal.reconcile(initial)
            assertTrue(DesktopDeltaCloudTransport.publish(initial, baseline, base, mirror).secondaryMirrored)

            val published = BackupImporter.import(zip)
            val pdf = File(published.libraryRoot, "assets/document.pdf")
            val topicAudio = requireNotNull(published.notes.single { it.topicOnly }.audioFile)
            val originalAudio = requireNotNull(published.notes.single { !it.topicOnly }.audioFile)
            assertTrue(DesktopMediaStorage.cleanup(
                published, mayRemove = { true }, activeFile = { originalAudio }, status = {},
                networkAllowed = { true }, networkPresent = { true },
                placeholder = { WindowsCloudFiles.Placeholder(inSync = true, fileId = 1L, syncRootId = 2L) }
            ))
            assertTrue(DesktopMediaStorage.isCloudOnly(published, pdf))
            assertTrue(DesktopMediaStorage.isCloudOnly(published, topicAudio))

            val shared = BackupEditor.removePlacements(published, setOf("r1", "p1"))
            assertEquals(setOf("r2", "n1", "p2"), shared.placements.map { it.id }.toSet())
            assertTrue(DesktopMediaStorage.isCloudOnly(shared, pdf))
            assertTrue(DesktopMediaStorage.isCloudOnly(shared, topicAudio))
            val deleted = BackupEditor.removePlacements(shared, setOf("r2", "n1", "p2"))
            val entries = DesktopDeltaJournal.reconcile(deleted)
            val tombstones = entries.filter { it.revision.operation == DeltaOperation.DELETE }
                .map { it.revision.entityId }
            assertTrue(tombstones.containsAll(listOf(
                "recording-audio:topic", "recording-metadata:topic", "transcript:topic", "attachment:pdf"
            )))
            assertTrue(DesktopDeltaCloudTransport.publish(
                deleted, entries, SyncManifestCodec.next(deleted.syncManifest), mirror
            ).secondaryMirrored)

            listOf(zip, mirror).forEach { source ->
                val reloaded = BackupImporter.import(source)
                assertEquals("note", reloaded.notes.single().id)
                assertTrue(requireNotNull(reloaded.notes.single().audioFile).isFile)
                assertTrue(reloaded.items.isEmpty())
                assertFalse(File(reloaded.libraryRoot, "assets/document.pdf").exists())
                assertFalse(File(reloaded.extractedRoot, "recordings/topic.wav").exists())
            }
        } finally {
            DesktopUndoStore.clear()
            DesktopMediaStorage.saveSettings(previousSettings)
            DesktopDeviceIdentity.rememberSecondaryBackupPath(previousSecondary)
            cloud.deleteRecursively()
        }
    }

    @Test
    fun movingAndCopyingNestedFoldersKeepCloudOnlyAttachmentsThroughSync() {
        val cloud = createTempDirectory("rider-topic-folder-transfer-").toFile()
        val zip = File(cloud, "RiderNotes_Full_Backup.zip")
        val previousSettings = DesktopMediaStorage.settings()
        val previousSecondary = DesktopDeviceIdentity.secondaryBackupPath()
        val extractedCopies = mutableListOf<File>()
        try {
            DesktopDeviceIdentity.rememberSecondaryBackupPath(null)
            DesktopMediaStorage.saveSettings(previousSettings.copy(enabled = true, days = 7))
            ZipOutputStream(zip.outputStream()).use { output ->
                output.entry(
                    "library.json",
                    """{"groups":[{"id":"a","name":"Source","order":0},
                                   {"id":"child","name":"Child","parentId":"a","order":0},
                                   {"id":"b","name":"Destination","order":1},
                                   {"id":"archive","name":"Archive","parentId":"b","order":0}],
                        "items":[{"id":"pdf","type":"ATTACHMENT","target":"assets/document.pdf","createdAt":1},
                                 {"id":"link","type":"LINK","title":"Example","target":"https://example.com"}],
                        "placements":[{"id":"pdf-point","groupId":"child","itemId":"pdf","order":0,"important":true,"color":"GREEN"},
                                      {"id":"link-point","groupId":"child","itemId":"link","order":1}]}"""
                )
                output.entry("assets/document.pdf", "PDF bytes")
            }
            val initial = BackupImporter.import(zip).also { extractedCopies += it.extractedRoot }
            val baseline = DesktopDeltaJournal.reconcile(initial)
            DesktopDeltaCloudTransport.publish(initial, baseline, SyncManifestCodec.next(initial.syncManifest), null)
            val published = BackupImporter.import(zip).also { extractedCopies += it.extractedRoot }
            val pdf = File(published.libraryRoot, "assets/document.pdf")
            assertTrue(DesktopMediaStorage.cleanup(
                published, mayRemove = { true }, activeFile = { null }, status = {},
                networkAllowed = { true }, networkPresent = { true },
                placeholder = { WindowsCloudFiles.Placeholder(inSync = true, fileId = 1L, syncRootId = 2L) }
            ))
            assertTrue(DesktopMediaStorage.isCloudOnly(published, pdf))

            val (moved, movedId) = BackupEditor.transferGroup(published, "a", "archive", TopicFolderTransferMode.MOVE)
            assertEquals("a", movedId)
            assertEquals("archive", moved.groups.single { it.id == "a" }.parentId)
            assertEquals(published.placements, moved.placements)
            assertTrue(DesktopChangeSummaryBuilder.build(published, moved).topics.single().startsWith(
                "Folder moved: Topics / Source → Topics / Destination / Archive / Source"
            ))

            val (copied, copiedId) = BackupEditor.transferGroup(moved, "a", "b", TopicFolderTransferMode.COPY)
            val copiedGroup = copied.groups.single { it.id == copiedId }
            val copiedChild = copied.groups.single { it.parentId == copiedGroup.id }
            assertEquals("b", copiedGroup.parentId)
            assertEquals("Child", copiedChild.name)
            val copiedPlacements = copied.placements.filter { it.groupId == copiedChild.id }.sortedBy { it.order }
            assertEquals(listOf("GREEN", "WHITE"), copiedPlacements.map { it.color })
            assertTrue(copiedPlacements.first().important)
            assertTrue(copiedPlacements.none { point -> point.id in published.placements.map { it.id } })
            assertEquals("pdf", copiedPlacements[0].itemId)
            assertTrue(copiedPlacements[1].itemId != "link")
            assertEquals("https://example.com", copied.items.single { it.id == copiedPlacements[1].itemId }.target)
            assertTrue(DesktopMediaStorage.isCloudOnly(copied, pdf))

            val retained = BackupEditor.deleteGroup(copied, "a")
            assertTrue(DesktopMediaStorage.isCloudOnly(retained, pdf))
            val entries = DesktopDeltaJournal.reconcile(retained)
            val originalMedia = baseline.single { it.revision.entityId == "attachment:pdf" }.revision
            assertEquals(originalMedia, entries.single { it.revision.entityId == "attachment:pdf" }.revision)
            DesktopDeltaCloudTransport.publish(retained, entries, SyncManifestCodec.next(retained.syncManifest), null)
            val synced = BackupImporter.import(zip).also { extractedCopies += it.extractedRoot }
            assertEquals(copiedPlacements.toSet(), synced.placements.toSet())
            assertEquals("Topics / Destination / Archive / Source", synced.groups.single { it.id == copiedId }.copiedFromPath)
            assertTrue(DesktopChangeSummaryBuilder.build(published, synced).topics.first().startsWith(
                "Folder copied: Topics / Destination / Archive / Source → Topics / Destination / Source"
            ))
            assertTrue(DesktopMediaStorage.isCloudOnly(synced, File(synced.libraryRoot, "assets/document.pdf")))
        } finally {
            DesktopUndoStore.clear()
            DesktopMediaStorage.saveSettings(previousSettings)
            DesktopDeviceIdentity.rememberSecondaryBackupPath(previousSecondary)
            extractedCopies.forEach { it.deleteRecursively() }
            cloud.deleteRecursively()
        }
    }

    @Test
    fun reconcilingAndroidCopiedFolderJsonRetainsItsUnchangedRevision() {
        val directory = createTempDirectory("rider-android-folder-revision-").toFile()
        try {
            val payload = """{"order": 0, "name": "Copied", "copiedFromPath": "Topics / Original", "id": "copy"}"""
            val revision = DeltaEntityRevision(
                entityId = "topic-group:copy",
                kind = DeltaEntityKind.TOPIC_GROUP,
                revisionId = "phone-folder-revision",
                parentRevisionId = null,
                modifiedAtEpochMs = 1L,
                deviceId = "phone",
                deviceName = "Phone",
                deviceType = "ANDROID",
                operation = DeltaOperation.UPSERT,
                sizeBytes = payload.toByteArray(Charsets.UTF_8).size.toLong(),
                sha256 = DeltaContentHash.sha256(payload),
                payloadJson = payload
            )
            val original = DesktopDeltaJournal.Entry(revision, pendingUpload = false)
            DesktopDeltaJournal.write(File(directory, DesktopDeltaJournal.FILE_NAME), listOf(original))
            val group = DesktopTopicGroup("copy", "Copied", null, 0, "Topics / Original")
            val snapshot = BackupSnapshot(
                sourceZip = File(directory, "saved.zip"),
                extractedRoot = directory,
                libraryRoot = directory,
                notes = emptyList(),
                groups = listOf(group),
                items = emptyList(),
                placements = emptyList(),
                colorLegend = emptyMap(),
                syncManifest = null,
                sourceZipLastModified = 0L,
                sourceZipLength = 0L
            )
            assertEquals(original, DesktopDeltaJournal.reconcile(snapshot).single())

            val renamed = snapshot.copy(groups = listOf(group.copy(name = "Renamed")))
            val changed = DesktopDeltaJournal.reconcile(renamed).single()
            assertTrue(changed.pendingUpload)
            assertEquals(revision.revisionId, changed.revision.parentRevisionId)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun publishingAYouTubeNoteEditRetainsEveryUnchangedAndroidTopicRevision() {
        val cloud = createTempDirectory("rider-pc-note-only-").toFile()
        val extractedCopies = mutableListOf<File>()
        try {
            val payloads = mapOf(
                "topic-group:g" to """{"id":"g","name":"Reading","parentId":null,"order":0}""",
                "topic-item:i" to """{"id":"i", "type":"LINK", "title":"Book", "text":null,
                    "target":"https://example.com/book", "createdAt":1, "additionalNotes":null, "richText":null}""",
                "topic-placement:p" to """{"id":"p", "groupId":"g", "itemId":"i", "order":0,
                    "important":true, "color":"YELLOW"}""",
                "topic-legend:YELLOW" to """{"color":"YELLOW", "meaning":"Read next"}"""
            )
            val zip = File(cloud, "RiderNotes_Full_Backup.zip")
            ZipOutputStream(zip.outputStream()).use { output ->
                output.entry(
                    "library.json",
                    """{"groups":[${payloads.getValue("topic-group:g")}],
                        "items":[${payloads.getValue("topic-item:i")}],
                        "placements":[${payloads.getValue("topic-placement:p")}],
                        "colorLegend":{"YELLOW":"Read next"}}"""
                )
                output.entry("recordings/n1.json", """{"recordedAtEpochMs":1,"title":"Clip","sourceApp":"YouTube"}""")
            }
            val opened = BackupImporter.import(zip).also { extractedCopies += it.extractedRoot }
            val baseline = DesktopDeltaJournal.reconcile(opened).map { entry ->
                val revision = entry.revision
                val payload = payloads[revision.entityId]
                if (payload == null) entry.copy(pendingUpload = false) else DesktopDeltaJournal.Entry(
                    revision.copy(
                        revisionId = "android-${revision.entityId}",
                        deviceType = "ANDROID",
                        sizeBytes = payload.toByteArray(Charsets.UTF_8).size.toLong(),
                        sha256 = DeltaContentHash.sha256(payload),
                        payloadJson = payload
                    ),
                    pendingUpload = false
                )
            }
            val originalTopics = baseline.filter { it.revision.entityId in payloads }
            assertEquals(4, originalTopics.size)
            DesktopDeltaJournal.write(File(opened.extractedRoot, DesktopDeltaJournal.FILE_NAME), baseline)

            val updated = BackupEditor.applyYouTubeLinkToMatchingNotes(
                opened, CapturedMedia("YouTube", null, "Clip", null, null), "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
            )
            val entries = DesktopDeltaJournal.reconcile(updated)
            assertEquals(listOf("recording-metadata:n1"), entries.filter { it.pendingUpload }.map { it.revision.entityId })
            DesktopDeltaCloudTransport.publish(
                updated, entries, SyncManifestCodec.next(updated.syncManifest), null, providerInSync = { true }
            )
            val published = DesktopDeltaJournal.read(File(cloud, DesktopDeltaCloudTransport.INDEX_FILE))
            assertEquals(originalTopics, published.filter { it.revision.entityId in payloads })

            val reopened = BackupImporter.import(zip).also { extractedCopies += it.extractedRoot }
            val editedTopic = BackupEditor.updateAdditionalNotes(reopened, "i", "A real point edit")
            val changed = DesktopDeltaJournal.reconcile(editedTopic).single { it.pendingUpload }.revision
            assertEquals("topic-item:i", changed.entityId)
            assertEquals("android-topic-item:i", changed.parentRevisionId)
        } finally {
            DesktopUndoStore.clear()
            extractedCopies.forEach { it.deleteRecursively() }
            cloud.deleteRecursively()
        }
    }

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
    fun publishedPcRecordingRemainsPlayableWhenTheEarlierTypedNoteMarkerIsMissing() {
        val cloud = createTempDirectory("rider-pc-audio-after-text-").toFile()
        val zip = emptyCheckpoint(cloud)
        val media = CapturedMedia("Standalone", null, "Sync regression", null, null)
        val typed = BackupEditor.addTypedMediaNote(BackupImporter.import(zip), media, "Earlier text note")
        val typedNote = typed.notes.single()
        val published = BackupPublisher.publishDetailed(typed).snapshot
        val marker = cloudObject(cloud, requireNotNull(typedNote.audioFile))
        assertTrue(marker.isFile)
        val audio = microphoneRecording(cloud)
        val recorded = BackupEditor.addRecordedMediaNote(published, media, audio, "New recording")
        val recordedMedia = requireNotNull(recorded.notes.single { !it.textOnly }.audioFile)
        val synced = BackupPublisher.publishDetailed(recorded).snapshot
        val publishedAudio = cloudObject(cloud, recordedMedia)
        publishedAudio.writeBytes(ByteArray(audio.length().toInt()))
        assertEquals(audio.length(), publishedAudio.length())

        BackupPublisher.publishDetailed(synced)
        assertEquals(sha256(audio), sha256(publishedAudio))
        assertTrue(marker.delete())

        val restored = BackupImporter.import(zip)
        val textNote = restored.notes.single { it.textOnly }
        assertEquals("Earlier text note", textNote.typedNote)
        val restoredMarker = requireNotNull(textNote.audioFile)
        assertTrue(restoredMarker.isFile)
        assertEquals(0L, restoredMarker.length())
        assertEquals(sha256(audio), sha256(requireNotNull(restored.notes.single { !it.textOnly }.audioFile)))
    }

    @Test
    fun anExistingMirrorReportsFailureWhenBothFoldersLackTheRecording() {
        val root = createTempDirectory("rider-incomplete-recording-mirror-").toFile()
        val primary = File(root, "primary").apply { mkdirs() }
        val secondary = File(root, "secondary").apply { mkdirs() }
        val zip = emptyCheckpoint(primary)
        val secondaryZip = File(secondary, zip.name)
        val snapshot = BackupImporter.import(zip)
        val baseline = SyncManifestCodec.next(snapshot.syncManifest)
        val audio = microphoneRecording(root)
        val updated = BackupEditor.addRecordedMediaNote(
            snapshot, CapturedMedia("Standalone", null, "New audio", null, null), audio, ""
        )
        val entries = DesktopDeltaJournal.reconcile(updated)
        val revision = SyncManifestCodec.next(baseline)
        assertTrue(DesktopDeltaCloudTransport.publish(updated, entries, revision, secondaryZip).secondaryMirrored)
        val oldSecondaryIndex = File(secondary, DesktopDeltaCloudTransport.INDEX_FILE).readText()
        assertTrue(cloudObject(primary, audio).delete())
        assertTrue(cloudObject(secondary, audio).delete())

        val attempt = DesktopDeltaCloudTransport.publish(updated, entries, revision, secondaryZip, primaryAlreadyCurrent = true)
        assertFalse(attempt.secondaryMirrored)
        assertTrue(requireNotNull(attempt.secondaryError).contains(".wav"))
        assertEquals(revision.revisionId, BackupPublisher.remoteManifestFor(secondaryZip)?.revisionId)
        assertEquals(oldSecondaryIndex, File(secondary, DesktopDeltaCloudTransport.INDEX_FILE).readText())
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
    fun providerPendingTextNoteMetadataDoesNotPublishNewRevisionUntilRetry() {
        val cloud = createTempDirectory("rider-pending-text-note-").toFile()
        val zip = emptyCheckpoint(cloud)
        val snapshot = BackupImporter.import(zip)
        val updated = BackupEditor.addTypedMediaNote(
            snapshot, CapturedMedia("Standalone", null, "Pending note", null, null), "Text-only note"
        )
        val audio = requireNotNull(updated.notes.single().audioFile)
        val metadata = File(audio.parentFile, "${audio.nameWithoutExtension}.json")
        assertTrue(metadata.isFile)
        val metadataObject = cloudObject(cloud, metadata)
        val entries = DesktopDeltaJournal.reconcile(updated)
        val manifest = SyncManifestCodec.next(snapshot.syncManifest)

        val failure = assertFailsWith<IllegalStateException> {
            DesktopDeltaCloudTransport.publish(
                updated, entries, manifest, null,
                providerInSync = { file -> if (file == metadataObject) false else null }
            )
        }
        assertTrue(failure.message.orEmpty().contains(metadata.name))
        assertTrue(metadataObject.isFile, "verified local staging survives the pending upload")
        assertFalse(File(cloud, DesktopDeltaCloudTransport.INDEX_FILE).exists())
        assertEquals(null, BackupPublisher.remoteManifestFor(zip))
        assertTrue(entries.any { it.pendingUpload })

        val result = DesktopDeltaCloudTransport.publish(
            updated, entries, manifest, null, providerInSync = { true }
        )
        assertEquals(0, result.uploadedObjects, "retry must not restart the upload of verified staged bytes")
        assertEquals(manifest.revisionId, BackupPublisher.remoteManifestFor(zip)?.revisionId)
        assertEquals(sha256(metadata), sha256(metadataObject))
        assertEquals("Text-only note", BackupImporter.import(zip).notes.single().typedNote)
    }

    @Test
    fun resendingTextOnlyMetadataRepairsBothCloudsWithoutCreatingARevision() {
        val root = createTempDirectory("rider-resend-text-note-").toFile()
        val primary = File(root, "primary").apply { mkdirs() }
        val secondary = File(root, "secondary").apply { mkdirs() }
        val zip = emptyCheckpoint(primary)
        val secondaryZip = File(secondary, zip.name)
        val updated = BackupEditor.addTypedMediaNote(
            BackupImporter.import(zip),
            CapturedMedia("Standalone", null, "Text note", null, null), "A typed note, no recording"
        )
        val audio = requireNotNull(updated.notes.single().audioFile)
        val metadata = File(audio.parentFile, "${audio.nameWithoutExtension}.json")
        assertTrue(metadata.isFile)
        val entries = DesktopDeltaJournal.reconcile(updated)
        val manifest = SyncManifestCodec.next(updated.syncManifest)
        val published = DesktopDeltaCloudTransport.publish(
            updated, entries, manifest, secondaryZip, providerInSync = { true }
        )
        assertTrue(published.secondaryMirrored)
        val primaryObject = cloudObject(primary, metadata)
        val secondaryObject = cloudObject(secondary, metadata)
        val revisionBefore = listOf(zip, secondaryZip).map(BackupPublisher::remoteManifestFor)
        val indexBefore = listOf(primary, secondary).map { sha256(File(it, DesktopDeltaCloudTransport.INDEX_FILE)) }
        assertTrue(primaryObject.delete())
        assertTrue(secondaryObject.delete())

        val wrongRoot = File(root, "wrong-local-copy").apply { mkdirs() }
        File(wrongRoot, "recordings/${metadata.name}").apply {
            parentFile.mkdirs()
            writeBytes(ByteArray(metadata.length().toInt()))
        }
        assertFailsWith<IllegalStateException> {
            DesktopDeltaCloudTransport.resendPublishedObject(zip, secondaryZip, metadata.name, sequenceOf(wrongRoot))
        }
        assertFalse(primaryObject.exists())
        assertFalse(secondaryObject.exists())

        val result = DesktopDeltaCloudTransport.resendPublishedObject(
            zip, secondaryZip, metadata.name, sequenceOf(wrongRoot, updated.extractedRoot)
        )
        assertTrue(result.contains("both cloud folders"), result)
        assertEquals(sha256(metadata), sha256(primaryObject))
        assertEquals(sha256(metadata), sha256(secondaryObject))
        assertEquals(revisionBefore, listOf(zip, secondaryZip).map(BackupPublisher::remoteManifestFor))
        assertEquals(indexBefore, listOf(primary, secondary).map { sha256(File(it, DesktopDeltaCloudTransport.INDEX_FILE)) })
        assertEquals("A typed note, no recording", BackupImporter.import(zip).notes.single().typedNote)
    }

    @Test
    fun phoneRepairRequestRestoresExactMetadataAndIsProcessedOnlyOnce() {
        val root = createTempDirectory("rider-phone-repair-").toFile()
        val primary = File(root, "primary").apply { mkdirs() }
        val secondary = File(root, "secondary").apply { mkdirs() }
        val zip = emptyCheckpoint(primary)
        val secondaryZip = File(secondary, zip.name)
        val updated = BackupEditor.addTypedMediaNote(
            BackupImporter.import(zip),
            CapturedMedia("Standalone", null, "Repair note", null, null), "Repair without audio"
        )
        val audio = requireNotNull(updated.notes.single().audioFile)
        val metadata = File(audio.parentFile, "${audio.nameWithoutExtension}.json")
        val entries = DesktopDeltaJournal.reconcile(updated)
        val manifest = SyncManifestCodec.next(updated.syncManifest)
        assertTrue(DesktopDeltaCloudTransport.publish(
            updated, entries, manifest, secondaryZip, providerInSync = { true }
        ).secondaryMirrored)
        val primaryObject = cloudObject(primary, metadata)
        val secondaryObject = cloudObject(secondary, metadata)
        assertTrue(primaryObject.delete())
        assertTrue(secondaryObject.delete())
        val requestFile = File(primary, DesktopDeltaCloudTransport.REPAIR_REQUEST_FILE)
        fun request(hash: String) {
            requestFile.writeText(org.json.JSONObject()
                .put("schemaVersion", 1)
                .put("requestId", java.util.UUID.randomUUID().toString())
                .put("revisionId", manifest.revisionId)
                .put("relativePath", "recordings/${metadata.name}")
                .put("sha256", hash)
                .toString())
        }

        request("0".repeat(64))
        assertEquals(null, DesktopDeltaCloudTransport.processRepairRequest(
            zip, secondaryZip, sequenceOf(updated.extractedRoot)
        ))
        assertFalse(primaryObject.exists())
        assertFalse(secondaryObject.exists())

        request(sha256(metadata))
        val response = DesktopDeltaCloudTransport.processRepairRequest(
            zip, secondaryZip, sequenceOf(updated.extractedRoot)
        )
        assertTrue(requireNotNull(response).contains("both cloud folders"), response)
        assertEquals(sha256(metadata), sha256(primaryObject))
        assertEquals(sha256(metadata), sha256(secondaryObject))
        assertEquals(manifest.revisionId, BackupPublisher.remoteManifestFor(zip)?.revisionId)
        assertEquals(manifest.revisionId, BackupPublisher.remoteManifestFor(secondaryZip)?.revisionId)
        assertEquals(null, DesktopDeltaCloudTransport.processRepairRequest(
            zip, secondaryZip, sequenceOf(updated.extractedRoot)
        ))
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

    @Test
    fun incompleteMirrorKeepsItsPreviousCheckpointAndRetriesFromTheLatestPrimary() {
        val root = createTempDirectory("rider-mirror-retry-").toFile()
        try {
            val primary = File(root, "primary").apply { mkdirs() }
            val secondary = File(root, "secondary").apply { mkdirs() }
            val primaryZip = emptyCheckpoint(primary)
            val secondaryZip = emptyCheckpoint(secondary)
            ZipOutputStream(secondaryZip.outputStream()).use {
                it.entry("library.json", """{"version":2,"groups":[],"items":[],"placements":[]}""")
                it.entry("recordings/previous.json", """{"recordedAtEpochMs":1,"title":"Previous"}""")
                it.entry("recordings/previous.wav", "Previous audio")
            }
            val oldSecondary = BackupImporter.import(secondaryZip)
            DesktopDeltaCloudTransport.publish(
                oldSecondary, DesktopDeltaJournal.reconcile(oldSecondary),
                SyncManifestCodec.next(oldSecondary.syncManifest), null
            )
            val oldHead = BackupPublisher.remoteManifestFor(secondaryZip)
            val oldCheckpointHash = sha256(secondaryZip)
            val secondaryIndex = File(secondary, DesktopDeltaCloudTransport.INDEX_FILE)
            val oldIndexHash = sha256(secondaryIndex)
            val first = BackupEditor.addTypedMediaNote(
                BackupImporter.import(primaryZip),
                CapturedMedia("Standalone", null, "First", null, null), "First note"
            )
            val firstManifest = SyncManifestCodec.next(first.syncManifest)
            val incomplete = DesktopDeltaCloudTransport.publish(
                first, DesktopDeltaJournal.reconcile(first), firstManifest, secondaryZip,
                providerInSync = { file -> file.parentFile?.parentFile != secondary }
            )
            assertEquals(firstManifest.revisionId, BackupPublisher.remoteManifestFor(primaryZip)?.revisionId)
            assertFalse(incomplete.secondaryMirrored)
            assertNotNull(incomplete.secondaryError)
            assertEquals(oldCheckpointHash, sha256(secondaryZip))
            assertEquals(oldIndexHash, sha256(secondaryIndex))
            assertEquals(oldHead, BackupPublisher.remoteManifestFor(secondaryZip))
            assertEquals("Previous", BackupImporter.import(secondaryZip).notes.single().title)

            val latest = BackupEditor.addTypedMediaNote(
                BackupImporter.import(primaryZip),
                CapturedMedia("Standalone", null, "Latest", null, null), "Latest note"
            )
            DesktopDeltaCloudTransport.publish(
                latest, DesktopDeltaJournal.reconcile(latest), SyncManifestCodec.next(latest.syncManifest), null
            )
            val latestHead = assertNotNull(BackupPublisher.remoteManifestFor(primaryZip))
            val repaired = DesktopDeltaCloudTransport.publish(
                latest, DesktopDeltaCloudTransport.publishedEntries(primary, latestHead),
                latestHead, secondaryZip, primaryAlreadyCurrent = true
            )
            assertTrue(repaired.secondaryMirrored, repaired.secondaryError)
            assertEquals(latestHead, BackupPublisher.remoteManifestFor(primaryZip))
            assertEquals(latestHead, BackupPublisher.remoteManifestFor(secondaryZip))
            assertEquals(
                setOf("First note", "Latest note"),
                BackupImporter.import(secondaryZip).notes.map { it.typedNote }.toSet()
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun refusesToWriteOverCloudOneMidPublication() {
        val root = createTempDirectory("rider-primary-publication-").toFile()
        try {
            val zip = emptyCheckpoint(root)
            val initial = BackupImporter.import(zip)
            fun publish(snapshot: BackupSnapshot) = DesktopDeltaCloudTransport.publish(
                snapshot, DesktopDeltaJournal.reconcile(snapshot), SyncManifestCodec.next(snapshot.syncManifest), null
            )
            publish(initial)
            val working = BackupEditor.addTypedMediaNote(
                BackupImporter.import(zip),
                CapturedMedia("Standalone", null, "Pending", null, null), "Locally saved"
            )
            val state = File(root, SyncManifestCodec.SIBLING_FILE_NAME)
            val previous = File(root, "RiderNotes-previous-test-1")
            assertTrue(state.renameTo(previous))
            assertFailsWith<IllegalStateException> { publish(working) }
            assertFailsWith<IllegalStateException> { BackupImporter.import(zip) }
            assertFalse(state.exists())
            assertTrue(previous.renameTo(state))

            val oldHead = BackupPublisher.remoteManifestFor(zip)
            val index = File(root, DesktopDeltaCloudTransport.INDEX_FILE)
            index.appendText(" ")
            val unpairedIndexHash = sha256(index)
            assertFailsWith<IllegalStateException> { publish(working) }
            assertEquals(oldHead, BackupPublisher.remoteManifestFor(zip))
            assertEquals(unpairedIndexHash, sha256(index))
            assertEquals("Locally saved", BackupImporter.reload(working).notes.single().typedNote)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun distinctPeerRequestsInBothCloudsRestoreExactObjectsWithoutChangingRevisions() {
        val temp = createTempDirectory("rider-two-cloud-repair-").toFile()
        try {
            val primary = File(temp, "primary").apply { mkdirs() }
            val secondary = File(temp, "secondary").apply { mkdirs() }
            val zip = emptyCheckpoint(primary)
            val secondaryZip = File(secondary, zip.name)
            val typed = BackupEditor.addTypedMediaNote(
                BackupImporter.import(zip), CapturedMedia("Standalone", null, "Repair", null, null), "Repair metadata"
            )
            val entries = DesktopDeltaJournal.reconcile(typed)
            val head = SyncManifestCodec.next(typed.syncManifest)
            assertTrue(DesktopDeltaCloudTransport.publish(
                typed, entries, head, secondaryZip, providerInSync = { true }
            ).secondaryMirrored)
            val audio = requireNotNull(typed.notes.single().audioFile)
            val metadata = File(audio.parentFile, "${audio.nameWithoutExtension}.json")
            val transcript = File(audio.parentFile, "${audio.nameWithoutExtension}.txt")
            val requester = "10000000-0000-0000-0000-000000000002"
            val responder = "10000000-0000-0000-0000-000000000001"
            val before = listOf(primary, secondary).flatMap { folder ->
                listOf(DesktopDeltaCloudTransport.INDEX_FILE, SyncManifestCodec.SIBLING_FILE_NAME).map { File(folder, it) }
            }.associateWith { it.readText() }

            val a = com.praveen.ridernotes.common.CloudRepairRequest.create(
                requester, head.revisionId, "recordings/${metadata.name}", sha256(metadata), metadata.length()
            )
            val b = com.praveen.ridernotes.common.CloudRepairRequest.create(
                requester, head.revisionId, "recordings/${transcript.name}", sha256(transcript), transcript.length()
            )
            assertTrue(a.fileName != b.fileName)
            File(primary, a.fileName).writeText(a.encode())
            File(secondary, b.fileName).writeText(b.encode())
            assertTrue(cloudObject(primary, metadata).delete())
            assertTrue(cloudObject(secondary, transcript).delete())
            val messages = DesktopDeltaCloudTransport.processRepairRequests(
                zip, secondaryZip, sequenceOf(typed.extractedRoot), responder
            )
            assertEquals(2, messages.size)
            assertEquals(sha256(metadata), sha256(cloudObject(primary, metadata)))
            assertEquals(sha256(transcript), sha256(cloudObject(secondary, transcript)))
            assertTrue(a.acknowledged(File(primary, a.responseName).readText()))
            assertTrue(b.acknowledged(File(secondary, b.responseName).readText()))
            assertTrue(DesktopDeltaCloudTransport.processRepairRequests(
                zip, secondaryZip, sequenceOf(typed.extractedRoot), responder
            ).isEmpty())
            before.forEach { (file, contents) -> assertEquals(contents, file.readText()) }
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun alternateCloudBytesMustMatchPublishedChecksumAndSize() {
        val temp = createTempDirectory("rider-exact-fallback-").toFile()
        try {
            val primary = File(temp, "primary").apply { mkdirs() }
            val secondary = File(temp, "secondary").apply { mkdirs() }
            val zip = emptyCheckpoint(primary)
            val secondaryZip = File(secondary, zip.name)
            val typed = BackupEditor.addTypedMediaNote(
                BackupImporter.import(zip), CapturedMedia("Standalone", null, "Fallback", null, null), "Exact bytes"
            )
            val entries = DesktopDeltaJournal.reconcile(typed)
            assertTrue(DesktopDeltaCloudTransport.publish(
                typed, entries, SyncManifestCodec.next(typed.syncManifest), secondaryZip, providerInSync = { true }
            ).secondaryMirrored)
            val audio = requireNotNull(typed.notes.single().audioFile)
            val metadata = File(audio.parentFile, "${audio.nameWithoutExtension}.json")
            val revision = entries.single { it.revision.relativePath == "recordings/${metadata.name}" }.revision
            val target = File(temp, "staged.json").apply { writeText("old") }
            assertTrue(cloudObject(primary, metadata).delete())
            assertFalse(DesktopDeltaCloudTransport.copyVerifiedFromCloud(zip, revision, target))
            assertEquals("old", target.readText())
            assertTrue(DesktopDeltaCloudTransport.copyVerifiedFromCloud(secondaryZip, revision, target))
            assertEquals(sha256(metadata), sha256(target))
            cloudObject(secondary, metadata).writeBytes(ByteArray(metadata.length().toInt()))
            assertFalse(DesktopDeltaCloudTransport.copyVerifiedFromCloud(secondaryZip, revision, target))
            assertEquals(sha256(metadata), sha256(target))
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes())
        .joinToString("") { "%02x".format(it) }

    private fun cloudObject(root: File, source: File): File =
        File(root, "${DesktopDeltaCloudTransport.OBJECT_DIRECTORY}/${sha256(source)}.${source.extension}")

    private fun microphoneRecording(root: File): File = File(root, "microphone.wav").also { wave ->
        val samples = ByteArray(64) { it.toByte() }
        val format = AudioFormat(44_100f, 16, 1, true, false)
        AudioInputStream(samples.inputStream(), format, (samples.size / format.frameSize).toLong()).use {
            AudioSystem.write(it, AudioFileFormat.Type.WAVE, wave)
        }
    }

    private fun emptyCheckpoint(root: File): File = File(root, "RiderNotes_Full_Backup.zip").also { zip ->
        ZipOutputStream(zip.outputStream()).use {
            it.entry("library.json", """{"version":2,"groups":[],"items":[],"placements":[],"colorLegend":{}}""")
        }
    }

    private fun ZipOutputStream.entry(path: String, content: String) {
        putNextEntry(ZipEntry(path))
        write(content.toByteArray())
        closeEntry()
    }
}
