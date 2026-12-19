package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.topic.TopicAttachmentFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TopicZipAttachmentTest {
    @Test
    fun zipBytesStayIntactThroughAddRenameLinkReplaceAndCloudRoundTrip() {
        val temp = createTempDirectory("rider-topic-zip-").toFile()
        val working = File(temp, "working").apply { mkdirs() }
        val library = """{
            "version":2,
            "groups":[{"id":"parent","name":"Research","parentId":null,"order":0},
                      {"id":"sub","name":"References","parentId":"parent","order":0},
                      {"id":"linked","name":"Shared","parentId":null,"order":1}],
            "items":[],"placements":[],"colorLegend":{}
        }""".trimIndent()
        File(working, "library.json").writeText(library)
        val backup = File(temp, "RiderNotes_Full_Backup.zip").apply {
            writeBytes(zipBytes("library.json" to library.toByteArray(Charsets.UTF_8)))
        }
        val nestedZip = zipBytes("do-not-extract.txt" to "Nested archive content".toByteArray())
        val originalBytes = zipBytes(
            "reference/readme.txt" to "Original ZIP content".toByteArray(),
            "nested/keep.ZIP" to nestedZip
        )
        val replacementBytes = zipBytes(
            "reference/readme.txt" to "Updated ZIP content".toByteArray(),
            "nested/keep.ZIP" to nestedZip
        )
        val source = File(temp, "Reference files.ZIP").apply { writeBytes(originalBytes) }
        val replacement = File(temp, "Updated files.zip").apply { writeBytes(replacementBytes) }
        var restored: BackupSnapshot? = null
        try {
            val added = BackupEditor.addAttachment(
                BackupImporter.reopen(backup, working), "sub", source, "Read the included examples",
                heading = "Reading list"
            )
            val item = added.items.single()
            val originalPlacement = added.placements.single()
            val originalTarget = requireNotNull(item.target)
            val originalAsset = File(added.libraryRoot, originalTarget)
            assertEquals("ATTACHMENT", item.type)
            assertEquals("Reading list", item.title)
            assertEquals(source.name, item.attachmentDisplayName())
            assertEquals("sub", originalPlacement.groupId)
            assertTrue(TopicAttachmentFiles.isZip(originalTarget))
            assertEquals(source.name, TopicAttachmentFiles.displayName(originalTarget))
            assertContentEquals(originalBytes, originalAsset.readBytes())
            assertNoExtractedMembers(added)

            val renamed = BackupEditor.updateEditablePoint(
                added, item.id, "Examples for this topic", "Read the included examples"
            )
            assertEquals("Examples for this topic", renamed.items.single().title)
            assertEquals(source.name, TopicAttachmentFiles.displayName(renamed.items.single().target))
            val linked = BackupEditor.linkPlacementToGroup(renamed, originalPlacement.id, "linked")
            assertEquals(1, linked.items.size)
            assertEquals(setOf("sub", "linked"), linked.placements.map { it.groupId }.toSet())
            assertTrue(linked.placements.all { it.itemId == item.id })

            val replaced = BackupEditor.replaceAttachment(linked, item.id, replacement)
            val updated = replaced.items.single()
            val replacedTarget = requireNotNull(updated.target)
            assertEquals(item.id, updated.id)
            assertEquals("ATTACHMENT", updated.type)
            assertEquals("Examples for this topic", updated.title)
            assertEquals(replacement.name, updated.attachmentDisplayName())
            assertEquals("Read the included examples", updated.additionalNotes)
            assertEquals(linked.placements, replaced.placements)
            assertTrue(TopicAttachmentFiles.isZip(replacedTarget))
            // Replacement paths retain a short storage suffix after the item UUID.
            assertTrue(TopicAttachmentFiles.displayName(replacedTarget).endsWith(replacement.name))
            assertFalse(originalAsset.exists())
            assertContentEquals(replacementBytes, File(replaced.libraryRoot, replacedTarget).readBytes())
            assertNoExtractedMembers(replaced)

            val entries = DesktopDeltaJournal.reconcile(replaced)
            val attachmentRevision = entries.single { it.revision.kind == DeltaEntityKind.ATTACHMENT }.revision
            assertEquals("topic_library/$replacedTarget", attachmentRevision.relativePath)
            assertEquals(replacementBytes.size.toLong(), attachmentRevision.sizeBytes)
            DesktopDeltaCloudTransport.publish(
                replaced, entries, SyncManifestCodec.next(replaced.syncManifest), null
            )
            val loaded = BackupImporter.import(backup)
            restored = loaded
            assertEquals(replaced.items, loaded.items)
            assertEquals(replaced.placements.toSet(), loaded.placements.toSet())
            assertContentEquals(replacementBytes, File(loaded.libraryRoot, replacedTarget).readBytes())
            assertNoExtractedMembers(loaded)

            val oneLinkRemoved = BackupEditor.removePlacement(loaded, originalPlacement.id)
            assertEquals("linked", oneLinkRemoved.placements.single().groupId)
            assertEquals(updated, oneLinkRemoved.items.single())
            assertContentEquals(replacementBytes, File(oneLinkRemoved.libraryRoot, replacedTarget).readBytes())
        } finally {
            DesktopUndoStore.clear()
            restored?.extractedRoot?.deleteRecursively()
            temp.deleteRecursively()
        }
    }

    private fun assertNoExtractedMembers(snapshot: BackupSnapshot) {
        assertTrue(snapshot.extractedRoot.walkTopDown().none {
            it.name in setOf("readme.txt", "keep.ZIP", "do-not-extract.txt")
        })
    }

    private fun zipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { output ->
            entries.forEach { (name, content) ->
                output.putNextEntry(ZipEntry(name))
                output.write(content)
                output.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
}
