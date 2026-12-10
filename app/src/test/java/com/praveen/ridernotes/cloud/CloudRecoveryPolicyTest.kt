package com.praveen.ridernotes.cloud

import com.praveen.ridernotes.common.CloudRepairRequest
import com.praveen.ridernotes.common.PendingDeviceNotice
import org.junit.Assert.*
import org.junit.Test

class CloudRecoveryPolicyTest {
    private val phone = "10000000-0000-0000-0000-000000000002"
    private val pc = "10000000-0000-0000-0000-000000000001"
    private val hash = "ab".repeat(32)

    @Test
    fun requestsAreUniquePerDeviceFileAndRetryWindow() {
        val a = CloudRepairRequest.create(phone, "revision", "recordings/a.json", hash, 10L, 1000L)
        val same = CloudRepairRequest.create(phone, "revision", "recordings/a.json", hash, 10L, 2000L)
        val b = CloudRepairRequest.create(phone, "revision", "recordings/b.json", hash, 10L, 1000L)
        val other = CloudRepairRequest.create(pc, "revision", "recordings/a.json", hash, 10L, 1000L)
        val retry = CloudRepairRequest.create(phone, "revision", "recordings/a.json", hash, 10L,
            CloudRepairRequest.RETRY_INTERVAL_MS + 1000L)
        assertEquals(a.requestId, same.requestId)
        assertNotEquals(a.requestId, b.requestId)
        assertNotEquals(a.requestId, other.requestId)
        assertNotEquals(a.requestId, retry.requestId)
        assertEquals(a, CloudRepairRequest.decode(a.encode(), a.fileName, 1000L))
        assertNull(CloudRepairRequest.decode(a.encode(), b.fileName, 1000L))
        assertNull(CloudRepairRequest.decode(a.encode(), a.fileName, CloudRepairRequest.MAX_AGE_MS + 2000L))
        assertFalse(CloudRepairRequest.validPath("recordings/../secret"))
        assertFalse(CloudRepairRequest.validPath("/absolute/path"))
        assertTrue(a.matches("revision", "recordings/a.json", hash, 10L))
        assertFalse(a.matches("different", "recordings/a.json", hash, 10L))
        assertFalse(a.matches("revision", "recordings/a.json", hash, 11L))
        assertFalse(a.acknowledged(null))
        assertTrue(a.acknowledged(a.response(pc)))
        assertFalse(a.acknowledged(b.response(pc)))
    }

    @Test
    fun mirrorFailureStaysPendingAndHeartbeatDoesNotCreateAnotherEpisode() {
        val state = PendingDeviceNotice.statusFor(false, false, false, true, false)
        assertEquals("MIRROR_PENDING", state)
        val pending = requireNotNull(PendingDeviceNotice.detailedStatus(
            emptyList(), phone, "Phone", "ANDROID", state, 1000L
        ))
        assertTrue(pending.pending)
        val failed = requireNotNull(PendingDeviceNotice.detailedStatus(
            listOf(pending), phone, "Phone", "ANDROID", "STORAGE_FULL", 2000L
        ))
        assertEquals(pending.episodeId, failed.episodeId)
        val heartbeat = requireNotNull(PendingDeviceNotice.detailedStatus(
            listOf(failed), phone, "Phone", "ANDROID", "STORAGE_FULL",
            2000L + PendingDeviceNotice.HEARTBEAT_MS
        ))
        assertEquals(pending.episodeId, heartbeat.episodeId)
        assertTrue(PendingDeviceNotice.newEpisodes(listOf(failed), listOf(heartbeat)).isEmpty())
        assertFalse(heartbeat.isStale(heartbeat.reportedAtEpochMs))
        assertTrue(heartbeat.isStale(heartbeat.reportedAtEpochMs + PendingDeviceNotice.STALE_AFTER_MS))
        assertTrue(heartbeat.statusLabel(heartbeat.reportedAtEpochMs + PendingDeviceNotice.STALE_AFTER_MS)
            .contains("last reported"))
        assertEquals(listOf(heartbeat), PendingDeviceNotice.pendingOthers(listOf(heartbeat), pc))
        val clear = requireNotNull(PendingDeviceNotice.detailedStatus(
            listOf(heartbeat), phone, "Phone", "ANDROID", "SYNCED", heartbeat.reportedAtEpochMs + 1
        ))
        assertFalse(clear.pending)
        assertEquals(pending.episodeId, clear.episodeId)
        assertEquals(clear, PendingDeviceNotice.decode(clear.encode(), clear.fileName))
        assertEquals(listOf(clear), PendingDeviceNotice.mergeDestinations(listOf(listOf(heartbeat), listOf(clear))))
        val next = requireNotNull(PendingDeviceNotice.detailedStatus(
            listOf(clear), phone, "Phone", "ANDROID", "PENDING", clear.reportedAtEpochMs + 1
        ))
        assertNotEquals(clear.episodeId, next.episodeId)
    }

    @Test
    fun retiredFolderDoesNotMaskStillLinkedDeviceOnOtherCloud() {
        val active = requireNotNull(PendingDeviceNotice.detailedStatus(
            emptyList(), phone, "Phone", "ANDROID", "PENDING", 1000L
        ))
        val retired = PendingDeviceNotice.retire(active, 2000L)
        assertFalse(retired.pending)
        assertEquals("DETACHED", retired.state)
        assertTrue(PendingDeviceNotice.visibleOthers(listOf(retired), pc).isEmpty())
        assertEquals(listOf(active), PendingDeviceNotice.mergeDestinations(listOf(listOf(active), listOf(retired))))
        assertEquals(listOf(retired), PendingDeviceNotice.mergeKnown(listOf(active), listOf(retired)))
    }
}
