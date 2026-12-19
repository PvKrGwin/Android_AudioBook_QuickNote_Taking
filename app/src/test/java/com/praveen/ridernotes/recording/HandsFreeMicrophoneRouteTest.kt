package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.HandsFreeMicrophoneRoute.Action
import com.praveen.ridernotes.recording.HandsFreeMicrophoneRoute.Input
import com.praveen.ridernotes.recording.HandsFreeBluetoothCommandRoute.Device
import com.praveen.ridernotes.recording.HandsFreeBluetoothCommandRoute.Selection
import org.junit.Assert.*
import org.junit.Test

class HandsFreeMicrophoneRouteTest {
    @Test fun anUnselectedHeadsetCannotForceSpeakerMicToReopenWithoutEchoCancellation() {
        val command = protectBluetoothCommand(true, false, speakerSelected = true, bluetoothInput = true)
        assertFalse(command)
        assertTrue(useHandsFreeSpeakerFilters(true, false, command))
        assertTrue(protectBluetoothCommand(true, true, speakerSelected = true, bluetoothInput = true))
        assertTrue(protectBluetoothCommand(true, false, speakerSelected = false, bluetoothInput = true))
        assertFalse(protectBluetoothCommand(false, false, speakerSelected = false, bluetoothInput = true))
    }

    @Test fun pocketWakeStartsOnBluetoothAndReturnsToTheSameIdleTarget() {
        val route = HandsFreeMicrophoneRoute(3_000L, preferBluetoothWake = true)
        val idle = route.current()!!
        assertFalse(idle.commandInput)
        assertTrue(idle.bluetoothAllowed)
        assertFalse(idle.allowPhoneFallback)
        assertTrue(route.selected(idle, Input.BLUETOOTH, 0L))
        assertEquals(Action.READY, route.observe(idle, 100L, matchesInput = true, sampleCount = 640))

        val command = route.request(commandInput = true)!!
        assertTrue(command.commandInput)
        assertTrue(command.bluetoothAllowed)
        assertFalse(command.allowPhoneFallback)
        assertNotSame(idle, command)
        route.selected(command, Input.BLUETOOTH, 200L)
        route.observe(command, 300L, matchesInput = true, sampleCount = 640)

        val returned = route.request(commandInput = false)!!
        assertFalse(returned.commandInput)
        assertTrue(returned.bluetoothAllowed)
        assertFalse(returned.allowPhoneFallback)
        assertNotSame(command, returned)
        assertTrue(route.selected(returned, Input.BLUETOOTH, 400L))
        assertEquals(Action.READY, route.observe(returned, 500L, matchesInput = true, sampleCount = 640))
    }

    @Test fun pocketWakeNeverAcceptsPhonePcmAsAWorkingFallback() {
        val route = HandsFreeMicrophoneRoute(3_000L, preferBluetoothWake = true)
        for (commandInput in listOf(false, true)) {
            var ready = 0
            val request = route.request(commandInput) { ready++ }!!
            assertFalse(route.selected(request, Input.PHONE, 0L))
            assertEquals(Action.FAIL, route.observe(request, 100L, matchesInput = true, sampleCount = 640))
            route.takeReadyCallbacks(request).forEach { it() }
            assertEquals(0, ready)
        }
    }

    @Test fun pocketBluetoothConnectionFailsAtItsBoundWithoutTryingPhone() {
        val route = HandsFreeMicrophoneRoute(3_000L, preferBluetoothWake = true)
        val idle = route.current()!!
        route.selected(idle, Input.BLUETOOTH, 1_000L)
        assertEquals(Action.WAIT, route.observe(idle, 3_999L, matchesInput = false, sampleCount = 640))
        assertEquals(Action.FAIL, route.observe(idle, 4_000L, matchesInput = false, sampleCount = 640))
        assertEquals(Action.FAIL, route.observe(idle, 5_000L, matchesInput = true, sampleCount = 0))
        assertTrue(route.takeReadyCallbacks(idle).isEmpty())
    }

    @Test fun lostPocketBluetoothAudioFailsAfterOneGapWithoutPhoneRecovery() {
        val recovery = HandsFreeMicrophoneRecovery(3_000L, allowPhoneFallback = false)
        assertEquals(HandsFreeMicrophoneRecovery.Action.CONTINUE,
            recovery.observe(100L, hasRoute = true, sampleCount = 640))
        assertEquals(HandsFreeMicrophoneRecovery.Action.CONTINUE,
            recovery.observe(200L, hasRoute = false, sampleCount = 640))
        assertEquals(HandsFreeMicrophoneRecovery.Action.CONTINUE,
            recovery.observe(3_199L, hasRoute = true, sampleCount = 0))
        assertEquals(HandsFreeMicrophoneRecovery.Action.FAIL,
            recovery.observe(3_200L, hasRoute = true, sampleCount = 0))
        assertEquals(HandsFreeMicrophoneRecovery.Action.FAIL,
            recovery.observe(6_200L, hasRoute = false, sampleCount = 640))
    }

    @Test fun pocketCommandCancellationCannotCompleteItsCueFromLaterIdleAudio() {
        val route = HandsFreeMicrophoneRoute(3_000L, preferBluetoothWake = true)
        var cueCount = 0
        var returned = 0
        val command = route.request(commandInput = true) { cueCount++ }!!
        route.selected(command, Input.BLUETOOTH, 0L)
        val idle = route.request(commandInput = false) { returned++ }!!
        assertEquals(Action.STALE, route.observe(command, 100L, matchesInput = true, sampleCount = 640))
        assertTrue(route.takeReadyCallbacks(command).isEmpty())
        route.selected(idle, Input.BLUETOOTH, 100L)
        assertEquals(Action.WAIT, route.observe(idle, 200L, matchesInput = false, sampleCount = 640))
        assertEquals(0, returned)
        assertEquals(Action.READY, route.observe(idle, 300L, matchesInput = true, sampleCount = 640))
        route.takeReadyCallbacks(idle).forEach { it() }
        assertEquals(0, cueCount)
        assertEquals(1, returned)
    }

    @Test fun closingPocketCaptureCompletesIdleWaitersOnlyAfterNativeCleanup() {
        val route = HandsFreeMicrophoneRoute(3_000L, preferBluetoothWake = true)
        var cues = 0
        var released = 0
        route.request(commandInput = true) { cues++ }
        val idle = route.request(commandInput = false) { released++ }!!
        route.selected(idle, Input.BLUETOOTH, 0L)
        assertEquals(0, released)
        route.finish().forEach { it() }
        route.finish().forEach { it() }
        assertEquals(0, cues)
        assertEquals(1, released)
        assertNull(route.request(commandInput = false))
    }

    @Test fun reopeningForPocketModeChangesDoesNotReviveAnOldRouteRequest() {
        val pocket = HandsFreeMicrophoneRoute(3_000L, preferBluetoothWake = true)
        val old = pocket.current()!!
        pocket.finish()
        val normal = HandsFreeMicrophoneRoute(3_000L)
        assertFalse(normal.current()!!.bluetoothAllowed)
        assertFalse(normal.selected(old, Input.BLUETOOTH, 100L))
        assertEquals(Action.STALE, normal.observe(old, 200L, matchesInput = true, sampleCount = 640))
        val repocketed = HandsFreeMicrophoneRoute(3_000L, preferBluetoothWake = true)
        assertTrue(repocketed.current()!!.bluetoothAllowed)
        assertFalse(repocketed.isCurrent(old))
    }

    @Test fun idleStartsOnPhoneAndOnlyAnAcceptedRequestAllowsBluetooth() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        val idle = route.current()!!
        assertFalse(idle.bluetoothAllowed)
        assertTrue(route.selected(idle, Input.PHONE, 0L))
        assertEquals(Action.READY, route.observe(idle, 100L, matchesInput = true, sampleCount = 640))

        val command = route.request(commandInput = true)!!
        assertTrue(command.bluetoothAllowed)
        assertNotSame(idle, command)
        assertFalse(route.selected(idle, Input.BLUETOOTH, 200L))
        assertEquals(Action.STALE, route.observe(idle, 200L, matchesInput = true, sampleCount = 640))
    }

    @Test fun cueWaitsForVerifiedInputWithAudioAndItsCallbackRunsOnce() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        var cueCount = 0
        val command = route.request(commandInput = true) { cueCount++ }!!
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
        val command = route.request(commandInput = true)!!
        // The native route request can be unsupported, rejected, or have no headset.
        route.selected(command, Input.PHONE, 1_000L)
        assertEquals(Action.WAIT, route.observe(command, 1_100L, matchesInput = false, sampleCount = 640))
        assertEquals(Action.READY, route.observe(command, 1_200L, matchesInput = true, sampleCount = 640))
    }

    @Test fun bluetoothConnectionGetsOneBoundedPhoneFallbackThenFails() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        val command = route.request(commandInput = true)!!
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
        val command = route.request(commandInput = true) { cueCount++ }!!
        route.selected(command, Input.BLUETOOTH, 0L)
        val phone = route.request(commandInput = false) { released++ }!!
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
        route.request(commandInput = true)
        var released = 0
        val phone = route.request(commandInput = false) { released++ }!!
        route.selected(phone, Input.PHONE, 100L)
        val duplicate = route.request(commandInput = false) { released++ }!!
        assertSame(phone, duplicate)
        assertEquals(Action.WAIT, route.observe(duplicate, 3_099L, matchesInput = false, sampleCount = 0))
        assertEquals(Action.FAIL, route.observe(duplicate, 3_100L, matchesInput = false, sampleCount = 0))
        // Native cleanup releases the route even if phone PCM could not resume.
        route.finish().forEach { it() }
        assertEquals(2, released)
        assertNull(route.request(commandInput = true))
        assertTrue(route.finish().isEmpty())
    }

    @Test fun anEarlierGoodReadCannotCompleteAReleaseDuringANewAudioGap() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        val phone = route.current()!!
        route.selected(phone, Input.PHONE, 0L)
        route.observe(phone, 100L, matchesInput = true, sampleCount = 640)
        var released = 0
        route.request(commandInput = false) { released++ }
        assertEquals(Action.WAIT, route.observe(phone, 200L, matchesInput = true, sampleCount = 0))
        route.takeReadyCallbacks(phone).forEach { it() }
        assertEquals(0, released)
        route.observe(phone, 300L, matchesInput = true, sampleCount = 640)
        route.takeReadyCallbacks(phone).forEach { it() }
        assertEquals(1, released)
    }

    @Test fun aPromptCanAcquireOnlyAfterItsPreviousReleaseCallback() {
        val route = HandsFreeMicrophoneRoute(3_000L)
        val first = route.request(commandInput = true)!!
        route.selected(first, Input.BLUETOOTH, 0L)
        route.observe(first, 100L, matchesInput = true, sampleCount = 640)
        var prompt: HandsFreeMicrophoneRoute.Request? = null
        val release = route.request(commandInput = false) {
            prompt = route.request(commandInput = true)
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
        val command = route.request(commandInput = true)!!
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
        route.request(commandInput = true) { cueCount++ }
        route.finish().forEach { it() }
        assertEquals(0, cueCount)
        assertNull(route.current())
    }

    @Test fun speakerFiltersAreConfinedToEchoEnabledSpeakerPlayback() {
        assertTrue(useHandsFreeSpeakerFilters(echoCancelled = true, externalOutput = false))
        assertFalse(useHandsFreeSpeakerFilters(echoCancelled = false, externalOutput = false))
        assertFalse(useHandsFreeSpeakerFilters(echoCancelled = true, externalOutput = true))
        assertFalse(useHandsFreeSpeakerFilters(echoCancelled = false, externalOutput = true))
        // The selected media output can still say speaker while Bluetooth connects.
        assertFalse(useHandsFreeSpeakerFilters(echoCancelled = true, externalOutput = false,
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

    @Test fun internalCueAudioIsBalancedAcrossCompletionAndDuplicateCallbacks() {
        val events = mutableListOf<Boolean>()
        val cue = HandsFreeCueAudioActivity { events += it }
        assertTrue(cue.begin(1L))
        assertFalse(cue.begin(1L))
        assertTrue(cue.complete(1L))
        assertFalse(cue.complete(1L))
        assertFalse(cue.begin(1L))
        assertEquals(listOf(true, false), events)
    }

    @Test fun fallbackToneKeepsItsCueLeaseUntilTheTailEndsOrCaptureCloses() {
        val events = mutableListOf<Boolean>()
        val cue = HandsFreeCueAudioActivity { events += it }
        cue.begin(2L)
        // A failed speech resource and its fallback tone use the same wake generation.
        assertFalse(cue.begin(2L))
        assertEquals(listOf(true), events)
        cue.cancel()
        cue.cancel()
        assertFalse(cue.complete(2L))
        assertEquals(listOf(true, false), events)
    }

    @Test fun aStaleCueCannotReleaseOrReopenANewerInternalAudioLease() {
        val events = mutableListOf<Boolean>()
        val cue = HandsFreeCueAudioActivity { events += it }
        cue.begin(3L)
        cue.begin(4L)
        assertEquals(listOf(true, false, true), events)
        assertFalse(cue.complete(3L))
        assertFalse(cue.begin(3L))
        assertEquals(listOf(true, false, true), events)
        assertTrue(cue.complete(4L))
        assertEquals(listOf(true, false, true, false), events)
    }
}
