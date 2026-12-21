package com.praveen.ridernotes.recording

import android.media.AudioDeviceInfo
import android.media.MediaRoute2Info
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeakerWakeVolumeTest {
    private val policy = SpeakerWakeVolume()
    private val phone = SpeakerWakeVolume.Output(setOf(17), 10, 0, 15)
    private val speaker = PhoneSpeakerRoute.Port(17, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, true)
    private val safe = PhoneSpeakerRoute.Port(18, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE, true)
    private val earpiece = PhoneSpeakerRoute.Port(19, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, true)
    private val headset = PhoneSpeakerRoute.Port(20, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, true)

    @Test fun acceptsOnlySelectedPhoneSpeakerPortsRegardlessOfOrderOrDuplicates() {
        assertEquals(setOf(18), PhoneSpeakerRoute.ids(listOf(safe), null))
        assertEquals(setOf(17, 18), PhoneSpeakerRoute.ids(listOf(safe, speaker, safe), earpiece.type))
        for (other in listOf(headset, earpiece, safe.copy(sink = false), safe.copy(id = 0),
            safe.copy(type = AudioDeviceInfo.TYPE_UNKNOWN), safe.copy(type = AudioDeviceInfo.TYPE_WIRED_HEADSET),
            safe.copy(type = AudioDeviceInfo.TYPE_USB_HEADSET), safe.copy(type = AudioDeviceInfo.TYPE_BLE_HEADSET))) {
            assertNull(PhoneSpeakerRoute.ids(listOf(speaker, other), null))
        }
        assertNull(PhoneSpeakerRoute.ids(listOf(speaker), AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
    }

    @Test fun missingSelectionRequiresPositiveSystemRouteAndNoConnectedExternalDevice() {
        val route = listOf(MediaRoute2Info.TYPE_BUILTIN_SPEAKER)
        val local = listOf(speaker, safe, earpiece)
        assertEquals(setOf(17, 18), PhoneSpeakerRoute.ids(emptyList(), null, route, local))
        assertNull(PhoneSpeakerRoute.ids(emptyList(), null, emptyList(), local))
        assertNull(PhoneSpeakerRoute.ids(emptyList(), null, route, local + headset))
        assertNull(PhoneSpeakerRoute.ids(emptyList(), null, route, listOf(earpiece)))
        assertNull(PhoneSpeakerRoute.ids(emptyList(), null, route + MediaRoute2Info.TYPE_UNKNOWN, local))
        assertNull(PhoneSpeakerRoute.ids(listOf(headset), null, route, local))
    }

    @Test fun smallDipHasOneDeadlineAndOnlyRestoresOnce() {
        val dip = checkNotNull(policy.begin(phone, 1_000L))
        assertEquals(8, dip.reduced.level)
        assertEquals(3_000L, dip.untilMs)
        assertNull(policy.begin(dip.reduced, 2_999L))
        assertEquals(3_000L, policy.pending?.untilMs)
        assertEquals(10, policy.finish(dip, dip.reduced))
        assertNull(policy.finish(dip, dip.reduced))
    }

    @Test fun neverMuteOrAlterAnUnconfirmedOutput() {
        assertNull(policy.begin(null, 0L))
        assertNull(policy.begin(phone.copy(ids = emptySet()), 0L))
        assertNull(policy.begin(phone.copy(ids = setOf(0)), 0L))
        assertNull(policy.begin(phone.copy(level = 0), 0L))
        assertNull(policy.begin(phone.copy(level = 1), 0L))
        assertNull(policy.begin(phone.copy(level = 4, minimum = 3), 0L))
        assertEquals(1, policy.begin(phone.copy(level = 2), 0L)?.reduced?.level)
    }

    @Test fun finerVolumeStepsStillGetASmallChange() {
        val dip = checkNotNull(policy.begin(phone.copy(level = 20, maximum = 30), 0L))
        assertEquals(16, dip.reduced.level)
        assertEquals(20, policy.finish(dip, dip.reduced))
    }

    @Test fun changedRouteManualAdjustmentOrMuteWinsEvenAtTimeout() {
        for (current in listOf(null, phone, phone.copy(ids = setOf(22), level = 8),
            phone.copy(ids = setOf(17, 18), level = 8), phone.copy(level = 9),
            phone.copy(level = 11), phone.copy(level = 0), phone.copy(maximum = 20, level = 8))) {
            val dip = checkNotNull(policy.begin(phone, 1_000L))
            assertNull(policy.finish(dip, current))
            assertNull(policy.pending)
        }
    }

    @Test fun earlyWakeRestorationAndLateTimeoutCannotAffectTheNextDip() {
        val first = checkNotNull(policy.begin(phone, 0L))
        assertEquals(10, policy.finish(first, first.reduced))
        val next = checkNotNull(policy.begin(phone, 4_500L))
        assertNull(policy.finish(first, next.reduced))
        assertEquals(next, policy.pending)
        assertEquals(10, policy.finish(next, next.reduced))
    }
}
