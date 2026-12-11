package com.praveen.ridernotes.topics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TopicLibraryTest {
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

        val (updated, transfer) = library.transferFolder(source.id, destination.id, copy = true) { "copy-${nextId++}" }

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
        assertTrue(copies.first().important)
        assertEquals("RED", copies.first().color)
        val itemsById = updated.items.associateBy(TopicItem::id)
        assertEquals(text.copy(id = copies[0].itemId), itemsById[copies[0].itemId])
        assertEquals(link.copy(id = copies[2].itemId), itemsById[copies[2].itemId])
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

        val (updated, transfer) = library.transferFolder(source.id, destination.id, copy = false) { error("No new ID expected") }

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
}
