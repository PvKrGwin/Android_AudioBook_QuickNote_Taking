package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.WakeArrayInput.Mapping
import com.praveen.ridernotes.recording.WakeArrayInput.Position
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeArrayInputTest {
    private val left = Mapping("bottom", 0, true, true, Position(0.0, 0.0, 0.0))
    private val right = Mapping("top", 1, true, true, Position(0.06, 0.08, 0.0))

    @Test fun derivesDelayBoundInChannelOrderFromPhysicalSpacing() {
        val pair = WakeArrayInput.checkPair(2, listOf(right, left))
        assertEquals("bottom", pair.left)
        assertEquals("top", pair.right)
        assertTrue(pair.knownSpacing)
        assertEquals(5, pair.maxLagSamples)
    }

    @Test fun unknownGeometryUsesDefaultAndLargeArraysAreBounded() {
        for (position in listOf(null, left.position, Position(Double.NaN, 0.0, 0.0))) {
            val pair = WakeArrayInput.checkPair(2, listOf(left, right.copy(position = position)))
            assertFalse(pair.knownSpacing)
            assertEquals(10, pair.maxLagSamples)
        }
        val wide = right.copy(position = Position(0.6, 0.0, 0.0))
        assertEquals(16, WakeArrayInput.checkPair(2, listOf(left, wide)).maxLagSamples)
    }

    @Test fun twoElementsOfOneDeviceCanShareAPortAndDescription() {
        val a = left.copy(mic = "phone", group = 0, index = 0, deviceId = 12)
        val b = right.copy(mic = "phone", group = 0, index = 1, deviceId = 12)
        val pair = WakeArrayInput.checkPair(2, listOf(b, a))
        assertTrue(pair.left != pair.right)
        assertEquals(5, pair.maxLagSamples)
        assertEquals(pair, WakeArrayInput.checkPair(2, listOf(a, b)))
        assertFalse(pair == WakeArrayInput.checkPair(2, listOf(a.copy(channel = 1), b.copy(channel = 0))))
    }

    @Test fun partialUnknownAndConflictingElementIdsCannotProveASecondMic() {
        val a = left.copy(mic = "same", group = 0, index = 0, deviceId = 12)
        val b = right.copy(mic = "same", group = 0, index = 1, deviceId = 12)
        for (invalid in listOf(b.copy(index = null), b.copy(group = -1), b.copy(index = -1),
            b.copy(index = 0, mic = "alias", deviceId = 23), b.copy(direct = false))) {
            assertTrue(runCatching { WakeArrayInput.checkPair(2, listOf(a, invalid)) }.isFailure)
        }
        val other = b.copy(group = null, index = null, deviceId = 23)
        assertNotNull(WakeArrayInput.checkPair(2, listOf(a, other)))
        assertTrue(runCatching {
            WakeArrayInput.checkPair(2, listOf(a.copy(deviceId = null), other))
        }.isFailure)
    }

    @Test fun rejectsAmbiguousMappingsAndProcessedOrExternalInputs() {
        fun rejected(vararg entries: Mapping, channels: Int = 2) {
            val result = runCatching { WakeArrayInput.checkPair(channels, entries.toList()) }
            assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        }
        rejected(left, right, channels = 1)
        rejected(left)
        rejected(left, right, left.copy(mic = "third"))
        rejected(left, right.copy(channel = 0))
        rejected(left, right.copy(mic = left.mic))
        rejected(left.copy(mic = ""), right)
        rejected(left, right.copy(direct = false))
        rejected(left.copy(builtIn = false), right)
    }

    @Test fun sustainedDuplicateOrDeadChannelTriggersFallbackAcrossReads() {
        val audio = ShortArray(1000) { (it + 1).toShort() }
        val quiet = ShortArray(1000)
        for (other in listOf(audio.copyOf(), quiet, ShortArray(1000) { (-it - 1).toShort() })) {
            val check = WakeArrayInput.SignalCheck()
            repeat(3) { assertNull(check.observe(audio, other, audio.size)) }
            assertNotNull(check.observe(audio, other, audio.size))
        }
    }

    @Test fun sharedSilenceAndBriefDuplicatesAreInconclusive() {
        val check = WakeArrayInput.SignalCheck()
        val quiet = ShortArray(5000)
        val audio = ShortArray(5000) { 3 }
        assertNull(check.observe(quiet, quiet, quiet.size))
        assertNull(check.observe(audio, audio, 3000))
        assertNull(check.observe(audio, ShortArray(5000) { 2 }, audio.size))
        assertNull(check.observe(audio, audio, 3000))
    }
}
