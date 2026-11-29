package com.praveen.ridernotes.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopRevisionNotificationGateTest {
    @Test
    fun oneCloudRevisionNotifiesOnlyOnceUntilANewerRevisionArrives() {
        val gate = DesktopRevisionNotificationGate()

        assertTrue(gate.shouldNotify(DesktopSyncHealth.NEW_CLOUD_VERSION, "revision-1"))
        assertFalse(gate.shouldNotify(DesktopSyncHealth.NEW_CLOUD_VERSION, "revision-1"))
        assertFalse(gate.shouldNotify(DesktopSyncHealth.CURRENT, "revision-1"))
        assertTrue(gate.shouldNotify(DesktopSyncHealth.NEW_CLOUD_VERSION, "revision-2"))

        gate.acknowledge("revision-2")
        assertFalse(gate.shouldNotify(DesktopSyncHealth.NEW_CLOUD_VERSION, "revision-2"))
        assertTrue(gate.shouldNotify(DesktopSyncHealth.NEW_CLOUD_VERSION, "revision-3"))
    }

    @Test
    fun pcCloudTwoMirrorPreferenceCanBeChangedAndRestored() {
        val previous = DesktopDeviceIdentity.automaticCloud2MirrorEnabled()
        try {
            DesktopDeviceIdentity.rememberAutomaticCloud2MirrorEnabled(false)
            assertFalse(DesktopDeviceIdentity.automaticCloud2MirrorEnabled())
            DesktopDeviceIdentity.rememberAutomaticCloud2MirrorEnabled(true)
            assertTrue(DesktopDeviceIdentity.automaticCloud2MirrorEnabled())
        } finally {
            DesktopDeviceIdentity.rememberAutomaticCloud2MirrorEnabled(previous)
        }
    }

    @Test
    fun globalShortcutIsDocumentedConsistently() {
        assertEquals("Ctrl+Alt+N", WindowsGlobalHotkey.DISPLAY_SHORTCUT)
    }
}
