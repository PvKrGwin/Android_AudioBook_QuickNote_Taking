package com.praveen.ridernotes.topics

import org.junit.Assert.assertEquals
import org.junit.Test

class TopicLibraryTest {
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
