package com.praveen.ridernotes.topics

import com.praveen.ridernotes.common.topic.TopicFolderNode
import com.praveen.ridernotes.common.topic.TopicFolderTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TopicFolderTreeTest {
    private val source = TopicFolderNode("source", "Audio", null, 0)
    private val child = TopicFolderNode("child", "Books", "source", 1)
    private val grandchild = TopicFolderNode("grandchild", "Highlights", "child", 0)
    private val destination = TopicFolderNode("destination", "Archive", null, 1)
    private val folders = listOf(source, child, grandchild, destination)

    @Test
    fun movingOnlyReparentsTheSelectedFolder() {
        val result = TopicFolderTree.transfer(folders, "source", "destination", copy = false) {
            error("A move must preserve every ID")
        }

        assertEquals(listOf(source.copy(parentId = "destination"), child, grandchild, destination), result.folders)
        assertEquals("source", result.resultFolderId)
        assertEquals("Folder moved from Topics / Audio to Topics / Archive / Audio", result.summary)
    }

    @Test
    fun copyingCreatesAnIndependentHierarchyAndKeepsTheOriginal() {
        val ids = listOf("new-source", "new-child", "new-grandchild").iterator()
        val result = TopicFolderTree.transfer(folders, "source", "destination", copy = true, ids::next)

        assertEquals(folders, result.folders.take(folders.size))
        assertEquals(
            listOf(
                source.copy(id = "new-source", parentId = "destination"),
                child.copy(id = "new-child", parentId = "new-source"),
                grandchild.copy(id = "new-grandchild", parentId = "new-child")
            ),
            result.folders.drop(folders.size)
        )
        assertEquals("Folder copied from Topics / Audio to Topics / Archive / Audio", result.summary)
    }

    @Test
    fun destinationValidationPreventsCyclesCollisionsAndNoOpMoves() {
        for (copy in listOf(false, true)) {
            assertNotNull(TopicFolderTree.destinationError(folders, "source", "source", copy))
            assertNotNull(TopicFolderTree.destinationError(folders, "source", "grandchild", copy))
            assertNotNull(TopicFolderTree.destinationError(folders, "source", "deleted", copy))
            val duplicate = TopicFolderNode("other", " audio ", "destination", 0)
            assertNotNull(TopicFolderTree.destinationError(folders + duplicate, "source", "destination", copy))
            assertNull(TopicFolderTree.destinationError(folders, "child", null, copy))
        }
        assertNotNull(TopicFolderTree.destinationError(folders, "source", null, copy = false))
    }

    @Test
    fun concurrentInvalidParentsHaveDeterministicRecoveryRoots() {
        val merged = listOf(
            source.copy(parentId = child.id), child, grandchild,
            destination.copy(parentId = "deleted")
        )
        val expected = setOf(child.id, destination.id)

        assertEquals(expected, TopicFolderTree.displacedRoots(merged))
        assertEquals(expected, TopicFolderTree.displacedRoots(merged.reversed()))
        assertEquals(emptySet<String>(), TopicFolderTree.displacedRoots(folders))
    }
}
