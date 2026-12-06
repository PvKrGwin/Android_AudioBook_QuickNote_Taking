package com.praveen.ridernotes.cloud

import com.praveen.ridernotes.common.PendingDeviceNotice
import org.junit.Assert.*
import org.junit.Test

class PendingDeviceNoticePolicyTest {
    private val phone = "10000000-0000-0000-0000-000000000002"
    private val pc = "10000000-0000-0000-0000-000000000001"

    @Test
    fun directWriterUsesExactlyOneStatusForBothCloudsIncludingClears() {
        val pending = requireNotNull(PendingDeviceNotice.desiredOwnStatus(
            emptyList(), phone, "Phone", "ANDROID", true, 10L
        ))
        // C1 already contains the status; C2 is temporarily unavailable.
        assertFalse(PendingDeviceNotice.shouldWrite(pending, pending))
        assertTrue(PendingDeviceNotice.shouldWrite(null, pending))
        val retry = PendingDeviceNotice.desiredOwnStatus(
            listOf(pending), phone, "Phone", "ANDROID", true, 20L
        )
        assertEquals(pending, retry)

        val clear = requireNotNull(PendingDeviceNotice.desiredOwnStatus(
            listOf(pending), phone, "Phone", "ANDROID", false, 30L
        ))
        assertFalse(clear.pending)
        assertEquals(pending.episodeId, clear.episodeId)
        assertTrue(PendingDeviceNotice.shouldWrite(pending, clear))
        assertFalse(PendingDeviceNotice.shouldWrite(clear, pending))
        assertEquals(clear, PendingDeviceNotice.desiredOwnStatus(
            listOf(pending, clear), phone, "Phone", "ANDROID", false, 40L
        ))
        val next = requireNotNull(PendingDeviceNotice.desiredOwnStatus(
            listOf(clear, pending), phone, "Phone", "ANDROID", true, 50L
        ))
        assertTrue(next.pending)
        assertNotEquals(clear.episodeId, next.episodeId)
    }

    @Test
    fun newerClearOnEitherCloudSuppressesOldPendingAndNotificationsAreDeduplicated() {
        val pending = requireNotNull(PendingDeviceNotice.desiredOwnStatus(
            emptyList(), pc, "PC", "WINDOWS_PC", true, 10L
        ))
        val clear = requireNotNull(PendingDeviceNotice.desiredOwnStatus(
            listOf(pending), pc, "PC", "WINDOWS_PC", false, 20L
        ))
        val observed = PendingDeviceNotice.mergeKnown(listOf(pending), listOf(pending))
        assertEquals(listOf(pending), PendingDeviceNotice.pendingOthers(observed, phone))
        assertTrue(PendingDeviceNotice.newEpisodes(listOf(pending), observed).isEmpty())
        assertTrue(PendingDeviceNotice.pendingOthers(
            PendingDeviceNotice.mergeKnown(observed, listOf(clear)), phone
        ).isEmpty())
        assertTrue(PendingDeviceNotice.pendingOthers(
            PendingDeviceNotice.mergeKnown(listOf(clear), listOf(pending)), phone
        ).isEmpty())
    }

    @Test
    fun ownStatusIsPublishedEvenWhenOptionalRelayIsDisabled() {
        val own = requireNotNull(PendingDeviceNotice.desiredOwnStatus(
            emptyList(), phone, "Phone", "ANDROID", true, 10L
        ))
        val peer = requireNotNull(PendingDeviceNotice.desiredOwnStatus(
            emptyList(), pc, "PC", "WINDOWS_PC", true, 11L
        ))
        assertEquals(listOf(own), PendingDeviceNotice.secondaryTargets(
            listOf(own, peer), own, false, phone
        ))
        assertEquals(listOf(peer, own), PendingDeviceNotice.secondaryTargets(
            listOf(own, peer), own, true, phone
        ))
    }
}
