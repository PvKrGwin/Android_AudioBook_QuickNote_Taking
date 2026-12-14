package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.HandsFreeMicrophoneRoute.Action
import com.praveen.ridernotes.recording.HandsFreeMicrophoneRoute.Input
import com.praveen.ridernotes.recording.HandsFreeBluetoothCommandRoute.Device
import com.praveen.ridernotes.recording.HandsFreeBluetoothCommandRoute.Selection
import org.junit.Assert.*
import org.junit.Test

class HandsFreeMicrophoneRouteTest {
    @Test fun idleStartsOnPhoneAndOnlyAnAcceptedRequestAllowsBluetooth() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        val idle = route.current()!!
        assertFalse(idle.bluetoothAllowed)
        assertTrue(route.selected(idle, Input.PHONE, 0L))
        assertEquals(Action.READY, route.observe(idle, 100L, matchesInput = true, sampleCount = 640))

        val command = route.request(bluetoothAllowed = true)!!
        assertTrue(command.bluetoothAllowed)
        assertNotSame(idle, command)
        assertFalse(route.selected(idle, Input.BLUETOOTH, 200L))
        assertEquals(Action.STALE, route.observe(idle, 200L, matchesInput = true, sampleCount = 640))
    }

    @Test fun cueWaitsForVerifiedInputWithAudioAndItsCallbackRunsOnce() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        var cueCount = 0
        val command = route.request(bluetoothAllowed = true) { cueCount++ }!!
        route.selected(command, Input.BLUETOOTH, 1_000L)
        assertEquals(Action.WAIT, route.observe(command, 1_100L, matchesInput = false, sampleCount = 640))
        assertTrue(route.takeReadyCallbacks(command).isEmpty())
        assertEquals(Action.WAIT, route.observe(command, 1_200L, matchesInput = true, sampleCount = 0))
        assertTrue(route.takeReadyCallbacks(command).isEmpty())
        assertEquals(Action.READY, route.observe(command, 1_300L, matchesInput = true, sampleCount = 640))
        route.takeReadyCallbacks(command).forEach { it() }
        route.takeReadyCallbacks(command).forEach { it() }
        assertEquals(1, cueCount)
    }

    @Test fun unavailableBluetoothCanConfirmPhoneWithoutOpeningAnUnverifiedWindow() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        val command = route.request(bluetoothAllowed = true)!!
        // The native route request can be unsupported, rejected, or have no headset.
        route.selected(command, Input.PHONE, 1_000L)
        assertEquals(Action.WAIT, route.observe(command, 1_100L, matchesInput = false, sampleCount = 640))
        assertEquals(Action.READY, route.observe(command, 1_200L, matchesInput = true, sampleCount = 640))
    }

    @Test fun bluetoothConnectionGetsOneBoundedPhoneFallbackThenFails() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        val command = route.request(bluetoothAllowed = true)!!
        route.selected(command, Input.BLUETOOTH, 1_000L)
        assertEquals(Action.WAIT, route.observe(command, 3_999L, matchesInput = false, sampleCount = 640))
        assertEquals(Action.FALLBACK_PHONE, route.observe(command, 4_000L, matchesInput = false, sampleCount = 640))
        assertEquals(Action.WAIT, route.observe(command, 6_999L, matchesInput = true, sampleCount = 0))
        assertEquals(Action.FAIL, route.observe(command, 7_000L, matchesInput = false, sampleCount = 640))
        assertTrue(route.takeReadyCallbacks(command).isEmpty())
    }

    @Test fun cancellingAPendingBluetoothConnectionRejectsItsLateCompletion() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        var cueCount = 0
        var released = 0
        val command = route.request(bluetoothAllowed = true) { cueCount++ }!!
        route.selected(command, Input.BLUETOOTH, 0L)
        val phone = route.request(bluetoothAllowed = false) { released++ }!!
        assertEquals(Action.STALE, route.observe(command, 100L, matchesInput = true, sampleCount = 640))
        assertTrue(route.takeReadyCallbacks(command).isEmpty())
        route.selected(phone, Input.PHONE, 100L)
        assertEquals(Action.WAIT, route.observe(phone, 200L, matchesInput = false, sampleCount = 640))
        assertEquals(0, released)
        assertEquals(Action.READY, route.observe(phone, 300L, matchesInput = true, sampleCount = 640))
        route.takeReadyCallbacks(phone).forEach { it() }
        assertEquals(0, cueCount)
        assertEquals(1, released)
    }

    @Test fun repeatedReleasesShareTheirDeadlineAndWaiters() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        route.request(bluetoothAllowed = true)
        var released = 0
        val phone = route.request(bluetoothAllowed = false) { released++ }!!
        route.selected(phone, Input.PHONE, 100L)
        val duplicate = route.request(bluetoothAllowed = false) { released++ }!!
        assertSame(phone, duplicate)
        assertEquals(Action.WAIT, route.observe(duplicate, 3_099L, matchesInput = false, sampleCount = 0))
        assertEquals(Action.FAIL, route.observe(duplicate, 3_100L, matchesInput = false, sampleCount = 0))
        // Native cleanup releases the route even if phone PCM could not resume.
        route.finish().forEach { it() }
        assertEquals(2, released)
        assertNull(route.request(bluetoothAllowed = true))
        assertTrue(route.finish().isEmpty())
    }

    @Test fun anEarlierGoodReadCannotCompleteAReleaseDuringANewAudioGap() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        val phone = route.current()!!
        route.selected(phone, Input.PHONE, 0L)
        route.observe(phone, 100L, matchesInput = true, sampleCount = 640)
        var released = 0
        route.request(bluetoothAllowed = false) { released++ }
        assertEquals(Action.WAIT, route.observe(phone, 200L, matchesInput = true, sampleCount = 0))
        route.takeReadyCallbacks(phone).forEach { it() }
        assertEquals(0, released)
        route.observe(phone, 300L, matchesInput = true, sampleCount = 640)
        route.takeReadyCallbacks(phone).forEach { it() }
        assertEquals(1, released)
    }

    @Test fun aPromptCanAcquireOnlyAfterItsPreviousReleaseCallback() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        val first = route.request(bluetoothAllowed = true)!!
        route.selected(first, Input.BLUETOOTH, 0L)
        route.observe(first, 100L, matchesInput = true, sampleCount = 640)
        var prompt: HandsFreeMicrophoneRoute.Request? = null
        val release = route.request(bluetoothAllowed = false) {
            prompt = route.request(bluetoothAllowed = true)
        }!!
        route.selected(release, Input.PHONE, 200L)
        assertEquals(Action.WAIT, route.observe(release, 300L, matchesInput = false, sampleCount = 640))
        route.takeReadyCallbacks(release).forEach { it() }
        assertNull(prompt)
        route.observe(release, 400L, matchesInput = true, sampleCount = 640)
        route.takeReadyCallbacks(release).forEach { it() }
        assertTrue(prompt!!.bluetoothAllowed)
        assertTrue(route.isCurrent(prompt!!))
        assertFalse(route.selected(release, Input.PHONE, 500L))
        assertEquals(Action.STALE, route.observe(release, 500L, matchesInput = true, sampleCount = 640))
    }

    @Test fun inputLossAfterConfirmationUsesTheExistingBoundedRecoveryBudget() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        val recovery = HandsFreeMicrophoneRecovery(3_000L)
        val command = route.request(bluetoothAllowed = true)!!
        route.selected(command, Input.BLUETOOTH, 0L)
        route.observe(command, 100L, matchesInput = true, sampleCount = 640)
        recovery.observe(100L, hasRoute = true, sampleCount = 640)
        assertEquals(Action.WAIT, route.observe(command, 200L, matchesInput = false, sampleCount = 640))
        assertEquals(HandsFreeMicrophoneRecovery.Action.CONTINUE,
            recovery.observe(200L, hasRoute = false, sampleCount = 640))
        assertEquals(HandsFreeMicrophoneRecovery.Action.RETRY_PHONE,
            recovery.observe(3_200L, hasRoute = false, sampleCount = 640))
        route.selected(command, Input.PHONE, 3_200L)
        assertEquals(Action.FAIL, route.observe(command, 6_200L, matchesInput = false, sampleCount = 640))
    }

    @Test fun closeNeverAnnouncesAPendingBluetoothCommandAsReady() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        var cueCount = 0
        route.request(bluetoothAllowed = true) { cueCount++ }
        route.finish().forEach { it() }
        assertEquals(0, cueCount)
        assertNull(route.current())
    }

    @Test fun communicationProcessingIsConfinedToEchoEnabledSpeakerPlayback() {
        assertTrue(useHandsFreeCommunicationSource(echoCancelled = true, externalOutput = false))
        assertFalse(useHandsFreeCommunicationSource(echoCancelled = false, externalOutput = false))
        assertFalse(useHandsFreeCommunicationSource(echoCancelled = true, externalOutput = true))
        assertFalse(useHandsFreeCommunicationSource(echoCancelled = false, externalOutput = true))
        // The selected media output can still say speaker while Bluetooth connects.
        assertFalse(useHandsFreeCommunicationSource(echoCancelled = true, externalOutput = false,
            bluetoothCommand = true))
    }

    @Test fun bluetoothPortsFollowTheSelectedMediaHeadsetRatherThanArrayOrder() {
        val first = "AA:BB:CC:DD:EE:01"
        val second = "AA:BB:CC:DD:EE:02"
        assertEquals(Selection(11, 21), HandsFreeBluetoothCommandRoute.select(
            inputs = listOf(Device(12, 7, second), Device(11, 7, first.lowercase())),
            outputs = listOf(Device(22, 7, second), Device(21, 7, first)),
            mediaOutputs = listOf(Device(31, 8, first))
        ))
    }

    @Test fun aKnownNonBluetoothMediaRouteDoesNotSelectAConnectedHeadset() {
        val address = "AA:BB:CC:DD:EE:01"
        val inputs = listOf(Device(11, 7, address))
        val outputs = listOf(Device(21, 7, address))
        assertNull(HandsFreeBluetoothCommandRoute.select(inputs, outputs, mediaOutputs = emptyList()))
        // Older Android versions and failed route queries retain one unambiguous fallback.
        assertEquals(Selection(11, 21),
            HandsFreeBluetoothCommandRoute.select(inputs, outputs, mediaOutputs = null))
    }

    @Test fun ambiguousOrMismatchedBluetoothDevicesUsePhoneFallback() {
        val first = "AA:BB:CC:DD:EE:01"
        val second = "AA:BB:CC:DD:EE:02"
        val inputs = listOf(Device(11, 7, first), Device(12, 7, second))
        val outputs = listOf(Device(21, 7, first), Device(22, 7, second))
        assertNull(HandsFreeBluetoothCommandRoute.select(inputs, outputs, mediaOutputs = null))
        assertNull(HandsFreeBluetoothCommandRoute.select(inputs, outputs,
            mediaOutputs = listOf(Device(31, 8, first), Device(32, 8, second))))
        assertNull(HandsFreeBluetoothCommandRoute.select(
            listOf(Device(11, 7, first)), listOf(Device(22, 7, second)), mediaOutputs = null))
        assertNull(HandsFreeBluetoothCommandRoute.select(inputs, listOf(Device(22, 7, second)),
            mediaOutputs = listOf(Device(31, 8, first))))
    }

    @Test fun redactedAddressesPermitOnlyOneCompatibleInputOutputPair() {
        val input = Device(11, 7, "")
        val output = Device(21, 7, "02:00:00:00:00:00")
        assertEquals(Selection(11, 21), HandsFreeBluetoothCommandRoute.select(
            listOf(input), listOf(output), mediaOutputs = null))
        assertNull(HandsFreeBluetoothCommandRoute.select(
            listOf(input, Device(12, 7, "")), listOf(output), mediaOutputs = null))
        assertNull(HandsFreeBluetoothCommandRoute.select(
            listOf(input), listOf(output, Device(22, 7, "")), mediaOutputs = null))
        assertNull(HandsFreeBluetoothCommandRoute.select(
            listOf(input), listOf(Device(21, 26, "")), mediaOutputs = null))
    }

    @Test fun aSelectedLeHeadsetKeepsItsMatchingTransportWhenItAlsoExposesSco() {
        val address = "AA:BB:CC:DD:EE:01"
        assertEquals(Selection(12, 22), HandsFreeBluetoothCommandRoute.select(
            inputs = listOf(Device(11, 7, address), Device(12, 26, address)),
            outputs = listOf(Device(21, 7, address), Device(22, 26, address)),
            mediaOutputs = listOf(Device(32, 26, address))
        ))
    }
}
