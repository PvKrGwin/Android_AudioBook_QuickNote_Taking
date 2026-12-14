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
        assertNull(HandsFreeBluetoothRoutePolicy.presentAddresses(null))
        assertNull(HandsFreeBluetoothRoutePolicy.presentAddresses(listOf(output(true))))
        assertNull(HandsFreeBluetoothRoutePolicy.presentAddresses(listOf(output(true, address), output(true))))
        assertNull(HandsFreeBluetoothRoutePolicy.presentAddresses(
            listOf(HandsFreeBluetoothRoutePolicy.Output(false, "", known = false))
        ))
        assertEquals(emptySet<String>(), HandsFreeBluetoothRoutePolicy.presentAddresses(emptyList()))
        assertEquals(emptySet<String>(), HandsFreeBluetoothRoutePolicy.presentAddresses(listOf(output(false))))
        assertEquals(setOf(address), HandsFreeBluetoothRoutePolicy.presentAddresses(
            listOf(output(true, address), output(true, address.lowercase()), output(false))
        ))
    }

    @Test fun scoCommunicationRouteOverridesTemporaryPhoneMediaOutput() {
        val selected = HandsFreeBluetoothRoutePolicy.resolve(phone, bluetooth, setOf(address), address)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.BLUETOOTH, selected.route)
        assertEquals(address, selected.address)
        val redactedSco = HandsFreeBluetoothRoutePolicy.select(listOf(output(true)))
        val unconfirmed = HandsFreeBluetoothRoutePolicy.resolve(phone, redactedSco, setOf(address), address)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN, unconfirmed.route)
        assertNull(unconfirmed.address)
    }

    @Test fun missingCommunicationRouteCannotProvePhoneMode() {
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN,
            HandsFreeBluetoothRoutePolicy.resolve(phone, unknown, setOf(address), address).route)
        // The exact selected Bluetooth media route is still usable.
        assertEquals(address,
            HandsFreeBluetoothRoutePolicy.resolve(bluetooth, unknown, setOf(address), address).address)
    }

    @Test fun trackedHeadsetDisconnectDoesNotCountAsConfirmedPhoneRecovery() {
        val detached = HandsFreeBluetoothRoutePolicy.resolve(phone, phone, emptySet(), address)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN, detached.route)
        assertNull(detached.address)
        assertTrue(detached.status.contains("disconnected"))
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN,
            HandsFreeBluetoothRoutePolicy.resolve(bluetooth, phone, emptySet(), address).route)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.UNKNOWN,
            HandsFreeBluetoothRoutePolicy.resolve(phone, phone, null, address).route)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.NON_BLUETOOTH,
            HandsFreeBluetoothRoutePolicy.resolve(phone, phone, setOf(address), address).route)
        assertEquals(HandsFreeBluetoothRoutePolicy.Route.NON_BLUETOOTH,
            HandsFreeBluetoothRoutePolicy.resolve(phone, phone, emptySet(), null).route)
    }

    @Test fun temporaryUnknownAndPhoneRoutesKeepTheExistingProbeWithoutAnotherAttempt() {
        val budget = HandsFreeBluetoothProbeBudget()
        assertTrue(budget.take(address))
        budget.markSuccessful(address)
        for (media in listOf(unknown, phone, bluetooth)) {
            val selected = HandsFreeBluetoothRoutePolicy.resolve(media, phone, setOf(address), address)
            assertTrue(HandsFreeBluetoothRoutePolicy.retainProbe(address, selected.address, setOf(address)))
            assertFalse(budget.take(address))
        }
        assertTrue(HandsFreeBluetoothRoutePolicy.retainProbe(address, null, null))
        assertFalse(HandsFreeBluetoothRoutePolicy.retainProbe(address, null, emptySet()))
        assertFalse(HandsFreeBluetoothRoutePolicy.retainProbe(address, second, setOf(address, second)))
    }

    @Test fun signalSamplingWaitsForAConfirmedPresentDevice() {
        val pending = HandsFreeBluetoothRoutePolicy.resolve(bluetooth, phone, null, address)
        assertNull(pending.address)
        val ready = HandsFreeBluetoothRoutePolicy.resolve(bluetooth, phone, setOf(address), address)
        assertEquals(address, ready.address)
        assertNull(HandsFreeBluetoothRoutePolicy.resolve(unknown, phone, setOf(address), address).address)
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
            budget.observePresent(setOf(address, second))
            assertFalse(budget.take(address))
        }
        assertTrue(budget.take(second))
        assertFalse(budget.take(address))
    }

    @Test fun neverSupportedDeviceGetsOnlyTwoRealConnectionAttempts() {
        val budget = HandsFreeBluetoothProbeBudget()
        assertTrue(budget.take(address))
        budget.observePresent(emptySet())
        assertFalse(budget.take(address))
        budget.observePresent(setOf(address))
        assertTrue(budget.take(address))
        assertTrue(budget.exhausted(address))
        repeat(5) {
            budget.observePresent(emptySet())
            budget.observePresent(setOf(address))
            assertFalse(budget.take(address))
        }
    }

    @Test fun successfulDeviceCanRecoverAfterRepeatedRealReconnections() {
        val budget = HandsFreeBluetoothProbeBudget()
        assertTrue(budget.take(address))
        budget.markSuccessful(address)
        repeat(5) {
            assertFalse(budget.take(address))
            budget.observePresent(emptySet())
            budget.observePresent(setOf(address))
            assertTrue(budget.take(address))
            assertFalse(budget.take(address))
            assertFalse(budget.exhausted(address))
        }
        budget.clear()
        assertTrue(budget.take(address))
    }
}
