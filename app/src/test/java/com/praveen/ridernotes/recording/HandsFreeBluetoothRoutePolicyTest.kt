package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeBluetoothRoutePolicyTest {
    private val address = "AA:BB:CC:DD:EE:01"
    private val second = "AA:BB:CC:DD:EE:02"
    private fun output(bluetooth: Boolean, address: String = "") =
        HandsFreeBluetoothRoutePolicy.Output(bluetooth, address)
    private fun presence(vararg addresses: String) =
        HandsFreeBluetoothRoutePolicy.Presence(addresses.toSet())
    private val unidentifiedOutput = HandsFreeBluetoothRoutePolicy.Output(false, "", known = false)
    private val phone = HandsFreeBluetoothRoutePolicy.select(listOf(output(false)))
    private val bluetooth = HandsFreeBluetoothRoutePolicy.select(listOf(output(true, address)))
    private val unknown = HandsFreeBluetoothRoutePolicy.select(null)

    @Test fun onlyAnUnambiguousSelectedBluetoothAddressCanBeProbed() {
        val selected = HandsFreeBluetoothRoutePolicy.select(listOf(output(true, address.lowercase())))
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.BLUETOOTH, selected.route)
        assertEquals(address, selected.address)
        // Two audio descriptors for the same physical address are safe to deduplicate.
        assertEquals(address, HandsFreeBluetoothRoutePolicy.select(
            listOf(output(true, address), output(true, address))
        ).address)
        val multiple = HandsFreeBluetoothRoutePolicy.select(listOf(output(true, address), output(true, second)))
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.BLUETOOTH, multiple.route)
        assertNull(multiple.address)
    }

    @Test fun unknownAndMixedRoutesDoNotBecomeConfirmedPhoneOrBluetoothRoutes() {
        for (outputs in listOf(null, emptyList(), listOf(output(false), output(true, address)))) {
            val selected = HandsFreeBluetoothRoutePolicy.select(outputs)
            assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN, selected.route)
            assertNull(selected.address)
        }
        val phone = HandsFreeBluetoothRoutePolicy.select(listOf(output(false)))
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.NON_BLUETOOTH, phone.route)
        assertNull(phone.address)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN, HandsFreeBluetoothRoutePolicy.select(
            listOf(HandsFreeBluetoothRoutePolicy.Output(false, "", known = false))
        ).route)
    }

    @Test fun missingOrRedactedAddressesKeepBluetoothKnownButSignalUnknown() {
        for (value in listOf("", "redacted", "00:00:00:00:00:00", "02:00:00:00:00:00")) {
            val selected = HandsFreeBluetoothRoutePolicy.select(listOf(output(true, value)))
            assertEquals(HandsFreeBluetoothRoutePolicy.Route.BLUETOOTH, selected.route)
            assertNull(selected.address)
        }
        assertNull(HandsFreeBluetoothRoutePolicy.select(listOf(output(true, address), output(true))).address)
    }

    @Test fun failedOrRedactedPresenceQueriesDoNotInventDisconnects() {
        assertNull(HandsFreeBluetoothRoutePolicy.inspectPresence(null))
        for (outputs in listOf(listOf(output(true)), listOf(unidentifiedOutput))) {
            val partial = checkNotNull(HandsFreeBluetoothRoutePolicy.inspectPresence(outputs))
            assertFalse(partial.complete)
            assertNull(partial.hasAddress(address))
        }
        assertEquals(presence(), HandsFreeBluetoothRoutePolicy.inspectPresence(emptyList()))
        assertEquals(presence(), HandsFreeBluetoothRoutePolicy.inspectPresence(listOf(output(false))))
        assertEquals(presence(address), HandsFreeBluetoothRoutePolicy.inspectPresence(
            listOf(output(true, address), output(true, address.lowercase()), output(false))
        ))
    }

    @Test fun selectedHeadsetCanBeProbedDespiteAnUnrelatedUnidentifiedOutput() {
        for (unresolved in listOf(unidentifiedOutput, output(true), output(true, "02:00:00:00:00:00"))) {
            val partial = checkNotNull(HandsFreeBluetoothRoutePolicy.inspectPresence(
                listOf(output(true, address.lowercase()), unresolved)
            ))
            assertFalse(partial.complete)
            assertEquals(true, partial.hasAddress(address))
            assertNull(partial.hasAddress(second))

            val selected = HandsFreeBluetoothRoutePolicy.resolve(bluetooth, phone, partial, address)
            assertEquals(HandsFreeBluetoothRoutePolicy.Route.BLUETOOTH, selected.route)
            assertEquals(address, selected.address)
            // A confirmed switch to phone audio still works when the tracked headset is present.
            assertEquals(HandsFreeBluetoothRoutePolicy.Route.NON_BLUETOOTH,
                HandsFreeBluetoothRoutePolicy.resolve(phone, phone, partial, address).route)
        }
    }

    @Test fun anUnmatchedPartialInventoryCannotProveDisconnectOrPhoneRecovery() {
        val partial = checkNotNull(HandsFreeBluetoothRoutePolicy.inspectPresence(
            listOf(output(true, second), unidentifiedOutput)
        ))
        val selected = HandsFreeBluetoothRoutePolicy.resolve(bluetooth, phone, partial, address)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.BLUETOOTH, selected.route)
        assertNull(selected.address)
        assertFalse(selected.status.contains("disconnected"))
        val phoneRecovery = HandsFreeBluetoothRoutePolicy.resolve(phone, phone, partial, address)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN, phoneRecovery.route)
        assertNull(phoneRecovery.address)
        assertFalse(phoneRecovery.status.contains("disconnected"))

        assertTrue(HandsFreeBluetoothRoutePolicy.retainProbe(address, unknown, partial))
        assertFalse(HandsFreeBluetoothRoutePolicy.retainProbe(address, unknown, presence(second)))
        assertFalse(HandsFreeBluetoothRoutePolicy.retainProbe(address,
            HandsFreeBluetoothRoutePolicy.select(listOf(output(true, second))), partial))
    }

    @Test fun positivePresenceCannotResolveAnAmbiguousSelectedRoute() {
        val partial = checkNotNull(HandsFreeBluetoothRoutePolicy.inspectPresence(
            listOf(output(true, address), unidentifiedOutput)
        ))
        for (outputs in listOf(
            listOf(output(true, address), unidentifiedOutput),
            listOf(output(true, address), output(true)),
            listOf(output(true, address), output(true, second))
        )) {
            val selected = HandsFreeBluetoothRoutePolicy.select(outputs)
            assertNull(HandsFreeBluetoothRoutePolicy.resolve(selected, phone, partial, address).address)
        }
    }

    @Test fun scoCommunicationRouteOverridesTemporaryPhoneMediaOutput() {
        val selected = HandsFreeBluetoothRoutePolicy.resolve(phone, bluetooth, presence(address), address)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.BLUETOOTH, selected.route)
        assertEquals(address, selected.address)
        val redactedSco = HandsFreeBluetoothRoutePolicy.select(listOf(output(true)))
        val unconfirmed = HandsFreeBluetoothRoutePolicy.resolve(phone, redactedSco, presence(address), address)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN, unconfirmed.route)
        assertNull(unconfirmed.address)
    }

    @Test fun signalTransportFollowsTheSelectedAudioRouteForAnyAddress() {
        for (deviceAddress in listOf(address, second)) {
            for (transport in listOf(HandsFreeBluetoothRoutePolicy.Transport.CLASSIC,
                HandsFreeBluetoothRoutePolicy.Transport.LE)) {
                val media = HandsFreeBluetoothRoutePolicy.select(listOf(
                    HandsFreeBluetoothRoutePolicy.Output(true, deviceAddress, transport = transport)
                ))
                val selected = HandsFreeBluetoothRoutePolicy.resolve(media, phone,
                    presence(deviceAddress), null)
                assertEquals(deviceAddress, selected.address)
                assertEquals(transport, selected.transport)
            }
        }
        // An address alone is not permission to guess Classic or LE transport.
        assertEquals(HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN, bluetooth.transport)
    }

    @Test fun communicationPriorityAlsoCarriesItsOwnTransport() {
        val classic = HandsFreeBluetoothRoutePolicy.select(listOf(
            HandsFreeBluetoothRoutePolicy.Output(true, address,
                transport = HandsFreeBluetoothRoutePolicy.Transport.CLASSIC)
        ))
        val le = HandsFreeBluetoothRoutePolicy.select(listOf(
            HandsFreeBluetoothRoutePolicy.Output(true, second,
                transport = HandsFreeBluetoothRoutePolicy.Transport.LE)
        ))
        val scoPriority = HandsFreeBluetoothRoutePolicy.resolve(le, classic,
            presence(address, second), second)
        assertEquals(address, scoPriority.address)
        assertEquals(HandsFreeBluetoothRoutePolicy.Transport.CLASSIC, scoPriority.transport)
        val leCommunication = HandsFreeBluetoothRoutePolicy.resolve(classic, le,
            presence(address, second), address)
        assertEquals(second, leCommunication.address)
        assertEquals(HandsFreeBluetoothRoutePolicy.Transport.LE, leCommunication.transport)
    }

    @Test fun conflictingOrUnknownTransportCannotBorrowTheKnownMediaKind() {
        val classicOutput = HandsFreeBluetoothRoutePolicy.Output(true, address,
            transport = HandsFreeBluetoothRoutePolicy.Transport.CLASSIC)
        val classic = HandsFreeBluetoothRoutePolicy.select(listOf(classicOutput, classicOutput))
        assertEquals(HandsFreeBluetoothRoutePolicy.Transport.CLASSIC, classic.transport)
        for (other in listOf(HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN,
            HandsFreeBluetoothRoutePolicy.Transport.LE)) {
            val mixed = HandsFreeBluetoothRoutePolicy.select(listOf(classicOutput,
                classicOutput.copy(transport = other)))
            assertEquals(address, mixed.address)
            assertEquals(HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN, mixed.transport)
            val priority = HandsFreeBluetoothRoutePolicy.resolve(classic, mixed,
                presence(address), address)
            assertEquals(HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN, priority.transport)
        }
    }

    @Test fun lostIdentityOrPresenceDoesNotRetainAConfirmedProbeTransport() {
        val classic = HandsFreeBluetoothRoutePolicy.select(listOf(
            HandsFreeBluetoothRoutePolicy.Output(true, address,
                transport = HandsFreeBluetoothRoutePolicy.Transport.CLASSIC)
        ))
        for (inventory in listOf(null, presence())) {
            val unconfirmed = HandsFreeBluetoothRoutePolicy.resolve(classic, phone, inventory, address)
            assertNull(unconfirmed.address)
            assertEquals(HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN, unconfirmed.transport)
        }
        val redactedSco = HandsFreeBluetoothRoutePolicy.select(listOf(
            HandsFreeBluetoothRoutePolicy.Output(true, "",
                transport = HandsFreeBluetoothRoutePolicy.Transport.CLASSIC)
        ))
        assertEquals(HandsFreeBluetoothRoutePolicy.Transport.UNKNOWN,
            HandsFreeBluetoothRoutePolicy.resolve(classic, redactedSco, presence(address), address).transport)
    }

    @Test fun missingCommunicationRouteCannotProvePhoneMode() {
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN,
            HandsFreeBluetoothRoutePolicy.resolve(phone, unknown, presence(address), address).route)
        // The exact selected Bluetooth media route is still usable.
        assertEquals(address,
            HandsFreeBluetoothRoutePolicy.resolve(bluetooth, unknown, presence(address), address).address)
    }

    @Test fun trackedHeadsetDisconnectDoesNotCountAsConfirmedPhoneRecovery() {
        val detached = HandsFreeBluetoothRoutePolicy.resolve(phone, phone, presence(), address)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN, detached.route)
        assertNull(detached.address)
        assertTrue(detached.status.contains("disconnected"))
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN,
            HandsFreeBluetoothRoutePolicy.resolve(bluetooth, phone, presence(), address).route)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN,
            HandsFreeBluetoothRoutePolicy.resolve(phone, phone, null, address).route)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.NON_BLUETOOTH,
            HandsFreeBluetoothRoutePolicy.resolve(phone, phone, presence(address), address).route)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.NON_BLUETOOTH,
            HandsFreeBluetoothRoutePolicy.resolve(phone, phone, presence(), null).route)
    }

    @Test fun unknownRoutesPauseReadsButPhoneAndDisconnectedRoutesReleaseTheProbe() {
        val budget = HandsFreeBluetoothProbeBudget()
        assertTrue(budget.take(address))
        budget.markSuccessful(address)
        for (media in listOf(unknown, bluetooth)) {
            val selected = HandsFreeBluetoothRoutePolicy.resolve(media, phone, presence(address), address)
            assertTrue(HandsFreeBluetoothRoutePolicy.retainProbe(address, selected, presence(address)))
            assertFalse(budget.take(address))
        }
        assertFalse(HandsFreeBluetoothRoutePolicy.retainProbe(address, phone, presence(address)))
        assertTrue(HandsFreeBluetoothRoutePolicy.retainProbe(address, unknown, null))
        assertFalse(HandsFreeBluetoothRoutePolicy.retainProbe(address, unknown, presence()))
        assertFalse(HandsFreeBluetoothRoutePolicy.retainProbe(address,
            HandsFreeBluetoothRoutePolicy.select(listOf(output(true, second))), presence(address, second)))
    }

    @Test fun aSuccessfulReaderCanResumeOnceAfterADeliberateRouteRelease() {
        val budget = HandsFreeBluetoothProbeBudget()
        assertTrue(budget.take(address))
        budget.markSuccessful(address)
        assertFalse(budget.take(address))
        budget.releasedForRouteChange(address)
        assertTrue(budget.take(address))
        repeat(20) {
            budget.observePresent(presence(address))
            assertFalse(budget.take(address))
        }
    }

    @Test fun routeReleaseCannotResetAnUnsupportedReadersRetryBudget() {
        val budget = HandsFreeBluetoothProbeBudget()
        assertTrue(budget.take(address))
        repeat(20) {
            budget.releasedForRouteChange(address)
            assertFalse(budget.take(address))
        }
        budget.observePresent(presence())
        budget.observePresent(presence(address))
        assertTrue(budget.take(address))
        repeat(20) {
            budget.releasedForRouteChange(address)
            assertFalse(budget.take(address))
        }
        assertTrue(budget.exhausted(address))
    }

    @Test fun signalSamplingWaitsForAConfirmedPresentDevice() {
        val pending = HandsFreeBluetoothRoutePolicy.resolve(bluetooth, phone, null, address)
        assertNull(pending.address)
        val ready = HandsFreeBluetoothRoutePolicy.resolve(bluetooth, phone, presence(address), address)
        assertEquals(address, ready.address)
        assertNull(HandsFreeBluetoothRoutePolicy.resolve(unknown, phone, presence(address), address).address)
    }

    @Test fun unavailableRssiNeverBecomesAStrongReading() {
        assertTrue(HandsFreeBluetoothRoutePolicy.validLeRssi(-127))
        assertTrue(HandsFreeBluetoothRoutePolicy.validLeRssi(-75))
        assertTrue(HandsFreeBluetoothRoutePolicy.validLeRssi(20))
        assertFalse(HandsFreeBluetoothRoutePolicy.validLeRssi(127))
        assertFalse(HandsFreeBluetoothRoutePolicy.validLeRssi(-128))
        assertFalse(HandsFreeBluetoothRoutePolicy.validLeRssi(21))
    }

    @Test fun duplicateCallbacksAndMediaSelectionChangesCannotCreateProbeLoops() {
        val budget = HandsFreeBluetoothProbeBudget()
        assertTrue(budget.take(address))
        repeat(20) {
            budget.observePresent(presence(address, second))
            assertFalse(budget.take(address))
        }
        assertTrue(budget.take(second))
        assertFalse(budget.take(address))
    }

    @Test fun partialInventoriesDoNotCreateReconnectAttemptsForOmittedDevices() {
        val budget = HandsFreeBluetoothProbeBudget()
        assertTrue(budget.take(address))
        budget.markSuccessful(address)
        assertTrue(budget.take(second))
        for (outputs in listOf(
            listOf(output(true, second), unidentifiedOutput),
            listOf(output(true, address), output(true)),
            listOf(unidentifiedOutput),
            listOf(output(true, address), output(true, second), unidentifiedOutput)
        )) {
            budget.observePresent(checkNotNull(HandsFreeBluetoothRoutePolicy.inspectPresence(outputs)))
            assertFalse(budget.take(address))
            assertFalse(budget.take(second))
        }
    }

    @Test fun confirmedReappearanceInAPartialInventoryAllowsOnlyTheBoundedRetry() {
        val budget = HandsFreeBluetoothProbeBudget()
        val partialPresent = checkNotNull(HandsFreeBluetoothRoutePolicy.inspectPresence(
            listOf(output(true, address), unidentifiedOutput)
        ))
        val partialUnknown = checkNotNull(HandsFreeBluetoothRoutePolicy.inspectPresence(
            listOf(unidentifiedOutput)
        ))
        assertTrue(budget.take(address))
        budget.observePresent(presence())
        budget.observePresent(partialUnknown)
        assertFalse(budget.take(address))

        // The real disappearance was observed; this exact positive match proves reappearance.
        budget.observePresent(partialPresent)
        assertTrue(budget.take(address))
        assertTrue(budget.exhausted(address))
        budget.observePresent(presence())
        budget.observePresent(partialPresent)
        assertFalse(budget.take(address))
    }

    @Test fun neverSupportedDeviceGetsOnlyTwoRealConnectionAttempts() {
        val budget = HandsFreeBluetoothProbeBudget()
        assertTrue(budget.take(address))
        budget.observePresent(presence())
        assertFalse(budget.take(address))
        budget.observePresent(presence(address))
        assertTrue(budget.take(address))
        assertTrue(budget.exhausted(address))
        repeat(5) {
            budget.observePresent(presence())
            budget.observePresent(presence(address))
            assertFalse(budget.take(address))
        }
    }

    @Test fun successfulDeviceCanRecoverAfterRepeatedRealReconnections() {
        val budget = HandsFreeBluetoothProbeBudget()
        assertTrue(budget.take(address))
        budget.markSuccessful(address)
        repeat(5) {
            assertFalse(budget.take(address))
            budget.observePresent(presence())
            budget.observePresent(presence(address))
            assertTrue(budget.take(address))
            assertFalse(budget.take(address))
            assertFalse(budget.exhausted(address))
        }
        budget.clear()
        assertTrue(budget.take(address))
    }
}
