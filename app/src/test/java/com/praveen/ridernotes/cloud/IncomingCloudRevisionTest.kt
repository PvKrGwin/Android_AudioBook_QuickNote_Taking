package com.praveen.ridernotes.cloud

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IncomingCloudRevisionTest {
    @get:Rule val folder = TemporaryFolder()

    private val pcRecording = DeltaChangeJournal.Entry(
        DeltaEntityRevision(
            entityId = "recording-audio:RiderPCRecording_1234",
            kind = DeltaEntityKind.RECORDING_AUDIO,
            revisionId = "new-recording",
            parentRevisionId = null,
            modifiedAtEpochMs = 1234L,
            deviceId = "pc",
            deviceName = "Windows",
            deviceType = "WINDOWS_PC",
            operation = DeltaOperation.UPSERT,
            relativePath = "recordings/RiderPCRecording_1234.wav",
            sizeBytes = 10L,
            sha256 = "new-recording-content"
        ),
        pendingUpload = false
    )

    @Test
    fun newerVersionRejectsThePreviousIndexAndPreviewsNewPcAudioWhenItsIndexArrives() {
        val previousIndex = DeltaChangeJournal.encode(emptyList())
        val newIndex = DeltaChangeJournal.encode(listOf(pcRecording))
        val newHash = DeltaContentHash.sha256(newIndex)

        assertThrows(CloudRevisionNotReady::class.java) {
            DeltaCloudTransport.parsePublishedIndex(previousIndex, newHash)
        }

        val matching = DeltaCloudTransport.parsePublishedIndex(newIndex, newHash)
        assertEquals(listOf(pcRecording), PendingChangeSummaryBuilder.incomingEntries(emptyList(), matching))
        assertEquals(emptyList<DeltaChangeJournal.Entry>(), PendingChangeSummaryBuilder.incomingEntries(matching, matching))
    }

    @Test
    fun downloadedRecordingMustMatchBothPublishedSizeAndChecksum() {
        val audio = "correct WAV".toByteArray()
        val revision = pcRecording.revision.copy(
            sizeBytes = audio.size.toLong(),
            sha256 = DeltaContentHash.sha256("correct WAV")
        )
        val output = ByteArrayOutputStream()

        assertTrue(DeltaCloudTransport.copyMatchingObject(audio.inputStream(), output, revision))
        assertArrayEquals(audio, output.toByteArray())
        assertFalse(DeltaCloudTransport.copyMatchingObject(
            "changed WAV".byteInputStream(), ByteArrayOutputStream(), revision
        ))
        assertFalse(DeltaCloudTransport.copyMatchingObject(
            audio.inputStream(), ByteArrayOutputStream(), revision.copy(sizeBytes = revision.sizeBytes!! + 1)
        ))
    }

    @Test
    fun publishedPcTextNoteMarkerIsRebuiltWithoutAnyCloudOrPhoneCopy() {
        val marker = pcRecording.revision.copy(
            entityId = "recording-audio:RiderTextNote_1796514862758_96413278",
            relativePath = "recordings/RiderTextNote_1796514862758_96413278.m4a",
            sizeBytes = 0L,
            sha256 = DeltaContentHash.sha256("")
        )
        val target = folder.newFile("typed-note.m4a").apply { writeText("stale") }

        assertTrue(DeltaCloudTransport.restoreRecordingLocally(target, marker, local = null))
        assertEquals(0L, target.length())
        assertFalse(DeltaCloudTransport.restoreRecordingLocally(target, marker.copy(sha256 = "wrong"), null))
        assertFalse(DeltaCloudTransport.restoreRecordingLocally(
            target, marker.copy(relativePath = pcRecording.revision.relativePath), null
        ))
    }

    @Test
    fun phoneReusesOnlyMatchingLocalAudioWhenPreparingTheCloudMerge() {
        val local = folder.newFile("local.wav").apply { writeText("correct WAV") }
        val target = folder.newFile("staged.wav").apply { writeText("checkpoint version") }
        val revision = pcRecording.revision.copy(
            sizeBytes = local.length(), sha256 = DeltaContentHash.sha256(local)
        )

        assertTrue(DeltaCloudTransport.restoreRecordingLocally(target, revision, local))
        assertArrayEquals(local.readBytes(), target.readBytes())
        local.writeText("changed WAV")
        assertEquals(revision.sizeBytes, local.length())
        assertFalse(DeltaCloudTransport.restoreRecordingLocally(target, revision, local))
        assertEquals("correct WAV", target.readText())
    }

    @Test
    fun phoneReusesOnlyChecksumMatchingTextNoteMetadata() {
        val text = """{"title":"Test note","typedNote":"No recording"}"""
        val local = folder.newFile("local.json").apply { writeText(text) }
        val target = folder.newFile("staged.json").apply { writeText("old checkpoint metadata") }
        val revision = pcRecording.revision.copy(
            entityId = "recording-metadata:RiderTextNote_1234",
            kind = DeltaEntityKind.RECORDING_METADATA,
            relativePath = "recordings/RiderTextNote_1234.json",
            sizeBytes = local.length(),
            sha256 = DeltaContentHash.sha256(local)
        )

        assertTrue(DeltaCloudTransport.restoreFileLocally(target, revision, local))
        assertEquals(text, target.readText())
        local.writeText(text.replace("Test note", "Edit note"))
        assertEquals(revision.sizeBytes, local.length())
        assertFalse(DeltaCloudTransport.restoreFileLocally(target, revision, local))
        assertEquals(text, target.readText())
    }

    @Test
    fun malformedLegacyIndexDoesNotTurnIntoAnEmptyPreview() {
        assertThrows(CloudRevisionNotReady::class.java) {
            DeltaCloudTransport.parsePublishedIndex("""{"entries":[{}]}""", expectedHash = null)
        }
    }
}
