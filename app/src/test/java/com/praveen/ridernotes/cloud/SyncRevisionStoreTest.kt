package com.praveen.ridernotes.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncRevisionStoreTest {
    @Test
    fun clearsDirtyWhenUploadedRevisionIsStillCurrent() {
        assertTrue(
            SyncRevisionStore.shouldClearDirtyAfterUpload(
                dirty = true,
                pendingRevisionId = "revision-a",
                uploadedRevisionId = "revision-a"
            )
        )
    }

    @Test
    fun keepsDirtyWhenTranscriptionCreatesNewerChangeDuringUpload() {
        assertFalse(
            SyncRevisionStore.shouldClearDirtyAfterUpload(
                dirty = true,
                pendingRevisionId = null,
                uploadedRevisionId = "revision-a"
            )
        )
    }

    @Test
    fun keepsDirtyWhenAnotherRevisionReplacesUploadedRevision() {
        assertFalse(
            SyncRevisionStore.shouldClearDirtyAfterUpload(
                dirty = true,
                pendingRevisionId = "revision-b",
                uploadedRevisionId = "revision-a"
            )
        )
    }

    @Test
    fun keepsDirtyWhenUnpublishedDeltasRemainEvenWithMatchingPreparedRevision() {
        assertFalse(
            SyncRevisionStore.shouldClearDirtyAfterUpload(
                dirty = true,
                pendingRevisionId = "revision-a",
                uploadedRevisionId = "revision-a",
                hasPendingDeltas = true
            )
        )
    }

    @Test
    fun cleanPhoneRemainsSynced() {
        assertTrue(
            SyncRevisionStore.shouldClearDirtyAfterUpload(
                dirty = false,
                pendingRevisionId = null,
                uploadedRevisionId = "revision-a"
            )
        )
    }

    @Test
    fun newerOtherDeviceRevisionBlocksAWrite() {
        assertTrue(
            SyncRevisionStore.shouldBlockForRemote(
                remoteRevisionId = "cloud-new",
                lastSyncedRevisionId = "cloud-old",
                remoteDeviceId = "pc",
                localDeviceId = "phone",
                localDirty = false,
                localParentRevisionId = null
            )
        )
    }

    @Test
    fun resolvedKeepLocalRevisionDoesNotBlockDeferredWriteAgain() {
        assertFalse(
            SyncRevisionStore.shouldBlockForRemote(
                remoteRevisionId = "cloud-new",
                lastSyncedRevisionId = "cloud-old",
                remoteDeviceId = "pc",
                localDeviceId = "phone",
                localDirty = true,
                localParentRevisionId = "cloud-new"
            )
        )
    }

    @Test
    fun unresolvedRemoteStillBlocksWithDraftPreparedByOlderApp() {
        assertTrue(
            SyncRevisionStore.shouldBlockForRemote(
                remoteRevisionId = "cloud-new",
                lastSyncedRevisionId = "cloud-old",
                remoteDeviceId = "pc",
                localDeviceId = "phone",
                localDirty = true,
                localParentRevisionId = "cloud-new",
                pendingRemoteRevisionId = "cloud-new"
            )
        )
    }

    @Test
    fun verifiedSyncedCloudHeadClearsSupersededReview() {
        assertNull(
            SyncRevisionStore.pendingRemoteForObservedRevision(
                remote = cloudRevision("cloud-synced"),
                pending = cloudRevision("cloud-removed"),
                lastSyncedRevisionId = "cloud-synced",
                localDeviceId = "phone",
                localDirty = true,
                localParentRevisionId = "cloud-synced"
            )
        )
    }

    @Test
    fun verifiedPhoneUploadClearsSupersededReview() {
        assertNull(
            SyncRevisionStore.pendingRemoteForObservedRevision(
                remote = cloudRevision("phone-uploaded", "phone"),
                pending = cloudRevision("cloud-removed"),
                lastSyncedRevisionId = "cloud-synced",
                localDeviceId = "phone",
                localDirty = true,
                localParentRevisionId = "cloud-synced"
            )
        )
    }

    @Test
    fun verifiedSuccessorReplacesOlderUnresolvedReview() {
        val successor = cloudRevision("cloud-successor")
        assertEquals(
            successor,
            SyncRevisionStore.pendingRemoteForObservedRevision(
                remote = successor,
                pending = cloudRevision("cloud-old-review"),
                lastSyncedRevisionId = "cloud-synced",
                localDeviceId = "phone",
                localDirty = true,
                localParentRevisionId = "cloud-synced"
            )
        )
    }

    private fun cloudRevision(id: String, device: String = "pc") = CloudRevision(
        revisionId = id,
        parentRevisionId = null,
        modifiedAtEpochMs = 0L,
        deviceId = device,
        deviceName = device,
        deviceType = if (device == "pc") "WINDOWS" else "ANDROID"
    )
}
