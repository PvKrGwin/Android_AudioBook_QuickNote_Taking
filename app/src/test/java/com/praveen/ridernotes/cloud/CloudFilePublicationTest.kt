package com.praveen.ridernotes.cloud

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CloudFilePublicationTest {
    @Test
    fun quotaDuringLaterPromotionRestoresEveryPreviousCanonicalFile() {
        val cloud = FakeDocuments()
        val failure = IOException("storageQuotaExceeded")

        val thrown = assertThrows(IOException::class.java) {
            promoteVerifiedCloudFiles(
                cloud.publication,
                rename = { document, name ->
                    if (document == "new-state" && name == "state") throw failure
                    cloud.rename(document, name)
                },
                delete = cloud::delete,
                verifyName = cloud::verify
            )
        }

        assertEquals(failure, thrown)
        assertEquals("index", cloud.names["old-index"])
        assertEquals("state", cloud.names["old-state"])
        assertNull(cloud.names["new-index"])
        assertEquals("pending-state", cloud.names["new-state"])
    }

    @Test
    fun verifiedPromotionClearsOnlyItsPrecedingCopies() {
        val cloud = FakeDocuments()
        promoteVerifiedCloudFiles(cloud.publication, cloud::rename, cloud::delete, cloud::verify)
        assertEquals(mapOf("new-index" to "index", "new-state" to "state"), cloud.names)
    }

    @Test
    fun checkpointCompactionKeepsCopiedContentAndUnprovenOrphans() {
        val original = objectRevision("original", "first", "one.pdf", "shared")
        val orphan = objectRevision("orphan", "old", "orphan.pdf", "orphan")
        val deleteOriginal = original.copy(
            revisionId = "deleted",
            parentRevisionId = original.revisionId,
            operation = DeltaOperation.DELETE,
            sha256 = null
        )
        val copy = objectRevision("copy", "copied", "different-name.pdf", "shared")
        fun entries(vararg revisions: DeltaEntityRevision) =
            revisions.map { DeltaChangeJournal.Entry(it, pendingUpload = false) }

        assertEquals(
            emptySet<String>(),
            DeltaCloudTransport.retiredCheckpointObjectNames(entries(original, orphan), entries(deleteOriginal, copy))
        )
        assertEquals(
            setOf("shared.pdf"),
            DeltaCloudTransport.retiredCheckpointObjectNames(entries(original, orphan), entries(deleteOriginal))
        )
    }

    private fun objectRevision(entity: String, revision: String, name: String, hash: String) =
        DeltaEntityRevision(
            entityId = entity,
            kind = DeltaEntityKind.ATTACHMENT,
            revisionId = revision,
            parentRevisionId = null,
            modifiedAtEpochMs = 1L,
            deviceId = "phone",
            deviceName = "Phone",
            deviceType = "ANDROID",
            operation = DeltaOperation.UPSERT,
            relativePath = "topic_library/attachments/$name",
            sizeBytes = 1L,
            sha256 = hash
        )

    private class FakeDocuments {
        // Document IDs stay stable even when the file is renamed on some providers.
        val names = mutableMapOf(
            "old-index" to "index", "old-state" to "state",
            "new-index" to "pending-index", "new-state" to "pending-state"
        )
        val publication = listOf(
            CloudFilePromotion("index", "previous-index", "new-index", "old-index"),
            CloudFilePromotion("state", "previous-state", "new-state", "old-state")
        )

        fun rename(document: String, name: String): String {
            check(document in names && name !in names.values)
            names[document] = name
            return document
        }

        fun delete(document: String) {
            names.remove(document)
        }

        fun verify(document: String, name: String) {
            check(names[document] == name)
        }
    }
}
