package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeakerWakeVolumeTest {
    private val policy = SpeakerWakeVolume()
    private val phone = SpeakerWakeVolume.Output(17, 10, 0, 15)

    @Test fun smallDipHasOneDeadlineAndOnlyRestoresOnce() {
        val dip = checkNotNull(policy.begin(phone, 1_000L))
        assertEquals(9, dip.reduced.level)
        assertEquals(3_000L, dip.untilMs)
        assertNull(policy.begin(dip.reduced, 2_999L))
        assertEquals(3_000L, policy.pending?.untilMs)
        assertEquals(10, policy.finish(dip, dip.reduced))
        assertNull(policy.finish(dip, dip.reduced))
    }

    @Test fun neverMuteOrAlterAnUnconfirmedOutput() {
        assertNull(policy.begin(null, 0L))
        assertNull(policy.begin(phone.copy(id = 0), 0L))
        assertNull(policy.begin(phone.copy(level = 0), 0L))
        assertNull(policy.begin(phone.copy(level = 1), 0L))
        assertNull(policy.begin(phone.copy(level = 4, minimum = 3), 0L))
        assertEquals(1, policy.begin(phone.copy(level = 2), 0L)?.reduced?.level)
    }

    @Test fun finerVolumeStepsStillGetASmallChange() {
        val dip = checkNotNull(policy.begin(phone.copy(level = 20, maximum = 30), 0L))
        assertEquals(18, dip.reduced.level)
        assertEquals(20, policy.finish(dip, dip.reduced))
    }

    @Test fun changedRouteManualAdjustmentOrMuteWinsEvenAtTimeout() {
        for (current in listOf(null, phone.copy(id = 22, level = 9), phone.copy(level = 8),
            phone.copy(level = 11), phone.copy(level = 0), phone.copy(maximum = 20, level = 9))) {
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
