package com.praveen.ridernotes.cloud

import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneMediaStorageTest {
    @get:Rule val folder = TemporaryFolder()

    private val current = DeltaEntityRevision(
        entityId = "recording-audio:note",
        kind = DeltaEntityKind.RECORDING_AUDIO,
        revisionId = "local-revision",
        parentRevisionId = null,
        modifiedAtEpochMs = 1,
        deviceId = "phone",
        deviceName = "Android",
        deviceType = "ANDROID",
        operation = DeltaOperation.UPSERT,
        relativePath = "recordings/note.wav",
        sizeBytes = 90,
        sha256 = "current-hash"
    )

    @Test
    fun equivalentPublishedMediaCanBeVerifiedAcrossDevices() {
        val published = DeltaChangeJournal.Entry(current.copy(revisionId = "equivalent-revision"), pendingUpload = false)

        assertTrue(PhoneMediaStorage.matchesPublishedMedia(current, published))
    }

    @Test
    fun pendingAndDeletedMediaAreNotPublishedCopies() {
        assertFalse(PhoneMediaStorage.matchesPublishedMedia(current, null))
        assertFalse(PhoneMediaStorage.matchesPublishedMedia(current, DeltaChangeJournal.Entry(current, pendingUpload = true)))
        assertFalse(PhoneMediaStorage.matchesPublishedMedia(
            current, DeltaChangeJournal.Entry(current.copy(operation = DeltaOperation.DELETE), pendingUpload = false)
        ))
    }

    @Test
    fun matchingAFileRequiresTheSamePathSizeAndContent() {
        val differentCopies = listOf(
            current.copy(relativePath = "recordings/other.wav"),
            current.copy(sizeBytes = 91),
            current.copy(sha256 = "older-hash")
        )

        differentCopies.forEach { different ->
            assertFalse(PhoneMediaStorage.matchesPublishedMedia(current, DeltaChangeJournal.Entry(different, pendingUpload = false)))
        }
    }

    @Test
    fun allLocalReferencesMustDescribeTheSameAlreadyPublishedFile() {
        val shared = DeltaChangeJournal.Entry(current.copy(entityId = "recording-audio:shared"), pendingUpload = false)

        assertTrue(PhoneMediaStorage.matchesLocalReference(current, shared))
        assertFalse(PhoneMediaStorage.matchesLocalReference(current, shared.copy(pendingUpload = true)))
        assertFalse(PhoneMediaStorage.matchesLocalReference(current, shared.copy(revision = shared.revision.copy(sha256 = "new-hash"))))
    }

    @Test
    fun cachedMediaNeedsBothExpectedSizeAndHash() {
        val file = folder.newFile("cached.wav").apply { writeText("good bytes") }
        val revision = current.copy(sha256 = DeltaContentHash.sha256(file), sizeBytes = file.length())
        fun matches(): Boolean = PhoneMediaStorage.matchesLocalMedia(
            file, Files.readAttributes(file.toPath(), BasicFileAttributes::class.java), revision
        )

        assertTrue(matches())
        file.writeText("wrong data")
        assertFalse(matches())
        file.writeText("short")
        assertFalse(matches())
    }
}
