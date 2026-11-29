package com.praveen.ridernotes.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class DesktopChangeSummaryTest {
    @Test
    fun describesFolderAndStarChanges() {
        val root = File(".")
        val base = BackupSnapshot(
            sourceZip = root, extractedRoot = root, libraryRoot = root,
            notes = emptyList(),
            groups = listOf(DesktopTopicGroup("g", "Old", null, 0)),
            items = listOf(DesktopTopicItem("i", "TEXT", "Safety", null, null, 1L, null, null)),
            placements = listOf(DesktopTopicPlacement("p", "g", "i", 0, false, "WHITE")),
            colorLegend = emptyMap(), syncManifest = null,
            sourceZipLastModified = 0L, sourceZipLength = 0L
        )
        val current = base.copy(
            groups = listOf(base.groups.single().copy(name = "New")),
            placements = listOf(base.placements.single().copy(important = true))
        )

        val summary = DesktopChangeSummaryBuilder.build(base, current)

        assertTrue(summary.topics.any { it.contains("Folder renamed: Old → New") })
        assertTrue(summary.topics.any { it.contains("Starred: Safety") })
    }
}
