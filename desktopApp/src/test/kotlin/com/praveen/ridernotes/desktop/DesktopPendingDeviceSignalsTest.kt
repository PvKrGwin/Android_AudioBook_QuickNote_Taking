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
    fun mirrorsPhoneAndPcPendingStatesAndClearsIndependentlyWithoutPublishingARevision() {
        val temp = createTempDirectory("rider-two-cloud-notices-").toFile()
        try {
            val cloud1 = File(temp, "cloud1").apply { mkdirs() }
            val cloud2 = File(temp, "cloud2").apply { mkdirs() }
            val primary = File(cloud1, "backup.zip").apply { writeText("primary backup") }
            val secondary = File(cloud2, "backup.zip").apply { writeText("secondary backup") }
            val protectedFiles = listOf(cloud1, cloud2).flatMap { folder ->
                listOf(SyncManifestCodec.SIBLING_FILE_NAME, DesktopDeltaCloudTransport.INDEX_FILE).map { name ->
                    File(folder, name).apply { writeText("${folder.name}:$name") }
                }
            }
            val before = (protectedFiles + primary + secondary).associateWith { it.readText() }
            val signals = DesktopPendingDeviceSignals(File(temp, "cache"), pc, "Office PC") { true }
            val phonePending = assertNotNull(PendingDeviceNotice.transition(null, phone, "Phone", "ANDROID", true, 10L))
            File(cloud1, phonePending.fileName).writeText(phonePending.encode())

            val observation = signals.exchange(primary, true, secondary, mirrorEnabled = true)
            assertEquals(listOf(phone), observation.notices.map { it.deviceId })
            assertEquals(listOf(phone), observation.newEpisodes.map { it.deviceId })
            val pcPending = assertNotNull(readNotice(cloud1, pc))
            assertTrue(pcPending.pending)
            assertEquals(pcPending, readNotice(cloud2, pc))
            assertEquals(phonePending, readNotice(cloud2, phone))

            val phoneClear = assertNotNull(PendingDeviceNotice.transition(phonePending, phone, "Phone", "ANDROID", false, 20L))
            File(cloud1, phoneClear.fileName).writeText(phoneClear.encode())
            assertTrue(signals.exchange(primary, true, secondary, mirrorEnabled = true).notices.isEmpty())
            assertEquals(phoneClear, readNotice(cloud2, phone))
            assertEquals(pcPending, readNotice(cloud2, pc))

            signals.exchange(primary, false, secondary, mirrorEnabled = true)
            val pcClear = assertNotNull(readNotice(cloud1, pc))
            assertFalse(pcClear.pending)
            assertEquals(pcPending.episodeId, pcClear.episodeId)
            assertEquals(pcClear, readNotice(cloud2, pc))
            assertEquals(phoneClear, readNotice(cloud2, phone))
            before.forEach { (file, contents) -> assertEquals(contents, file.readText()) }
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun directBroadcastRetriesAfterCloud2ReturnsAndRelayRespectsAutomaticMirrorToggle() {
        val temp = createTempDirectory("rider-mirror-reconnect-").toFile()
        try {
            val cloud1 = File(temp, "cloud1").apply { mkdirs() }
            val cloud2 = File(temp, "cloud2")
            val primary = File(cloud1, "backup.zip").apply { writeText("primary") }
            val secondary = File(cloud2, "backup.zip")
            val signals = DesktopPendingDeviceSignals(File(temp, "cache"), pc, "PC") { true }

            signals.exchange(primary, true, secondary, mirrorEnabled = true)
            val pending = assertNotNull(readNotice(cloud1, pc))
            assertFalse(cloud2.exists())
            cloud2.mkdirs()
            val phonePending = assertNotNull(PendingDeviceNotice.transition(null, phone, "Phone", "ANDROID", true, 10L))
            File(cloud1, phonePending.fileName).writeText(phonePending.encode())

            // Own notices always go to both configured clouds; relay is optional.
            signals.exchange(primary, true, secondary, mirrorEnabled = false)
            assertEquals(pending, readNotice(cloud2, pc))
            assertNull(readNotice(cloud2, phone))

            signals.exchange(primary, false, secondary, mirrorEnabled = false)
            val clear = assertNotNull(readNotice(cloud1, pc))
            assertFalse(clear.pending)
            assertEquals(clear, readNotice(cloud2, pc))
            assertNull(readNotice(cloud2, phone))

            signals.exchange(primary, false, secondary, mirrorEnabled = true)
            assertEquals(phonePending, readNotice(cloud2, phone))
            assertEquals(clear, readNotice(cloud2, pc))
            assertFalse(secondary.exists(), "advisory mirroring must not create or upload the backup ZIP")
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun mirrorCannotOverwriteANewerClearOrResurrectAnOldPendingEpisode() {
        val temp = createTempDirectory("rider-stale-mirror-").toFile()
        try {
            val cloud1 = File(temp, "cloud1").apply { mkdirs() }
            val cloud2 = File(temp, "cloud2").apply { mkdirs() }
            val primary = File(cloud1, "backup.zip")
            val secondary = File(cloud2, "backup.zip")
            val signals = DesktopPendingDeviceSignals(File(temp, "cache"), pc, "PC") { true }
            val pending = assertNotNull(PendingDeviceNotice.transition(null, phone, "Phone", "ANDROID", true, 10L))
            val clear = assertNotNull(PendingDeviceNotice.transition(pending, phone, "Phone", "ANDROID", false, 20L))
            val primaryNotice = File(cloud1, pending.fileName)
            val secondaryNotice = File(cloud2, pending.fileName)
            primaryNotice.writeText(pending.encode())
            secondaryNotice.writeText(clear.encode())

            // A different PC may already have mirrored the newer clear.
            signals.exchange(primary, false, secondary, mirrorEnabled = true)
            assertEquals(clear, readNotice(cloud2, phone))
            primaryNotice.writeText(clear.encode())
            assertTrue(signals.exchange(primary, false, secondary, mirrorEnabled = true).notices.isEmpty())

            // Even if the primary provider presents old bytes again, the cached clear wins.
            primaryNotice.writeText(pending.encode())
            assertTrue(signals.exchange(primary, false, secondary, mirrorEnabled = true).notices.isEmpty())
            assertEquals(clear, readNotice(cloud2, phone))

            val newPending = assertNotNull(PendingDeviceNotice.transition(clear, phone, "Phone", "ANDROID", true, 30L))
            primaryNotice.writeText(newPending.encode())
            assertEquals(listOf(newPending), signals.exchange(primary, false, secondary, mirrorEnabled = true).newEpisodes)
            assertEquals(newPending, readNotice(cloud2, phone))
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun directDualCloudDevicesObserveNewestPeerStatusAndDoNotRelayForeignNotices() {
        val temp = createTempDirectory("rider-direct-two-clouds-").toFile()
        try {
            val cloud1 = File(temp, "cloud1").apply { mkdirs() }
            val cloud2 = File(temp, "cloud2").apply { mkdirs() }
            val primary = File(cloud1, "backup.zip").apply { writeText("primary") }
            val secondary = File(cloud2, "backup.zip").apply { writeText("secondary") }
            val signals = DesktopPendingDeviceSignals(File(temp, "cache"), pc, "PC") { true }
            val phonePending = assertNotNull(PendingDeviceNotice.transition(null, phone, "Phone", "ANDROID", true, 10L))
            val phoneClear = assertNotNull(PendingDeviceNotice.transition(phonePending, phone, "Phone", "ANDROID", false, 20L))

            // Phone's primary provider is delayed; only its second cloud has the notice.
            File(cloud2, phonePending.fileName).writeText(phonePending.encode())
            assertEquals(listOf(phonePending), signals.exchange(primary, true, secondary).newEpisodes)
            assertNull(readNotice(cloud1, phone))
            val own = assertNotNull(readNotice(cloud1, pc))
            assertEquals(own, readNotice(cloud2, pc))
            File(cloud1, phonePending.fileName).writeText(phonePending.encode())
            assertTrue(signals.exchange(primary, true, secondary).newEpisodes.isEmpty())

            File(cloud2, phoneClear.fileName).writeText(phoneClear.encode())
            assertTrue(signals.exchange(primary, true, secondary).notices.isEmpty())
            assertEquals(phonePending, readNotice(cloud1, phone))
            assertEquals(phoneClear, readNotice(cloud2, phone))
            assertEquals("primary", primary.readText())
            assertEquals("secondary", secondary.readText())
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun ownStatusCanReachCloud2WhenCloud1IsUnavailableAndBothConvergeAfterReconnect() {
        val temp = createTempDirectory("rider-direct-primary-offline-").toFile()
        try {
            val cloud1 = File(temp, "cloud1")
            val cloud2 = File(temp, "cloud2").apply { mkdirs() }
            val primary = File(cloud1, "backup.zip")
            val secondary = File(cloud2, "backup.zip")
            val signals = DesktopPendingDeviceSignals(File(temp, "cache"), pc, "PC") { true }
            signals.exchange(primary, true, secondary, mirrorEnabled = false)
            val pending = assertNotNull(readNotice(cloud2, pc))
            assertTrue(pending.pending)
            assertFalse(cloud1.exists())
            cloud1.mkdirs()
            signals.exchange(primary, true, secondary, mirrorEnabled = false)
            assertEquals(pending, readNotice(cloud1, pc))
            assertEquals(pending, readNotice(cloud2, pc))
            signals.exchange(primary, false, secondary, mirrorEnabled = false)
            val clear = assertNotNull(readNotice(cloud1, pc))
            assertFalse(clear.pending)
            assertEquals(clear, readNotice(cloud2, pc))
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun mirrorOnlyFailureAndRetiringSecondaryLinkDoNotMaskActivePrimary() {
        val temp = createTempDirectory("rider-retired-link-").toFile()
        try {
            val cloud1 = File(temp, "cloud1").apply { mkdirs() }
            val cloud2 = File(temp, "cloud2").apply { mkdirs() }
            val primary = File(cloud1, "backup.zip").apply { writeText("primary") }
            val secondary = File(cloud2, "backup.zip").apply { writeText("secondary") }
            val signals = DesktopPendingDeviceSignals(File(temp, "cache"), pc, "PC") { true }
            signals.exchange(primary, false, secondary, mirrorEnabled = false, localState = "MIRROR_PENDING")
            val pending = assertNotNull(readNotice(cloud1, pc))
            assertTrue(pending.pending)
            assertEquals("MIRROR_PENDING", pending.state)
            assertEquals(pending, readNotice(cloud2, pc))

            signals.exchange(primary, true, localState = "PENDING")
            val active = assertNotNull(readNotice(cloud1, pc))
            val retired = assertNotNull(readNotice(cloud2, pc))
            assertEquals("DETACHED", retired.state)
            assertFalse(retired.pending)
            assertTrue(active.pending)
            assertEquals(listOf(active), PendingDeviceNotice.mergeDestinations(listOf(listOf(active), listOf(retired))))
            assertEquals("primary", primary.readText())
            assertEquals("secondary", secondary.readText())
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun readNotice(root: File, id: String): PendingDeviceNotice? {
        val file = File(root, "${PendingDeviceNotice.PREFIX}$id.json")
        return if (!file.isFile) null else PendingDeviceNotice.decode(file.readText(), file.name)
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

    @Test
    fun secondaryProviderIndexKeepsTheSamePendingEpisodeUntilBothFoldersAreReady() {
        val temp = createTempDirectory("rider-secondary-provider-notice-").toFile()
        try {
            val cloud1 = File(temp, "cloud1").apply { mkdirs() }
            val cloud2 = File(temp, "cloud2").apply { mkdirs() }
            val primary = File(cloud1, "backup.zip").apply { writeText("primary") }
            val secondary = File(cloud2, "backup.zip").apply { writeText("secondary") }
            val mirrorIndex = File(cloud2, DesktopDeltaCloudTransport.INDEX_FILE).apply { writeText("index") }
            var waiting = true
            val writer = DesktopPendingDeviceSignals(File(temp, "writer-cache"), pc, "PC") { file ->
                if (file == mirrorIndex) !waiting else true
            }
            val observer = DesktopPendingDeviceSignals(File(temp, "observer-cache"), laptop, "Laptop") { true }

            writer.exchange(primary, true, secondary, localState = "PENDING")
            val pending = assertNotNull(readNotice(cloud1, pc))
            assertEquals(listOf(pending), observer.exchange(secondary, false).notices)

            writer.exchange(primary, false, secondary, localState = "SYNCED")
            val uploading = assertNotNull(readNotice(cloud2, pc))
            assertEquals("UPLOADING", uploading.state)
            assertEquals(pending.episodeId, uploading.episodeId)
            assertEquals(listOf(uploading), observer.exchange(secondary, false).notices)

            waiting = false
            writer.exchange(primary, false, secondary, localState = "SYNCED")
            val clear = assertNotNull(readNotice(cloud2, pc))
            assertEquals("SYNCED", clear.state)
            assertEquals(pending.episodeId, clear.episodeId)
            assertTrue(observer.exchange(secondary, false).notices.isEmpty())
        } finally {
            temp.deleteRecursively()
        }
    }
}
