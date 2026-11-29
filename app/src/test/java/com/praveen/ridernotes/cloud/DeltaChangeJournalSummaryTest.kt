package com.praveen.ridernotes.cloud

import org.junit.Assert.assertEquals
import org.junit.Test

class DeltaChangeJournalSummaryTest {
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
