package com.praveen.ridernotes.cloud

import org.junit.Assert.assertEquals
import org.junit.Test

class DeltaChangeJournalSummaryTest {
    @Test
    fun keepBothAcceptsACloudMoveOfAnUnchangedFolder() {
        fun folder(revisionId: String, parentId: String, parentRevisionId: String? = null) =
            DeltaChangeJournal.Entry(
                revision = DeltaEntityRevision(
                    entityId = "topic-group:books",
                    kind = DeltaEntityKind.TOPIC_GROUP,
                    revisionId = revisionId,
                    parentRevisionId = parentRevisionId,
                    modifiedAtEpochMs = 1L,
                    deviceId = "device",
                    deviceName = "Device",
                    deviceType = "ANDROID",
                    operation = DeltaOperation.UPSERT,
                    payloadJson = """{"id":"books","name":"Books","parentId":"$parentId","order":0}"""
                ),
                pendingUpload = false
            )
        val baseline = folder("base", "reading")
        val remote = folder("remote-move", "archive", "base")
        val local = folder("local-move", "favorites", "base").copy(pendingUpload = true)

        assertEquals(setOf("books"), DeltaChangeJournal.cloudMovedGroupIds(listOf(baseline), listOf(remote)))
        assertEquals(emptySet<String>(), DeltaChangeJournal.cloudMovedGroupIds(listOf(local), listOf(remote)))
    }

    @Test
    fun summarySurvivesJournalEncoding() {
        val entry = DeltaChangeJournal.Entry(
            revision = DeltaEntityRevision(
                entityId = "topic-placement:p1",
                kind = DeltaEntityKind.TOPIC_PLACEMENT,
                revisionId = "r1",
                parentRevisionId = "r0",
                modifiedAtEpochMs = 1L,
                deviceId = "phone",
                deviceName = "Phone",
                deviceType = "ANDROID",
                operation = DeltaOperation.UPSERT,
                payloadJson = "{}"
            ),
            pendingUpload = true,
            summary = "Unstarred: Safety"
        )

        val decoded = DeltaChangeJournal.decode(DeltaChangeJournal.encode(listOf(entry)))

        assertEquals("Unstarred: Safety", decoded.single().summary)
    }
}
