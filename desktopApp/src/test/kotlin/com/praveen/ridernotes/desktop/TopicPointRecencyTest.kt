package com.praveen.ridernotes.desktop

import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TopicPointRecencyTest {
    @Test
    fun manualMoveMatchesVisibleOrderSurvivesCloudAndDoesNotTouchSharedItems() = withFixture { initial ->
        fun folder(snapshot: BackupSnapshot) =
            snapshot.placementsByLatestEdit(snapshot.placements.filter { it.groupId == "g" }).map { it.id }
        assertEquals(listOf("p-new", "p-old"), folder(initial))
        assertTrue(BackupEditor.movePlacement(initial, "p-new", -1) === initial)
        assertTrue(BackupEditor.movePlacement(initial, "p-old", 1) === initial)
        assertTrue(BackupEditor.movePlacement(initial, "p-old", -1, "p-shared") === initial)
        val moved = BackupEditor.movePlacement(initial, "p-new", 1, "p-old")
        assertEquals(listOf("p-old", "p-new"), folder(moved))
        assertEquals(initial.items, moved.items)
        assertEquals(initial.placements.last(), moved.placements.last())
        assertEquals(folder(moved), folder(BackupImporter.reload(moved)))
        assertTrue(BackupEditor.movePlacement(moved, "p-new", 1, "p-old") === moved)
        val entries = DesktopDeltaJournal.reconcile(moved)
        DesktopDeltaCloudTransport.publish(moved, entries, SyncManifestCodec.next(moved.syncManifest), null)
        val restored = BackupImporter.import(moved.sourceZip)
        try {
            assertEquals(folder(moved), folder(restored))
            val edited = BackupEditor.updateEditablePoint(restored, "new", "Next edit", "Some changes")
            assertEquals(listOf("p-new", "p-old"), folder(edited))
        } finally {
            restored.extractedRoot.deleteRecursively()
        }
    }

    @Test
    fun newestEditsOverrideManualOrderAndLegacyPointsUseCreationTime() = withFixture { initial ->
        assertEquals(listOf("p-new", "p-old", "p-shared"), initial.placementsByLatestEdit().map { it.id })
        val edited = initial.copy(
            items = initial.items.map { if (it.id == "old") it.copy(updatedAt = 300L) else it },
            placements = initial.placements.map { if (it.id == "p-new") it.copy(updatedAt = 400L) else it }
        )
        assertEquals(listOf("p-new", "p-old", "p-shared"), edited.placementsByLatestEdit().map { it.id })
        val sharedEdit = edited.copy(items = edited.items.map { if (it.id == "old") it.copy(updatedAt = 500L) else it })
        assertEquals(listOf("p-old", "p-shared", "p-new"), sharedEdit.placementsByLatestEdit().map { it.id })
        assertEquals(
            listOf("p-old", "p-new"),
            sharedEdit.placementsByLatestEdit(sharedEdit.placements.filter { it.groupId == "g" }).map { it.id }
        )
        val tie = initial.copy(items = initial.items.map { it.copy(createdAt = 100L, updatedAt = 500L) })
        assertEquals(
            listOf("p-old", "p-shared", "p-new"),
            tie.placementsByLatestEdit(tie.placements.reversed()).map { it.id }
        )
    }

    @Test
    fun actualContentEditPersistsAndNoOpSaveOrReloadDoesNotRetimestamp() = withFixture { initial ->
        val changed = BackupEditor.updateEditablePoint(initial, "old", "Edited older point", "Original old body")
        val editedItem = changed.items.first { it.id == "old" }
        assertTrue(editedItem.updatedAt > 200L)
        assertEquals(100L, editedItem.createdAt)
        assertEquals(0L, changed.items.first { it.id == "new" }.updatedAt)
        assertTrue(changed.placements.all { it.updatedAt == 0L })
        assertEquals(listOf("p-old", "p-shared", "p-new"), changed.placementsByLatestEdit().map { it.id })

        val bytes = File(changed.libraryRoot, "library.json").readBytes()
        val noOp = BackupEditor.updateEditablePoint(changed, "old", editedItem.title, editedItem.text.orEmpty())
        assertEquals(editedItem.updatedAt, noOp.items.first { it.id == "old" }.updatedAt)
        assertTrue(bytes.contentEquals(File(noOp.libraryRoot, "library.json").readBytes()))
        val reloaded = BackupImporter.reload(noOp)
        assertEquals(noOp.items, reloaded.items)
        assertEquals(noOp.placements, reloaded.placements)

        val withNotes = BackupEditor.updateAdditionalNotes(reloaded, "old", "A new explanation")
        val noteTime = withNotes.items.first { it.id == "old" }.updatedAt
        assertTrue(noteTime >= editedItem.updatedAt)
        assertEquals(noteTime, BackupEditor.updateAdditionalNotes(withNotes, "old", "A new explanation")
            .items.first { it.id == "old" }.updatedAt)
    }

    @Test
    fun starColorAndNewLinksAffectOnlyChangedPlacements() = withFixture { initial ->
        val starred = BackupEditor.updatePlacement(initial, "p-old", important = true)
        val starredAt = starred.placements.first { it.id == "p-old" }.updatedAt
        assertTrue(starredAt > 200L)
        assertEquals(0L, starred.placements.first { it.id == "p-shared" }.updatedAt)
        assertTrue(starred.items.all { it.updatedAt == 0L })
        assertEquals(starred.placements, BackupEditor.updatePlacement(starred, "p-old", important = true).placements)

        val colored = BackupEditor.updatePlacements(starred, setOf("p-old", "p-new"), color = "BLUE")
        assertTrue(colored.placements.filter { it.groupId == "g" }.all { it.updatedAt > 0L && it.color == "BLUE" })
        assertEquals(0L, colored.placements.first { it.id == "p-shared" }.updatedAt)
        assertEquals(colored.placements, BackupEditor.updatePlacements(colored, setOf("p-old", "p-new"), color = "BLUE").placements)

        val linked = BackupEditor.linkPlacementToGroup(colored, "p-old", "destination")
        assertTrue(linked.placements.single { it.groupId == "destination" }.updatedAt > 0L)
        assertEquals(colored.placements, linked.placements.filter { it.groupId != "destination" })
        assertEquals(linked.placements, BackupEditor.linkPlacementToGroup(linked, "p-old", "destination").placements)
    }

    @Test
    fun creationAndFolderCopiesHaveDatesWhileMovesPreservePointDates() = withFixture { initial ->
        val created = BackupEditor.addTextPoint(initial, "g", "New text", "New body")
        val newItem = created.items.single { it.id !in initial.items.map { old -> old.id } }
        assertEquals(newItem.createdAt, newItem.updatedAt)
        assertTrue(created.placements.single { it.itemId == newItem.id }.updatedAt > 0L)
        assertEquals(newItem.id, created.placementsByLatestEdit().first().itemId)

        val (moved, _) = BackupEditor.transferGroup(created, "g", "destination", TopicFolderTransferMode.MOVE)
        assertEquals(created.items, moved.items)
        assertEquals(created.placements, moved.placements)
        val (copied, copiedId) = BackupEditor.transferGroup(moved, "g", null, TopicFolderTransferMode.COPY)
        assertTrue(copiedId != null)
        val originalItemIds = moved.items.mapTo(hashSetOf()) { it.id }
        val originalPlacementIds = moved.placements.mapTo(hashSetOf()) { it.id }
        assertEquals(moved.items, copied.items.filter { it.id in originalItemIds })
        assertEquals(moved.placements, copied.placements.filter { it.id in originalPlacementIds })
        assertTrue(copied.items.filter { it.id !in originalItemIds }.all { it.updatedAt > 0L })
        assertTrue(copied.placements.filter { it.id !in originalPlacementIds }.all { it.updatedAt > 0L })
    }

    @Test
    fun localEditsAndCopiesDoNotMoveImportedDatesBackwards() = withFixture { initial ->
        val later = System.currentTimeMillis() + 86_400_000L
        val imported = BackupEditor.saveLibrary(
            initial,
            items = initial.items.map { if (it.id == "old") it.copy(createdAt = later, updatedAt = later + 1L) else it },
            placements = initial.placements.map { if (it.id == "p-old") it.copy(updatedAt = later + 2L) else it }
        )
        val edited = BackupEditor.updateEditablePoint(imported, "old", "Changed after import", "Original old body")
        assertEquals(later + 1L, edited.items.first { it.id == "old" }.updatedAt)
        val starred = BackupEditor.updatePlacement(edited, "p-old", important = true)
        assertEquals(later + 2L, starred.placements.first { it.id == "p-old" }.updatedAt)
        val linked = BackupEditor.linkPlacementToGroup(starred, "p-old", "destination")
        assertEquals(later + 2L, linked.placements.single { it.groupId == "destination" }.updatedAt)
        val (copied, copiedId) = BackupEditor.transferGroup(starred, "g", "destination", TopicFolderTransferMode.COPY)
        val point = copied.placements.single { it.groupId == copiedId && it.order == 0 }
        assertEquals(later + 2L, point.updatedAt)
        assertEquals(later + 1L, copied.items.first { it.id == point.itemId }.updatedAt)
    }

    @Test
    fun legacyPayloadsStayUntouchedAndCloudRoundTripPreservesRemoteEditDates() = withFixture { initial ->
        val legacyEntries = DesktopDeltaJournal.reconcile(initial)
        assertTrue(legacyEntries.filter { it.revision.kind in setOf(DeltaEntityKind.TOPIC_ITEM, DeltaEntityKind.TOPIC_PLACEMENT) }
            .all { !JSONObject(it.revision.payloadJson!!).has("updatedAt") })
        val timestamped = BackupEditor.saveLibrary(
            initial,
            items = initial.items.map { if (it.id == "old") it.copy(updatedAt = 500L) else it },
            placements = initial.placements.map { if (it.id == "p-new") it.copy(updatedAt = 700L) else it }
        )
        val localJson = JSONObject(File(timestamped.libraryRoot, "library.json").readText())
        assertFalse(localJson.getJSONArray("items").getJSONObject(1).has("updatedAt"))
        val entries = DesktopDeltaJournal.reconcile(timestamped)
        assertEquals(500L, JSONObject(entries.single { it.revision.entityId == "topic-item:old" }.revision.payloadJson!!).getLong("updatedAt"))
        assertEquals(700L, JSONObject(entries.single { it.revision.entityId == "topic-placement:p-new" }.revision.payloadJson!!).getLong("updatedAt"))
        DesktopDeltaCloudTransport.publish(timestamped, entries, SyncManifestCodec.next(timestamped.syncManifest), null)
        val restored = BackupImporter.import(timestamped.sourceZip)
        try {
            assertEquals(timestamped.items.toSet(), restored.items.toSet())
            assertEquals(timestamped.placements.toSet(), restored.placements.toSet())
            assertEquals(listOf("p-new", "p-old", "p-shared"), restored.placementsByLatestEdit().map { it.id })
            val before = entries.associate { it.revision.entityId to it.revision.revisionId }
            val after = DesktopDeltaJournal.reconcile(restored).associate { it.revision.entityId to it.revision.revisionId }
            assertEquals(before, after)
        } finally {
            restored.extractedRoot.deleteRecursively()
        }
    }

    private fun withFixture(block: (BackupSnapshot) -> Unit) {
        val temp = createTempDirectory("rider-topic-recency-").toFile()
        val root = File(temp, "working").apply { mkdirs() }
        val library = """{
            "version":2,
            "groups":[{"id":"g","name":"Zulu","parentId":null,"order":0},
                      {"id":"sub","name":"Child","parentId":"g","order":0},
                      {"id":"destination","name":"Alpha","parentId":null,"order":1}],
            "items":[{"id":"old","type":"TEXT","title":"Old point","text":"Original old body","createdAt":100},
                     {"id":"new","type":"TEXT","title":"New point","text":"Newer body","createdAt":200}],
            "placements":[{"id":"p-old","groupId":"g","itemId":"old","order":0,"important":false,"color":"WHITE"},
                          {"id":"p-new","groupId":"g","itemId":"new","order":1,"important":false,"color":"WHITE"},
                          {"id":"p-shared","groupId":"sub","itemId":"old","order":0,"important":false,"color":"WHITE"}],
            "colorLegend":{}
        }""".trimIndent()
        File(root, "library.json").writeText(library)
        val zip = File(temp, "RiderNotes_Full_Backup.zip")
        ZipOutputStream(zip.outputStream()).use { output ->
            output.putNextEntry(ZipEntry("library.json"))
            output.write(library.toByteArray(Charsets.UTF_8))
            output.closeEntry()
        }
        try {
            block(BackupImporter.reopen(zip, root))
        } finally {
            DesktopUndoStore.clear()
            temp.deleteRecursively()
        }
    }
}
