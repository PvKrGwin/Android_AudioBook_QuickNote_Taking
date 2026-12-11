package com.praveen.ridernotes.topics

import com.praveen.ridernotes.cloud.DeltaEntityKind
import com.praveen.ridernotes.cloud.DeltaEntityRevision
import com.praveen.ridernotes.cloud.DeltaOperation
import org.junit.Assert.assertEquals
import org.junit.Test

class TopicAttachmentMergeTest {
    @Test
    fun keepBothRecoversOnlyDeletedAttachmentsWithRemainingPlacements() {
        val shared = TopicItem("shared", "ATTACHMENT", "PDF", null, "assets/reference.pdf", 1)
        val removed = shared.copy(id = "removed", target = "assets/removed.pdf")
        val untouched = shared.copy(id = "untouched", target = "assets/untouched.pdf")
        val library = TopicLibrary(
            items = listOf(shared, removed, untouched),
            placements = listOf(
                TopicPlacement("copied", "copy", shared.id, 0),
                TopicPlacement("other", "copy", untouched.id, 1)
            )
        )
        val deleted = DeltaEntityRevision(
            entityId = "attachment:${shared.id}",
            kind = DeltaEntityKind.ATTACHMENT,
            revisionId = "remote-delete",
            parentRevisionId = "common-upload",
            modifiedAtEpochMs = 2,
            deviceId = "pc",
            deviceName = "PC",
            deviceType = "DESKTOP",
            operation = DeltaOperation.DELETE
        )
        val remote = listOf(
            deleted,
            deleted.copy(entityId = "attachment:${removed.id}", revisionId = "orphan-delete"),
            deleted.copy(
                entityId = "attachment:${untouched.id}",
                revisionId = "still-active",
                operation = DeltaOperation.UPSERT
            )
        )

        assertEquals(mapOf(deleted to shared.target), library.retainedAttachmentDeletes(remote))
    }
}
