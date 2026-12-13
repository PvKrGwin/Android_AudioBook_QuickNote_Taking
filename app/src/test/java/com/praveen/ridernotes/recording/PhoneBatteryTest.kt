package com.praveen.ridernotes.recording

import android.os.BatteryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneBatteryTest {
    private fun percent(
        level: Int = 14,
        scale: Int = 100,
        present: Boolean = true,
        plugged: Int = 0,
        onlyWhenUnplugged: Boolean = false
    ): Int? = PhoneBattery.decodePercent(level, scale, present, plugged, onlyWhenUnplugged)

    @Test
    fun externalPowerSuppressesOnlyTheUnpluggedGuardValue() {
        for (source in listOf(
            BatteryManager.BATTERY_PLUGGED_AC,
            BatteryManager.BATTERY_PLUGGED_USB,
            BatteryManager.BATTERY_PLUGGED_WIRELESS,
            BatteryManager.BATTERY_PLUGGED_DOCK
        )) {
            assertEquals(14, percent(plugged = source))
            assertNull(percent(plugged = source, onlyWhenUnplugged = true))
        }
        assertEquals(14, percent(onlyWhenUnplugged = true))
    }

    @Test
    fun scaledPercentagesKeepTheExistingIntegerThresholdBehavior() {
        assertEquals(14, percent(level = 29, scale = 200, onlyWhenUnplugged = true))
        assertEquals(15, percent(level = 30, scale = 200, onlyWhenUnplugged = true))
        assertEquals(0, percent(level = 0))
        assertEquals(100, percent(level = Int.MAX_VALUE, scale = Int.MAX_VALUE))
    }

    @Test
    fun absentAndInvalidBatteryDataRemainUnavailable() {
        assertNull(percent(present = false))
        assertNull(percent(level = -1))
        assertNull(percent(level = 101))
        assertNull(percent(scale = 0))
        assertNull(percent(scale = -1))
        assertNull(percent(level = -1, scale = 0, plugged = -1, onlyWhenUnplugged = true))
    }

    @Test
    fun unknownPowerSourceKeepsTheLegacyUnpluggedOnlyBehavior() {
        assertEquals(14, percent(plugged = -1))
        assertNull(percent(plugged = -1, onlyWhenUnplugged = true))
    }
}
