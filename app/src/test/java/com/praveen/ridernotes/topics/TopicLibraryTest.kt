package com.praveen.ridernotes.topics

import org.junit.Assert.assertEquals
import org.junit.Test

class TopicLibraryTest {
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
