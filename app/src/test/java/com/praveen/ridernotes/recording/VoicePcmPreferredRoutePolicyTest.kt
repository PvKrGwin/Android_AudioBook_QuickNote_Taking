package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePcmPreferredRoutePolicyTest {
    private val selected = VoicePcmPreferredRoutePolicy.Device(101, 7, "AA:BB:CC:DD:EE:01", true)
    private val phone = VoicePcmPreferredRoutePolicy.Device(11, 15, "", false)

    @Test fun onlyAnIdentifiedBluetoothInputIsAUsablePreferredDevice() {
        assertTrue(VoicePcmPreferredRoutePolicy.usablePreferred(selected))
        assertFalse(VoicePcmPreferredRoutePolicy.usablePreferred(phone))
        for (address in listOf("", "02:00:00:00:00:00", "00:00:00:00:00:00", "unknown")) {
            assertFalse(VoicePcmPreferredRoutePolicy.usablePreferred(selected.copy(address = address)))
        }
    }

    @Test fun startupDiscardsOtherRoutesAndNeedsBothSidesOfTheReadToMatch() {
        val policy = VoicePcmPreferredRoutePolicy(selected, 0L)
        assertEquals(VoicePcmPreferredRoutePolicy.Action.WAIT, policy.observe(phone, phone, 640, 100L))
        assertEquals(VoicePcmPreferredRoutePolicy.Action.WAIT, policy.observe(phone, selected, 640, 200L))
        assertEquals(VoicePcmPreferredRoutePolicy.Action.WAIT, policy.observe(selected, phone, 640, 300L))
        assertEquals(VoicePcmPreferredRoutePolicy.Action.ACCEPT, policy.observe(selected, selected, 640, 400L))
    }

    @Test fun deviceTypeAddressAndInputIdentityMustAllMatch() {
        for (wrong in listOf(
            selected.copy(id = 102),
            selected.copy(type = 26),
            selected.copy(address = "AA:BB:CC:DD:EE:02"),
            selected.copy(address = ""),
            selected.copy(bluetoothInput = false)
        )) {
            val policy = VoicePcmPreferredRoutePolicy(selected, 0L)
            assertEquals(VoicePcmPreferredRoutePolicy.Action.WAIT, policy.observe(wrong, wrong, 640, 100L))
        }
        val policy = VoicePcmPreferredRoutePolicy(selected, 0L)
        assertEquals(VoicePcmPreferredRoutePolicy.Action.ACCEPT,
            policy.observe(selected.copy(address = selected.address.lowercase()), selected, 640, 100L))
    }

    @Test fun noPhoneFallbackIsAllowedAfterTheFirstConfirmedBluetoothAudio() {
        for (lostRoute in listOf(phone, null, selected.copy(id = 102))) {
            val policy = VoicePcmPreferredRoutePolicy(selected, 0L)
            assertEquals(VoicePcmPreferredRoutePolicy.Action.ACCEPT, policy.observe(selected, selected, 640, 100L))
            assertEquals(VoicePcmPreferredRoutePolicy.Action.FAIL, policy.observe(selected, lostRoute, 640, 110L))
        }
        val policy = VoicePcmPreferredRoutePolicy(selected, 0L)
        policy.observe(selected, selected, 640, 100L)
        assertEquals(VoicePcmPreferredRoutePolicy.Action.FAIL, policy.observe(phone, selected, 640, 110L))
    }

    @Test fun startupRequiresActualAudioWithinThreeSeconds() {
        val silent = VoicePcmPreferredRoutePolicy(selected, 0L)
        assertEquals(VoicePcmPreferredRoutePolicy.Action.WAIT, silent.observe(selected, selected, 0, 2_999L))
        assertEquals(VoicePcmPreferredRoutePolicy.Action.FAIL, silent.observe(selected, selected, 0, 3_000L))
        val late = VoicePcmPreferredRoutePolicy(selected, 0L)
        assertEquals(VoicePcmPreferredRoutePolicy.Action.FAIL, late.observe(selected, selected, 640, 3_000L))
        val timely = VoicePcmPreferredRoutePolicy(selected, 0L)
        assertEquals(VoicePcmPreferredRoutePolicy.Action.ACCEPT, timely.observe(selected, selected, 640, 2_999L))
    }

    @Test fun anEstablishedRouteCannotRemainSilentlyActiveForever() {
        val policy = VoicePcmPreferredRoutePolicy(selected, 0L)
        policy.observe(selected, selected, 640, 100L)
        assertEquals(VoicePcmPreferredRoutePolicy.Action.WAIT, policy.observe(selected, selected, 0, 3_099L))
        assertEquals(VoicePcmPreferredRoutePolicy.Action.FAIL, policy.observe(selected, selected, 0, 3_100L))
    }
}
