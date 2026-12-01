package com.praveen.ridernotes.cloud

import org.junit.Assert.assertEquals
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
    fun malformedLegacyIndexDoesNotTurnIntoAnEmptyPreview() {
        assertThrows(CloudRevisionNotReady::class.java) {
            DeltaCloudTransport.parsePublishedIndex("""{"entries":[{}]}""", expectedHash = null)
        }
    }
}
