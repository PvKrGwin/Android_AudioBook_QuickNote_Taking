package com.praveen.ridernotes.topics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class TopicLibraryTest {
    private fun orderedFixture(): TopicLibrary {
        val items = listOf("a", "b", "c", "d").mapIndexed { index, id ->
            TopicItem(id, "TEXT", "Point $id", null, null, 100L + index)
        }
        val rows = items.mapIndexed { index, item -> TopicPlacement(item.id, "folder", item.id, index) }
        return TopicLibrary(items = items, placements = rows + TopicPlacement("linked", "other", "a", 0))
    }

    private fun TopicLibrary.pointIds() =
        placementsByLatestEdit(placements.filter { it.groupId == "folder" }).map { it.id }

    @Test
    fun arrowsExchangeVisibleNeighborsWithoutRetimestampingOrMovingLinkedPoints() {
        val original = orderedFixture()
        assertEquals(listOf("d", "c", "b", "a"), original.pointIds())
        val moved = original.movePoint("a", -1, "b")
        assertEquals(listOf("d", "c", "a", "b"), moved.pointIds())
        assertSame(original.items, moved.items)
        assertEquals(listOf("a", "b"), moved.placements.zip(original.placements)
            .filter { (a, b) -> a != b }.map { it.first.id })
        assertTrue(moved.placements.all { it.updatedAt == 0L })
        val twice = moved.movePoint("a", -1, "c")
        assertEquals(listOf("d", "a", "c", "b"), twice.pointIds())
        assertEquals(moved, twice.movePoint("a", 1, "c"))
        assertEquals(original, moved.movePoint("a", 1, "b"))
    }

    @Test
    fun edgesStaleTapsAndOtherFoldersNeverIssueAWrite() {
        val library = orderedFixture()
        assertSame(library, library.movePoint("d", -1))
        assertSame(library, library.movePoint("a", 1))
        assertSame(library, library.movePoint("a", -1, "linked"))
        assertSame(library, library.movePoint("c", 1, "gone"))
        assertSame(library, library.movePoint("c", 0))
        assertSame(library, library.movePoint("b", 2))
        assertSame(library, library.movePoint("linked", -1))
        assertSame(library, library.movePoint("linked", 1))
        val moved = library.movePoint("d", 1, "c")
        assertSame(moved, moved.movePoint("d", 1, "c"))
    }

    @Test
    fun filteredMoveLeavesHiddenRowsInTheirSlotsAndLaterEditsStillRise() {
        val initial = orderedFixture()
        val moved = initial.movePoint("a", -1, "c")
        assertEquals(listOf("d", "a", "b", "c"), moved.pointIds())
        val edited = moved.copy(items = moved.items.map {
            if (it.id == "c") it.copy(updatedAt = 900L) else it
        })
        assertEquals(listOf("c", "d", "a", "b"), edited.pointIds())
        val starred = moved.copy(placements = moved.placements.map {
            if (it.id == "c") it.withLocalChanges(850L) { p -> p.copy(important = true) } else it
        })
        assertEquals(listOf("c", "d", "a", "b"), starred.pointIds())
    }

    @Test
    fun duplicateOldSortKeysStillMoveAndPersistWithOriginalAttachmentName() {
        val initial = orderedFixture()
        val tied = initial.copy(
            items = initial.items.map {
                if (it.id == "c") it.copy(type = "ATTACHMENT", createdAt = 0L, title = "My diagram",
                    target = "assets/internal_0123abcd__.png", attachmentName = "ಚಿತ್ರ → flow.png")
                else it.copy(createdAt = 0L)
            },
            placements = initial.placements.map { it.copy(order = 0) }
        )
        val moved = tied.movePoint("c", -1)
        assertEquals(listOf("a", "c", "b", "d"), moved.pointIds())
        val json = JSONObject().put("version", 2)
            .put("items", JSONArray(moved.items.map { it.toJson() }))
            .put("placements", JSONArray(moved.placements.reversed().map { it.toJson() }))
        val file = File.createTempFile("topic-order-", ".json")
        try {
            file.writeText(json.toString())
            val loaded = TopicLibraryRepository.readLibrary(file)
            assertEquals(moved.pointIds(), loaded.pointIds())
            val item = loaded.items.single { it.type == "ATTACHMENT" }
            assertEquals("My diagram", item.title)
            assertEquals("ಚಿತ್ರ → flow.png", item.attachmentDisplayName())
            assertEquals(tied.pointIds(), loaded.movePoint("c", 1).pointIds())
            assertFalse(loaded.items.first().toJson().has("attachmentName"))
            assertFalse(loaded.placements.first { it.id == "a" }.toJson().has("positionId"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun folderCopyRetainsMediaAndCopiesEditablePointsAndPlacementDetails() {
        val source = TopicGroup("source", "Source", null, 0)
        val child = TopicGroup("child", "Child", source.id, 0, copiedFromPath = "Historical path")
        val destination = TopicGroup("destination", "Destination", null, 1)
        val text = TopicItem("text", "TEXT", "Book notes", "Chapter text", null, 1, richText = "formatted")
        val link = TopicItem("link", "LINK", "Reading", null, "https://example.com", 1, "A reference")
        val pdf = TopicItem("pdf", "ATTACHMENT", "Handout", null, "assets/handout.pdf", 1)
        val recording = TopicItem("audio", "RECORDING", "Lecture", null, "lecture.m4a", 1)
        val sourcePlacements = listOf(
            TopicPlacement("text-placement", source.id, text.id, 0, important = true, color = "RED"),
            TopicPlacement("pdf-placement", source.id, pdf.id, 1),
            TopicPlacement("link-placement", child.id, link.id, 0),
            TopicPlacement("audio-placement", child.id, recording.id, 1)
        )
        val library = TopicLibrary(listOf(source, child, destination), listOf(text, link, pdf, recording), sourcePlacements)
        var nextId = 0

        val (updated, transfer) = library.transferFolder(source.id, destination.id, copy = true, editedAt = 1_000L) { "copy-${nextId++}" }

        val copiedRoot = updated.groups.single { it.id == transfer.resultFolderId }
        val copiedChild = updated.groups.single { it.id == transfer.copiedFolderIds.getValue(child.id) }
        assertEquals(destination.id, copiedRoot.parentId)
        assertEquals("Topics / Source", copiedRoot.copiedFromPath)
        assertEquals(copiedRoot.id, copiedChild.parentId)
        assertNull(copiedChild.copiedFromPath)
        assertEquals(sourcePlacements, updated.placements.take(sourcePlacements.size))

        val copies = updated.placements.drop(sourcePlacements.size)
        assertEquals(listOf(copiedRoot.id, copiedRoot.id, copiedChild.id, copiedChild.id), copies.map { it.groupId })
        assertEquals(listOf(0, 1, 0, 1), copies.map { it.order })
        assertTrue(copies.all { it.updatedAt == 1_000L })
        assertTrue(copies.first().important)
        assertEquals("RED", copies.first().color)
        val itemsById = updated.items.associateBy(TopicItem::id)
        assertEquals(text.copy(id = copies[0].itemId, updatedAt = 1_000L), itemsById[copies[0].itemId])
        assertEquals(link.copy(id = copies[2].itemId, updatedAt = 1_000L), itemsById[copies[2].itemId])
        assertEquals(listOf(pdf.id, recording.id), listOf(copies[1].itemId, copies[3].itemId))
        assertEquals(6, updated.items.size)
        assertTrue(updated.copy(placements = copies).orphanedMediaItems().isEmpty())
        assertEquals(listOf(pdf.id, recording.id), updated.copy(placements = emptyList()).orphanedMediaItems().map { it.id })
    }

    @Test
    fun movingFolderKeepsPointAndDescendantIdentities() {
        val source = TopicGroup("source", "Source", null, 0)
        val child = TopicGroup("child", "Child", source.id, 0)
        val destination = TopicGroup("destination", "Destination", null, 1)
        val point = TopicItem("pdf", "ATTACHMENT", "Handout", null, "assets/handout.pdf", 1)
        val placement = TopicPlacement("p", child.id, point.id, 0, important = true, color = "BLUE")
        val library = TopicLibrary(listOf(source, child, destination), listOf(point), listOf(placement))

        val (updated, transfer) = library.transferFolder(source.id, destination.id, copy = false, editedAt = 1_000L) { error("No new ID expected") }

        assertEquals(source.id, transfer.resultFolderId)
        assertEquals(source.copy(parentId = destination.id), updated.groups.first())
        assertEquals(child, updated.groups[1])
        assertEquals(library.items, updated.items)
        assertEquals(library.placements, updated.placements)
    }

    @Test
    fun removingAnImportedMediaAliasProtectsTheRetainedPlacement() {
        val library = TopicLibrary(
            items = listOf(
                TopicItem("audio-old", "RECORDING", "Original audio", null, "voice.wav", 1),
                TopicItem("audio-new", "RECORDING", "Linked audio", null, "voice.wav", 1),
                TopicItem("pdf-old", "ATTACHMENT", "Original document", null, "assets/reference.pdf", 1),
                TopicItem("pdf-new", "ATTACHMENT", "Linked document", null, "assets/./reference.pdf", 1),
                TopicItem("unused", "ATTACHMENT", "Unlinked document", null, "assets/unused.pdf", 1)
            ),
            placements = listOf(
                TopicPlacement("a", "folder", "audio-new", 0),
                TopicPlacement("p", "folder", "pdf-new", 1)
            )
        )

        assertEquals(listOf("unused"), library.orphanedMediaItems().map { it.id })
        assertEquals(
            library.items.map { it.id },
            library.copy(placements = emptyList()).orphanedMediaItems().map { it.id }
        )
    }

    @Test
    fun foldersAreAlphabeticalAtEachLevelRegardlessOfStoredOrder() {
        val library = TopicLibrary(
            groups = listOf(
                TopicGroup("zoology", "Zoology", null, 0),
                TopicGroup("astronomy", "astronomy", null, 1),
                TopicGroup("stars", "Stars", "astronomy", 0),
                TopicGroup("galaxies", " galaxies ", "astronomy", 1),
                TopicGroup("spiral", "Spiral galaxies", "galaxies", 0),
                TopicGroup("elliptical", "elliptical galaxies", "galaxies", 1)
            )
        )

        assertEquals(listOf("astronomy", "zoology"), library.childGroupsByName(null).map { it.id })
        assertEquals(listOf("galaxies", "stars"), library.childGroupsByName("astronomy").map { it.id })
        assertEquals(listOf("elliptical", "spiral"), library.childGroupsByName("galaxies").map { it.id })
    }

    @Test
    fun newestEditsSortWithinEachFolderAndFilteredSelection() {
        val items = listOf(
            TopicItem("edited", "TEXT", "Edited oldest point", "Text", null, 100L, updatedAt = 600L),
            TopicItem("recent", "TEXT", "Newer legacy point", "Text", null, 400L),
            TopicItem("starred", "LINK", "Starred", null, "https://example.com", 200L),
            TopicItem("child", "TEXT", "Child edit", "Text", null, 300L, updatedAt = 800L)
        )
        val points = listOf(
            TopicPlacement("old-order-first", "root", "recent", 0),
            TopicPlacement("edited", "root", "edited", 9),
            TopicPlacement("starred", "root", "starred", 3, important = true, updatedAt = 700L),
            TopicPlacement("child-old-order-first", "child-folder", "recent", 0),
            TopicPlacement("child-edited", "child-folder", "child", 1)
        )
        val library = TopicLibrary(items = items, placements = points)
        assertEquals(listOf("starred", "edited", "old-order-first"),
            library.placementsByLatestEdit(points.filter { it.groupId == "root" }).map { it.id })
        assertEquals(listOf("child-edited", "child-old-order-first"),
            library.placementsByLatestEdit(points.filter { it.groupId == "child-folder" }).map { it.id })
        assertEquals(listOf("child-edited", "starred"),
            library.placementsByLatestEdit(points.filter { it.itemId in setOf("child", "starred") }).map { it.id })
        assertEquals(points, library.placements)
    }

    @Test
    fun equalEditDatesUseCreatedTimeThenLegacyOrderAndStableIds() {
        val earlier = TopicItem("early", "TEXT", "Earlier", null, null, 100L, updatedAt = 500L)
        val later = earlier.copy(id = "later", createdAt = 200L)
        val points = listOf(
            TopicPlacement("z", "root", later.id, 0),
            TopicPlacement("a", "root", later.id, 0),
            TopicPlacement("order-last", "root", later.id, 1),
            TopicPlacement("created-first", "root", earlier.id, -1)
        )
        val library = TopicLibrary(items = listOf(earlier, later), placements = points)
        val expected = listOf("a", "z", "order-last", "created-first")
        assertEquals(expected, library.placementsByLatestEdit().map { it.id })
        assertEquals(expected, library.placementsByLatestEdit(points.reversed()).map { it.id })
    }

    @Test
    fun identicalLocalEditsDoNotAdvanceDatesOrCreateChangedRecords() {
        val item = TopicItem("text", "TEXT", "Title", "Body", null, 100L, updatedAt = 200L)
        val placement = TopicPlacement("p", "root", item.id, 0, updatedAt = 250L)
        assertSame(item, item.withLocalChanges(900L) { it.copy(title = "Title", text = "Body") })
        assertSame(placement, placement.withLocalChanges(900L) { it.copy(important = false, color = "WHITE") })
        val edited = item.withLocalChanges(900L) { it.copy(text = "New body") }
        val highlighted = placement.withLocalChanges(950L) { it.copy(color = "BLUE") }
        assertEquals(900L, edited.updatedAt)
        assertEquals(950L, highlighted.updatedAt)
        assertEquals(100L, edited.createdAt)
        assertEquals(200L, item.updatedAt)
        assertEquals(250L, placement.updatedAt)
    }

    @Test
    fun libraryRoundTripPreservesRealEditDatesAndOmitsUnknownLegacyDates() {
        val legacy = TopicItem("legacy", "TEXT", "Legacy", "Old text", null, 100L)
        val edited = legacy.copy(id = "edited", updatedAt = 800L)
        val oldPlacement = TopicPlacement("old", "root", legacy.id, 0)
        val newPlacement = TopicPlacement("new", "root", edited.id, 1, updatedAt = 900L)
        assertFalse(legacy.toJson().has("updatedAt"))
        assertFalse(oldPlacement.toJson().has("updatedAt"))
        val json = JSONObject().put("version", 2)
            .put("items", JSONArray(listOf(legacy.toJson(), edited.toJson())))
            .put("placements", JSONArray(listOf(oldPlacement.toJson(), newPlacement.toJson())))
        val file = File.createTempFile("topic-recency-", ".json")
        try {
            file.writeText(json.toString())
            val loaded = TopicLibraryRepository.readLibrary(file)
            assertEquals(listOf(legacy, edited), loaded.items)
            assertEquals(listOf(oldPlacement, newPlacement), loaded.placements)
            assertEquals(listOf("new", "old"), loaded.placementsByLatestEdit().map { it.id })
            assertEquals(loaded, TopicLibraryRepository.readLibrary(file))
            assertFalse(loaded.items.first().toJson().has("updatedAt"))
            assertEquals(800L, loaded.items.last().toJson().getLong("updatedAt"))
            assertEquals(900L, loaded.placements.last().toJson().getLong("updatedAt"))
        } finally {
            file.delete()
        }
    }
}
