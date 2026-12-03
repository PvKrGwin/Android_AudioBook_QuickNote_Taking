package com.praveen.ridernotes.cloud

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class IncomingCloudRevisionTest {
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
    fun malformedLegacyIndexDoesNotTurnIntoAnEmptyPreview() {
        assertThrows(CloudRevisionNotReady::class.java) {
            DeltaCloudTransport.parsePublishedIndex("""{"entries":[{}]}""", expectedHash = null)
        }
    }
}
