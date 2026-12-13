package com.praveen.ridernotes.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaVolumeAdjustmentTest {
    private fun state(
        current: Int = 60,
        minimum: Int = 0,
        maximum: Int = 100,
        output: MediaVolumeOutput = MediaVolumeOutput.LOCAL,
        absolute: Boolean = true,
        routeId: String? = null
    ) = MediaVolumeState(output, minimum, maximum, current, absolute, routeId)

    @Test
    fun tenPercentagePointsAreAbsoluteAndDoNotScaleWithCurrentVolume() {
        assertEquals(50, MediaVolumeAdjustment.create(state(), increase = false)!!.target)
        assertEquals(70, MediaVolumeAdjustment.create(state(), increase = true)!!.target)
        assertEquals(10, MediaVolumeAdjustment.create(state(current = 20), increase = false)!!.target)
        assertEquals(30, MediaVolumeAdjustment.create(state(current = 20), increase = true)!!.target)

        val offsetRange = MediaVolumeAdjustment.create(state(70, 10, 110), increase = false)!!
        assertEquals(60, offsetRange.target)
        assertEquals(50, offsetRange.percentage)
    }

    @Test
    fun hardwareStepsRoundToNearestAndReportActualRepresentablePercent() {
        val phone = state(current = 9, maximum = 15)
        val down = MediaVolumeAdjustment.create(phone, increase = false)!!
        val up = MediaVolumeAdjustment.create(phone, increase = true)!!
        assertEquals(7, down.target)
        assertEquals(47, down.percentage)
        assertEquals(11, up.target)
        assertEquals(73, up.percentage)

        val remote = state(current = 12, maximum = 20, output = MediaVolumeOutput.REMOTE)
        assertEquals(10, MediaVolumeAdjustment.create(remote, increase = false)!!.target)
        assertEquals(50, MediaVolumeAdjustment.create(remote, increase = false)!!.percentage)

        assertEquals(2, MediaVolumeAdjustment.create(state(current = 1, maximum = 3), true)!!.target)
        assertEquals(0, MediaVolumeAdjustment.create(state(current = 1, maximum = 3), false)!!.target)
    }

    @Test
    fun clampsAtLimitsWithoutWritingOrClaimingAnotherChange() {
        assertEquals(0, MediaVolumeAdjustment.create(state(current = 4), false)!!.target)
        assertEquals(100, MediaVolumeAdjustment.create(state(current = 96), true)!!.target)
        val writes = mutableListOf<Int>()
        for ((current, increase) in listOf(0 to false, 100 to true)) {
            val request = MediaVolumeAdjustment.create(state(current), increase)!!
            request.writeIfNeeded(writes::add)
            assertFalse(request.changesVolume)
            assertEquals(MediaVolumeConfirmation.CONFIRMED, request.confirm(state(current), false))
        }
        assertTrue(writes.isEmpty())
        MediaVolumeAdjustment.create(state(), false)!!.writeIfNeeded(writes::add)
        assertEquals(listOf(50), writes)
    }

    @Test
    fun fixedRelativeAndInvalidRangesCannotProduceAWrite() {
        for (invalid in listOf(
            state(absolute = false),
            state(output = MediaVolumeOutput.REMOTE, absolute = false),
            state(current = -1),
            state(current = 101),
            state(current = 0, maximum = 0),
            state(current = 0, minimum = -1),
            state(current = 0, minimum = 10, maximum = 5)
        )) {
            assertNull(MediaVolumeAdjustment.create(invalid, increase = true))
            assertNull(MediaVolumeAdjustment.create(invalid, increase = false))
        }
        assertNotNull(MediaVolumeAdjustment.create(state(output = MediaVolumeOutput.REMOTE), false))
        assertEquals(
            1_932_735_282,
            MediaVolumeAdjustment.create(state(Int.MAX_VALUE, maximum = Int.MAX_VALUE), false)!!.target
        )
    }

    @Test
    fun readbackMustReachRequestedValueBeforeReportingSuccess() {
        val request = MediaVolumeAdjustment.create(state(), false)!!
        assertEquals(MediaVolumeConfirmation.WAITING, request.confirm(state(), false))
        assertEquals(MediaVolumeConfirmation.WAITING, request.confirm(state(55), false))
        assertEquals(MediaVolumeConfirmation.NOT_CONFIRMED, request.confirm(state(), true))
        assertEquals(MediaVolumeConfirmation.NOT_CONFIRMED, request.confirm(state(55), true))
        assertEquals(MediaVolumeConfirmation.CONFIRMED, request.confirm(state(50), false))
    }

    @Test
    fun changedRouteOrCapabilityNeverConfirmsARequestForTheOldOutput() {
        val original = state(output = MediaVolumeOutput.REMOTE, routeId = "living-room")
        val request = MediaVolumeAdjustment.create(original, false)!!
        for (changed in listOf(
            original.copy(current = 50, output = MediaVolumeOutput.LOCAL),
            original.copy(current = 50, routeId = "bedroom"),
            original.copy(current = 50, maximum = 80),
            original.copy(current = 50, minimum = 1),
            original.copy(current = 50, canSetAbsolute = false)
        )) assertEquals(MediaVolumeConfirmation.OUTPUT_CHANGED, request.confirm(changed, false))
    }

    @Test
    fun realPausedMediaIsEligibleButEmptySessionsAndAssistantPlaceholdersAreNot() {
        assertTrue(volumeMediaAvailable(true, isPlaying = true, isPaused = false, hasItem = false))
        assertTrue(volumeMediaAvailable(true, isPlaying = false, isPaused = true, hasItem = true))
        assertFalse(volumeMediaAvailable(true, isPlaying = false, isPaused = true, hasItem = false))
        assertFalse(volumeMediaAvailable(true, isPlaying = false, isPaused = false, hasItem = true))
        assertFalse(volumeMediaAvailable(false, isPlaying = true, isPaused = false, hasItem = true))
        assertFalse(volumeMediaAvailable(false, isPlaying = false, isPaused = true, hasItem = true))
    }
}
