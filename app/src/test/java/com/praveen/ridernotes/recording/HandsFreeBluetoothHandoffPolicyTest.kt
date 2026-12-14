package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeBluetoothHandoffPolicyTest {
    private val headset = "AA:BB:CC:DD:EE:FF"
    private val other = "11:22:33:44:55:66"
    private val policy = HandsFreeBluetoothHandoffPolicy()

    @Test fun anUnarmedPolicyCannotInventAHandoffFromConnectedDevices() {
        assertFalse(policy.allowsRouteGap(setOf(headset), null, 1_000L))
        assertFalse(policy.allowsRouteGap(setOf(headset), headset, 1_000L))
        assertNull(policy.address)
        assertNull(policy.deadlineMs)
    }

    @Test fun aKnownHeadsetCanBridgePhoneOrUnknownRouteSelectionWithinTheFixedWindow() {
        policy.begin(" aa:bb:cc:dd:ee:ff ", 1_000L)
        assertEquals(headset, policy.address)
        assertEquals(16_000L, policy.deadlineMs)
        assertTrue(policy.allowsRouteGap(setOf("aa:bb:cc:dd:ee:ff"), null, 1_000L))
        assertTrue(policy.allowsRouteGap(setOf(headset, other), " aa:bb:cc:dd:ee:ff ", 1_000L))
        assertTrue(policy.allowsRouteGap(setOf(headset), null, 15_999L))
        assertEquals(16_000L, policy.deadlineMs)
    }

    @Test fun missingCompatiblePortsEndTheWindowEvenIfTheHeadsetLaterReappears() {
        policy.begin(headset, 1_000L)
        assertTrue(policy.allowsRouteGap(setOf(headset), null, 2_000L))
        assertFalse(policy.allowsRouteGap(emptySet(), headset, 2_001L))
        assertFalse(policy.allowsRouteGap(setOf(headset), headset, 2_002L))
        assertNull(policy.address)
        assertNull(policy.deadlineMs)
    }

    @Test fun anotherAvailableHeadsetCannotStandInForTheNominatedPair() {
        policy.begin(headset, 1_000L)
        assertFalse(policy.allowsRouteGap(setOf(other), null, 1_001L))
        assertFalse(policy.allowsRouteGap(setOf(headset, other), null, 1_002L))
    }

    @Test fun selectingAnotherBluetoothDeviceEndsTheWindowEvenWhenBothArePresent() {
        policy.begin(headset, 1_000L)
        assertFalse(policy.allowsRouteGap(setOf(headset, other), other, 1_001L))
        assertFalse(policy.allowsRouteGap(setOf(headset), headset, 1_002L))
    }

    @Test fun redactedOrInvalidNominationsCannotArmAndClearAnEarlierWindow() {
        for (invalid in listOf(null, "", "  ", "00:00:00:00:00:00", "02:00:00:00:00:00", "headset")) {
            policy.begin(headset, 1_000L)
            policy.begin(invalid, 1_001L)
            assertNull(policy.address)
            assertNull(policy.deadlineMs)
            assertFalse(policy.allowsRouteGap(setOf(headset), null, 1_002L))
        }
    }

    @Test fun anExplicitlyUnknownSelectedBluetoothDeviceIsNotAnAbsentRoute() {
        for (invalid in listOf("", "00:00:00:00:00:00", "02:00:00:00:00:00", "unknown")) {
            policy.begin(headset, 1_000L)
            assertFalse(policy.allowsRouteGap(setOf(headset), invalid, 1_001L))
            assertNull(policy.deadlineMs)
        }
    }

    @Test fun theDeadlineIsExclusiveAndRepeatedMissingRouteObservationsNeverRenewIt() {
        policy.begin(headset, 1_000L, timeoutMs = 3_000L)
        for (now in listOf(1_000L, 2_000L, 3_000L, 3_999L)) {
            assertTrue(policy.allowsRouteGap(setOf(headset), null, now))
            assertEquals(4_000L, policy.deadlineMs)
        }
        assertFalse(policy.allowsRouteGap(setOf(headset), null, 4_000L))
        assertFalse(policy.allowsRouteGap(setOf(headset), headset, 4_001L))
        assertNull(policy.deadlineMs)
    }

    @Test fun duplicateBeginCallbacksCannotExtendTheOriginalDeadline() {
        policy.begin(headset, 1_000L, timeoutMs = 3_000L)
        policy.begin(headset, 3_900L)
        assertEquals(4_000L, policy.deadlineMs)
        assertTrue(policy.allowsRouteGap(setOf(headset), null, 3_999L))
        policy.begin(headset, 4_000L)
        assertNull(policy.deadlineMs)
        assertFalse(policy.allowsRouteGap(setOf(headset), null, 4_001L))
    }

    @Test fun aDifferentNominationCannotReplaceAnUnfinishedHandoff() {
        policy.begin(headset, 1_000L)
        policy.begin(other, 1_001L)
        assertFalse(policy.allowsRouteGap(setOf(headset, other), other, 1_002L))
        assertNull(policy.address)
    }

    @Test fun backwardElapsedObservationsCannotReviveTheHandoff() {
        policy.begin(headset, 1_000L)
        assertFalse(policy.allowsRouteGap(setOf(headset), null, 999L))
        assertFalse(policy.allowsRouteGap(setOf(headset), null, 1_001L))
        policy.begin(headset, 2_000L)
        assertTrue(policy.allowsRouteGap(setOf(headset), null, 2_500L))
        assertFalse(policy.allowsRouteGap(setOf(headset), null, 2_499L))
        assertFalse(policy.allowsRouteGap(setOf(headset), null, 2_501L))
    }

    @Test fun duplicateBeginWithBackwardElapsedTimeInvalidatesTheWindow() {
        policy.begin(headset, 1_000L)
        assertTrue(policy.allowsRouteGap(setOf(headset), null, 2_000L))
        policy.begin(headset, 1_999L)
        assertFalse(policy.allowsRouteGap(setOf(headset), null, 2_001L))
        assertNull(policy.deadlineMs)
    }

    @Test fun invalidTimeoutsAndOverflowFailClosedInsteadOfArmingAnUnboundedWindow() {
        for ((now, timeout) in listOf(
            1_000L to 0L,
            1_000L to -1L,
            1_000L to 15_001L,
            1_000L to Long.MAX_VALUE,
            -1L to 1_000L,
            Long.MAX_VALUE to 1L
        )) {
            policy.begin(headset, 0L)
            policy.begin(headset, now, timeout)
            assertNull(policy.address)
            assertNull(policy.deadlineMs)
            assertFalse(policy.allowsRouteGap(setOf(headset), null, 1_000L))
        }
    }

    @Test fun verifiedPcmCleanupAllowsALaterIndependentHandoffWithANewDeadline() {
        policy.begin(headset, 1_000L)
        assertTrue(policy.allowsRouteGap(setOf(headset), headset, 2_000L))
        policy.clear()
        policy.clear()
        assertFalse(policy.allowsRouteGap(setOf(headset), null, 2_001L))
        policy.begin(other, 20_000L)
        assertEquals(other, policy.address)
        assertEquals(35_000L, policy.deadlineMs)
        assertTrue(policy.allowsRouteGap(setOf(other), null, 34_999L))
        assertFalse(policy.allowsRouteGap(setOf(other), null, 35_000L))
    }
}
