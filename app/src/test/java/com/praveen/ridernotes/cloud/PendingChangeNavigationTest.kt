package com.praveen.ridernotes.cloud

import com.praveen.ridernotes.recording.SavedVoiceNote
import com.praveen.ridernotes.topics.TopicGroup
import com.praveen.ridernotes.topics.TopicItem
import com.praveen.ridernotes.topics.TopicLibrary
import com.praveen.ridernotes.topics.TopicLibraryRepository
import com.praveen.ridernotes.topics.TopicPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class PendingChangeNavigationTest {
    @Test
    fun duplicateNoteTitlesKeepSeparateExactTargets() {
        val changes = PendingChangeSummaryBuilder.summarizeEntries(
            pending = listOf(
                entry("recording-metadata:first", DeltaEntityKind.RECORDING_METADATA, "Same title"),
                entry("recording-metadata:second", DeltaEntityKind.RECORDING_METADATA, "Same title")
            ),
            notes = listOf(note("first", textOnly = true), note("second")),
            library = TopicLibrary(),
            includeNavigation = true
        )

        assertEquals(listOf("Same title"), changes.notes)
        assertEquals(
            listOf(
                PendingChangeTarget.Note("first.m4a", PendingChangeTarget.NoteArea.TYPED_TEXT),
                PendingChangeTarget.Note("second.m4a", PendingChangeTarget.NoteArea.NOTE)
            ),
            changes.noteRows.map(PendingChangeRow::target)
        )
    }

    @Test
    fun automaticTranscriptAndManualCorrectionTargetTranscript() {
        val changes = PendingChangeSummaryBuilder.summarizeEntries(
            pending = listOf(
                entry("transcript:audio", DeltaEntityKind.TRANSCRIPT),
                entry("recording-metadata:audio", DeltaEntityKind.RECORDING_METADATA, "Transcript corrected · Shared title")
            ),
            notes = listOf(note("audio")),
            library = TopicLibrary(),
            includeNavigation = true
        )
        val transcript = PendingChangeTarget.Note("audio.m4a", PendingChangeTarget.NoteArea.TRANSCRIPT)

        assertEquals(listOf(transcript, transcript), changes.noteRows.map(PendingChangeRow::target))
    }

    @Test
    fun duplicateRecordingBasenamesOnlyAllowExactAudioPath() {
        val changes = PendingChangeSummaryBuilder.summarizeEntries(
            pending = listOf(
                entry("recording-audio:audio", DeltaEntityKind.RECORDING_AUDIO, path = "recordings/audio.wav"),
                entry("recording-metadata:audio", DeltaEntityKind.RECORDING_METADATA, path = "recordings/audio.json")
            ),
            notes = listOf(note("audio"), note("audio").copy(audioFile = File("audio.wav"))),
            library = TopicLibrary(),
            includeNavigation = true
        )

        assertEquals(PendingChangeTarget.Note("audio.wav", PendingChangeTarget.NoteArea.NOTE), changes.noteRows[0].target)
        assertNull(changes.noteRows[1].target)
    }

    @Test
    fun topicRowsUseLivePlacementIdsAndKeepDeletesAsText() {
        val library = TopicLibrary(
            groups = listOf(TopicGroup("folder", "Folder", null, 0)),
            items = listOf(
                item("point"),
                item("attachment", TopicLibraryRepository.TYPE_ATTACHMENT),
                item("recording", TopicLibraryRepository.TYPE_RECORDING, "topic-only.m4a")
            ),
            placements = listOf(
                TopicPlacement("orphaned", "missing-folder", "point", 0),
                TopicPlacement("point-in-folder", "folder", "point", 0),
                TopicPlacement("attachment-in-folder", "folder", "attachment", 1),
                TopicPlacement("recording-in-folder", "folder", "recording", 2)
            )
        )
        val changes = PendingChangeSummaryBuilder.summarizeEntries(
            pending = listOf(
                entry("topic-item:point", DeltaEntityKind.TOPIC_ITEM, "Same title"),
                entry("topic-placement:attachment-in-folder", DeltaEntityKind.TOPIC_PLACEMENT, "Same title"),
                entry("attachment:attachment", DeltaEntityKind.ATTACHMENT),
                entry("topic-placement:orphaned", DeltaEntityKind.TOPIC_PLACEMENT),
                entry("topic-item:recording", DeltaEntityKind.TOPIC_ITEM, operation = DeltaOperation.DELETE),
                entry("topic-group:folder", DeltaEntityKind.TOPIC_GROUP),
                entry("recording-audio:topic-only", DeltaEntityKind.RECORDING_AUDIO)
            ),
            notes = listOf(note("topic-only", topicOnly = true)),
            library = library,
            includeNavigation = true
        )

        assertEquals(
            listOf(
                PendingChangeTarget.TopicPoint("point-in-folder"),
                PendingChangeTarget.TopicPoint("attachment-in-folder"),
                PendingChangeTarget.TopicPoint("attachment-in-folder"),
                null,
                null,
                null
            ),
            changes.topicRows.map(PendingChangeRow::target)
        )
        assertEquals(PendingChangeTarget.TopicPoint("recording-in-folder"), changes.noteRows.single().target)
    }

    @Test
    fun incomingPreviewAndDeletedNoteCannotOpenLocalRecordings() {
        val note = note("audio")
        val incoming = PendingChangeSummaryBuilder.summarizeEntries(
            pending = listOf(entry("recording-audio:audio", DeltaEntityKind.RECORDING_AUDIO)),
            notes = listOf(note),
            library = TopicLibrary()
        )
        val deleted = PendingChangeSummaryBuilder.summarizeEntries(
            pending = listOf(entry("recording-audio:audio", DeltaEntityKind.RECORDING_AUDIO, operation = DeltaOperation.DELETE)),
            notes = listOf(note),
            library = TopicLibrary(),
            includeNavigation = true
        )

        assertNull(incoming.noteRows.single().target)
        assertNull(deleted.noteRows.single().target)
    }

    @Test
    fun lastAppliedSummaryPersistsExactTargetsAndReadsLegacyLabels() {
        val applied = PendingChangeSummary(
            noteRows = listOf(
                PendingChangeRow("transcript:audio", "Updated transcript", PendingChangeTarget.Note("audio.m4a", PendingChangeTarget.NoteArea.TRANSCRIPT)),
                PendingChangeRow("recording-audio:old", "Deleted old recording")
            ),
            topicRows = listOf(PendingChangeRow("point:placed", "Added point", PendingChangeTarget.TopicPoint("placed")))
        )
        assertEquals(applied, PendingChangeSummaryBuilder.decodeApplied(PendingChangeSummaryBuilder.encodeApplied(applied)))
        val legacy = PendingChangeSummaryBuilder.decodeApplied("""{"notes":["Imported note"],"topics":[]}""")
        assertEquals(listOf("Imported note"), legacy?.notes)
        assertNull(legacy?.noteRows?.single()?.target)
    }

    @Test
    fun appliedMergeOmitsRemoteDeletesAndEditsToLocallyKeptEntities() {
        val candidates = listOf(
            entry("topic-item:existing", DeltaEntityKind.TOPIC_ITEM),
            entry("topic-item:new", DeltaEntityKind.TOPIC_ITEM),
            entry("topic-item:deleted", DeltaEntityKind.TOPIC_ITEM, operation = DeltaOperation.DELETE),
            entry("recording-audio:existing", DeltaEntityKind.RECORDING_AUDIO, path = "recordings/existing.m4a"),
            entry("recording-audio:new", DeltaEntityKind.RECORDING_AUDIO, path = "recordings/new.m4a")
        )
        val accepted = PendingChangeSummaryBuilder.changesAcceptedByMerge(
            candidates, TopicLibrary(items = listOf(item("existing")))
        ) { it.relativePath == "recordings/existing.m4a" }

        assertEquals(listOf("topic-item:new", "recording-audio:new"), accepted.map { it.revision.entityId })
    }

    @Test
    fun notesOnlyPcSyncDoesNotListReserializedTopics() {
        val group = entry("topic-group:folder", DeltaEntityKind.TOPIC_GROUP)
            .withPayload("""{"id":"folder","name":"Folder","order":0,"parentId":null}""")
        val point = entry("topic-item:point", DeltaEntityKind.TOPIC_ITEM)
            .withPayload("""{"id":"point","title":"Point","text":"Keep this","target":null}""")
        val placement = entry("topic-placement:placed", DeltaEntityKind.TOPIC_PLACEMENT)
            .withPayload("""{"id":"placed","groupId":"folder","itemId":"point","order":0,"important":false,"color":"WHITE"}""")
        val legend = entry("topic-legend:RED", DeltaEntityKind.TOPIC_LEGEND)
            .withPayload("""{"color":"RED","meaning":"Review"}""")
        val noteMetadata = entry("recording-metadata:video", DeltaEntityKind.RECORDING_METADATA, path = "recordings/video.json")
        val youtube = note("video").copy(sourceApp = "YouTube")
        val editedNote = noteMetadata.fromPc().let { it.copy(revision = it.revision.copy(sha256 = "updated-note")) }
        val pending = PendingChangeSummaryBuilder.incomingEntries(
            listOf(group, point, placement, legend, noteMetadata),
            listOf(
                group.withPayload("""{"order":0,"parentId":null,"name":"Folder","id":"folder"}""").fromPc(),
                point.withPayload("""{"target":null,"text":"Keep this","title":"Point","id":"point"}""").fromPc(),
                placement.withPayload("""{"color":"WHITE","important":false,"order":0,"itemId":"point","groupId":"folder","id":"placed"}""").fromPc(),
                legend.withPayload("""{"meaning":"Review","color":"RED"}""").fromPc(),
                editedNote
            )
        )
        val synced = PendingChangeSummaryBuilder.summarizeEntries(
            pending, listOf(youtube), TopicLibrary(), includeNavigation = true
        )

        assertEquals(listOf(editedNote), pending)
        assertEquals(emptyList<PendingChangeRow>(), synced.topicRows)
        assertEquals(PendingChangeTarget.Note("video.m4a", PendingChangeTarget.NoteArea.NOTE), synced.noteRows.single().target)
    }

    @Test
    fun topicPreviewKeepsContentChangesDeletesAndUnverifiedPayloads() {
        val changed = entry("topic-item:changed", DeltaEntityKind.TOPIC_ITEM)
            .withPayload("""{"id":"changed","text":"Before"}""")
        val deleted = entry("topic-item:deleted", DeltaEntityKind.TOPIC_ITEM)
            .withPayload("""{"id":"deleted","text":"Remove"}""")
        val unverified = entry("topic-item:unverified", DeltaEntityKind.TOPIC_ITEM)
            .withPayload("""{"id":"unverified","text":"Same"}""")
        val attachment = entry("attachment:file", DeltaEntityKind.ATTACHMENT, path = "topic_library/file.json")
            .withPayload("""{"id":"file","text":"Same"}""")
        val remote = listOf(
            changed.withPayload("""{"text":"After","id":"changed"}""").fromPc(),
            deleted.fromPc().let {
                it.copy(revision = it.revision.copy(
                    operation = DeltaOperation.DELETE, payloadJson = null, sizeBytes = null, sha256 = null
                ))
            },
            unverified.withPayload("""{"text":"Same","id":"unverified"}""").fromPc().let {
                it.copy(revision = it.revision.copy(sizeBytes = 1))
            },
            attachment.withPayload("""{"text":"Same","id":"file"}""").fromPc()
        )
        val pending = PendingChangeSummaryBuilder.incomingEntries(listOf(changed, deleted, unverified, attachment), remote)

        assertEquals(remote, pending)
    }

    @Test
    fun incomingFolderTransfersWithoutDeviceSummariesShowBothPaths() {
        val source = folderEntry("source", "Source")
        val destination = folderEntry("destination", "Destination")
        val moved = folderEntry("source", "Source", "destination").let {
            it.copy(revision = it.revision.copy(revisionId = "move", parentRevisionId = source.revision.revisionId))
        }
        val copied = folderEntry("copy", "Reference", "destination", "Topics / Reference")
        val added = folderEntry("separate", "Another folder").let {
            it.copy(revision = it.revision.copy(parentRevisionId = null))
        }
        val changes = PendingChangeSummaryBuilder.incomingEntries(
            listOf(source, destination), listOf(added, moved, copied, destination)
        )

        val summarized = PendingChangeSummaryBuilder.summarizeEntries(changes, emptyList(), TopicLibrary())
        assertEquals(
            listOf(
                "Folder moved from Topics / Source to Topics / Destination / Source\nIncludes subfolders, points, and attachment links.",
                "Folder copied from Topics / Reference to Topics / Destination / Reference\nIncludes subfolders, points, and attachment links.",
                "Folder added: Another folder"
            ),
            summarized.topics
        )
    }

    private fun folderEntry(id: String, name: String, parentId: String? = null, copiedFrom: String? = null): DeltaChangeJournal.Entry {
        val payload = org.json.JSONObject().put("id", id).put("name", name).put("parentId", parentId)
            .put("copiedFromPath", copiedFrom).toString()
        val base = entry("topic-group:$id", DeltaEntityKind.TOPIC_GROUP)
        return base.copy(revision = base.revision.copy(payloadJson = payload, sha256 = DeltaContentHash.sha256(payload)))
    }

    private fun DeltaChangeJournal.Entry.withPayload(payload: String) = copy(revision = revision.copy(
        payloadJson = payload,
        sizeBytes = payload.toByteArray(Charsets.UTF_8).size.toLong(),
        sha256 = DeltaContentHash.sha256(payload)
    ))

    private fun DeltaChangeJournal.Entry.fromPc() = copy(
        revision = revision.copy(
            revisionId = "pc-${revision.revisionId}",
            parentRevisionId = revision.revisionId,
            deviceId = "pc",
            deviceName = "Windows",
            deviceType = "WINDOWS_PC"
        ),
        pendingUpload = false
    )

    private fun entry(
        entityId: String,
        kind: DeltaEntityKind,
        summary: String? = null,
        operation: DeltaOperation = DeltaOperation.UPSERT,
        path: String? = null
    ) = DeltaChangeJournal.Entry(
        revision = DeltaEntityRevision(
            entityId = entityId,
            kind = kind,
            revisionId = entityId,
            parentRevisionId = "previous",
            modifiedAtEpochMs = 0L,
            deviceId = "phone",
            deviceName = "Phone",
            deviceType = "ANDROID",
            operation = operation,
            relativePath = path
        ),
        pendingUpload = true,
        summary = summary
    )

    private fun item(id: String, type: String = TopicLibraryRepository.TYPE_TEXT, target: String? = null) =
        TopicItem(id, type, "Shared title", null, target, 0L)

    private fun note(name: String, textOnly: Boolean = false, topicOnly: Boolean = false) = SavedVoiceNote(
        audioFile = File("$name.m4a"),
        recordedAtEpochMs = 0L,
        title = "Shared title",
        sourceApp = "Standalone",
        module = null,
        chapter = null,
        author = null,
        playbackPositionMs = null,
        sourceUrl = null,
        transcriptionStatus = "COMPLETE",
        transcript = null,
        transcriptSegments = emptyList(),
        topicOnly = topicOnly,
        textOnly = textOnly
    )
}
