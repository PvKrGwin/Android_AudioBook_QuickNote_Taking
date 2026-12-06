package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.PendingDeviceNotice
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertNull

class DesktopPendingDeviceSignalsTest {
    private val pc = "10000000-0000-0000-0000-000000000001"
    private val phone = "10000000-0000-0000-0000-000000000002"
    private val laptop = "10000000-0000-0000-0000-000000000003"

    @Test
    fun twoDevicesCanAdvertiseTheirOwnPendingChangesAndSeeEachOtherWithoutTouchingBackup() {
        val temp = createTempDirectory("rider-device-notices-").toFile()
        try {
            val cloud = File(temp, "cloud").apply { mkdirs() }
            val backup = File(cloud, "backup.zip").apply { writeText("original backup") }
            val state = File(cloud, SyncManifestCodec.SIBLING_FILE_NAME).apply { writeText("original revision") }
            val a = DesktopPendingDeviceSignals(File(temp, "cache-a"), pc, "Office PC") { true }
            val b = DesktopPendingDeviceSignals(File(temp, "cache-b"), laptop, "Home laptop") { true }

            assertTrue(a.exchange(backup, true).notices.isEmpty())
            val second = b.exchange(backup, true)
            assertEquals(listOf(pc), second.notices.map { it.deviceId })
            assertEquals(listOf(pc), second.newEpisodes.map { it.deviceId })
            val first = a.exchange(backup, true)
            assertEquals(listOf(laptop), first.notices.map { it.deviceId })
            assertTrue(a.exchange(backup, true).newEpisodes.isEmpty())
            assertTrue(b.exchange(backup, true).newEpisodes.isEmpty())

            assertEquals("original backup", backup.readText())
            assertEquals("original revision", state.readText())

            // A successful local sync clears A's notice without clearing B's changes.
            assertEquals(listOf(laptop), a.exchange(backup, false).notices.map { it.deviceId })
            assertTrue(b.exchange(backup, true).notices.isEmpty())

            a.exchange(backup, true)
            assertEquals(listOf(pc), b.exchange(backup, true).newEpisodes.map { it.deviceId })
            val restarted = DesktopPendingDeviceSignals(File(temp, "cache-b"), laptop, "Home laptop") { true }
            assertEquals(listOf(pc), restarted.exchange(backup, true).notices.map { it.deviceId })
            assertTrue(restarted.exchange(backup, true).newEpisodes.isEmpty())
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun staleOrTemporarilyMissingSidecarsDoNotResurrectClearedEpisodes() {
        val pending = assertNotNull(PendingDeviceNotice.transition(null, phone, "Phone", "ANDROID", true, 10L))
        val clear = assertNotNull(PendingDeviceNotice.transition(pending, phone, "Phone", "ANDROID", false, 20L))
        assertEquals(pending.episodeId, clear.episodeId)
        assertFalse(clear.pending)
        assertEquals(listOf(clear), PendingDeviceNotice.mergeKnown(listOf(clear), listOf(pending)))
        assertEquals(listOf(pending), PendingDeviceNotice.mergeKnown(listOf(pending), emptyList()))
        assertTrue(PendingDeviceNotice.pendingOthers(listOf(clear), pc).isEmpty())
        assertNull(PendingDeviceNotice.decode(pending.encode(), "RiderNotes_Sync_State.json"))
        assertEquals(pending, PendingDeviceNotice.decode(pending.encode(), pending.fileName))
        assertNull(PendingDeviceNotice.transition(null, pc, "PC", "WINDOWS_PC", false))
    }

    @Test
    fun explicitlyPendingProviderManifestKeepsNoticeUntilProviderCatchesUp() {
        val temp = createTempDirectory("rider-provider-notice-").toFile()
        try {
            val backup = File(temp, "backup.zip").apply { writeText("unchanged") }
            var providerReady = false
            val signals = DesktopPendingDeviceSignals(File(temp, "cache"), pc, "PC") { providerReady }
            val observer = DesktopPendingDeviceSignals(File(temp, "other-cache"), laptop, "Laptop") { true }

            signals.exchange(backup, true)
            assertEquals(listOf(pc), observer.exchange(backup, false).notices.map { it.deviceId })
            signals.exchange(backup, false)
            assertEquals(listOf(pc), observer.exchange(backup, false).notices.map { it.deviceId })
            providerReady = true
            signals.exchange(backup, false)
            assertTrue(observer.exchange(backup, false).notices.isEmpty())
            assertEquals("unchanged", backup.readText())
        } finally {
            temp.deleteRecursively()
        }
    }
}
