package com.praveen.ridernotes.desktop

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

    @Test
    fun duplicateNoteTitlesKeepExactIdsAndEditedSections() {
        val first = note("typed", textOnly = true).copy(typedNote = "Before")
        val second = note("audio").copy(transcript = "Before")
        val removed = note("removed")
        val base = snapshot(notes = listOf(first, second, removed))
        val current = base.copy(notes = listOf(
            first.copy(typedNote = "After"),
            second.copy(transcript = "After")
        ))

        val changes = DesktopChangeSummaryBuilder.build(base, current, includeNavigation = true)
            .noteRows.associateBy { it.entityId }

        assertEquals(
            DesktopPendingChangeTarget.Note("typed", DesktopPendingChangeTarget.NoteArea.TYPED_TEXT),
            changes.getValue("note:typed").target
        )
        assertEquals(
            DesktopPendingChangeTarget.Note("audio", DesktopPendingChangeTarget.NoteArea.TRANSCRIPT),
            changes.getValue("note:audio").target
        )
        assertNull(changes.getValue("note:removed").target)
    }

    @Test
    fun newPointsOfEverySupportedTypeKeepTheirExactPlacements() {
        val base = snapshot(groups = listOf(DesktopTopicGroup("g", "Before", null, 0)))
        val pointTypes = listOf("TEXT", "LINK", "ATTACHMENT", "RECORDING")
        val items = pointTypes.map { type ->
            DesktopTopicItem(type, type, "Same point title", null, null, 0L)
        }
        val current = base.copy(
            groups = listOf(base.groups.single().copy(name = "After")),
            items = items,
            placements = items.mapIndexed { index, item ->
                DesktopTopicPlacement("placement-${item.id}", "g", item.id, index, false, "WHITE")
            }
        )

        val changes = DesktopChangeSummaryBuilder.build(base, current, includeNavigation = true)
        val rows = changes.topicRows.associateBy { it.entityId }

        pointTypes.forEach { type ->
            assertEquals(
                DesktopPendingChangeTarget.TopicPoint("placement-$type"),
                rows.getValue("topic-item:$type").target
            )
        }
        assertNull(rows.getValue("topic-group:g").target)
        assertTrue(DesktopChangeSummaryBuilder.build(base, current).topicRows.all { it.target == null })
    }

    @Test
    fun anExistingPointLinkedOrMovedTargetsTheChangedPlacement() {
        val groups = listOf(
            DesktopTopicGroup("first", "First", null, 0),
            DesktopTopicGroup("second", "Second", null, 1)
        )
        val point = DesktopTopicItem("point", "LINK", "Example", null, "https://example.com", 0L)
        val original = DesktopTopicPlacement("original", "first", "point", 0, false, "WHITE")
        val moved = DesktopTopicPlacement("moved", "first", "point", 1, false, "WHITE")
        val base = snapshot(groups = groups, items = listOf(point), placements = listOf(original, moved))
        val current = base.copy(placements = listOf(
            moved.copy(groupId = "second", important = true),
            original.copy(id = "linked")
        ))

        val rows = DesktopChangeSummaryBuilder.build(base, current, includeNavigation = true)
            .topicRows.associateBy { it.entityId }

        assertEquals(DesktopPendingChangeTarget.TopicPoint("moved"), rows.getValue("topic-placement:moved:move").target)
        assertEquals(DesktopPendingChangeTarget.TopicPoint("moved"), rows.getValue("topic-placement:moved:star").target)
        assertEquals(DesktopPendingChangeTarget.TopicPoint("linked"), rows.getValue("topic-placement:linked").target)
        assertNull(rows.getValue("topic-placement:original").target)
    }

    @Test
    fun topicOnlyRecordingChangesOpenTheLinkedPoint() {
        val topicOnlyNote = note("audio").copy(topicOnly = true)
        val base = snapshot()
        val current = base.copy(
            notes = listOf(topicOnlyNote),
            groups = listOf(DesktopTopicGroup("folder", "Folder", null, 0)),
            items = listOf(DesktopTopicItem("clip", "RECORDING", "Clip", null, "audio.m4a", 0L)),
            placements = listOf(DesktopTopicPlacement("clip-location", "folder", "clip", 0, false, "WHITE"))
        )

        val change = DesktopChangeSummaryBuilder.build(base, current, includeNavigation = true).noteRows.single()

        assertEquals(DesktopPendingChangeTarget.TopicPoint("clip-location"), change.target)
    }

    @Test
    fun receivedChangesKeepTargetsAcrossRestartAndMetadataOnlyReload() {
        val directory = createTempDirectory("applied-changes").toFile()
        try {
            val marker = File(directory, "last-applied-changes.json")
            val base = snapshot().copy(sourceZip = File(directory, "Cloud1.zip"))
            val accepted = base.copy(
                notes = listOf(note("received-note", textOnly = true)),
                groups = listOf(DesktopTopicGroup("g", "Folder", null, 0)),
                items = listOf(DesktopTopicItem("i", "TEXT", "Received point", null, null, 1L)),
                placements = listOf(DesktopTopicPlacement("p", "g", "i", 0, false, "WHITE")),
                sourceZipLastModified = 1L
            )
            val store = DesktopAppliedChanges(marker)
            val applied = assertNotNull(store.afterAccept(base, accepted, null))
            assertTrue(applied.recent)
            assertEquals(DesktopPendingChangeTarget.Note("received-note", DesktopPendingChangeTarget.NoteArea.TYPED_TEXT),
                applied.summary.noteRows.single().target)
            assertEquals(DesktopPendingChangeTarget.TopicPoint("p"),
                applied.summary.topicRows.single { it.entityId == "topic-item:i" }.target)
            assertEquals(applied, DesktopAppliedChanges(marker).read(accepted))
            assertNull(store.read(accepted.copy(sourceZip = File(directory, "Different.zip"))))

            val metadataOnly = accepted.copy(sourceZipLastModified = 2L)
            assertFalse(assertNotNull(store.read(metadataOnly)).recent)
            assertEquals(applied, store.afterAccept(accepted, metadataOnly, applied))
            assertEquals(applied, DesktopAppliedChanges(marker).read(metadataOnly))

            val history = applied.copy(recent = false)
            store.save(metadataOnly, history)
            assertEquals(history, DesktopAppliedChanges(marker).read(metadataOnly))

            val nextUpdate = metadataOnly.copy(
                notes = metadataOnly.notes + note("newer-note"),
                sourceZipLastModified = 3L
            )
            val newest = assertNotNull(store.afterAccept(metadataOnly, nextUpdate, history))
            assertTrue(newest.recent)
            assertEquals(listOf("note:newer-note"), newest.summary.noteRows.map { it.entityId })
            assertTrue(newest.summary.topicRows.isEmpty())
            assertEquals(newest, DesktopAppliedChanges(marker).read(nextUpdate))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun legacyLastAppliedRowsRemainReadableWithoutNavigation() {
        val directory = createTempDirectory("applied-changes-legacy").toFile()
        try {
            val marker = File(directory, "last-applied-changes.json")
            marker.writeText("""{"notes":["Added a note"],"topics":[]}""")
            val applied = assertNotNull(DesktopAppliedChanges(marker).read(snapshot()))
            assertFalse(applied.recent)
            assertEquals(listOf("Added a note"), applied.summary.notes)
            assertNull(applied.summary.noteRows.single().target)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun snapshot(
        notes: List<DesktopNote> = emptyList(),
        groups: List<DesktopTopicGroup> = emptyList(),
        items: List<DesktopTopicItem> = emptyList(),
        placements: List<DesktopTopicPlacement> = emptyList()
    ) = BackupSnapshot(
        sourceZip = File("."),
        extractedRoot = File("."),
        libraryRoot = File("."),
        notes = notes,
        groups = groups,
        items = items,
        placements = placements,
        colorLegend = emptyMap(),
        syncManifest = null,
        sourceZipLastModified = 0L,
        sourceZipLength = 0L
    )

    private fun note(id: String, textOnly: Boolean = false) = DesktopNote(
        id = id,
        title = "Same note title",
        sourceApp = "Standalone",
        module = null,
        chapter = null,
        author = null,
        recordedAtEpochMs = 0L,
        playbackPositionMs = null,
        sourceUrl = null,
        transcriptionStatus = "COMPLETE",
        transcript = null,
        transcriptSegments = emptyList(),
        audioFile = File("$id.m4a"),
        topicOnly = false,
        textOnly = textOnly
    )
}
