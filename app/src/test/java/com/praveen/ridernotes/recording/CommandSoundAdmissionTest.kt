package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class CommandSoundAdmissionTest {
    private fun pcm(level: Int, samples: Int = 320) = ShortArray(samples) { if (it % 2 == 0) level.toShort() else (-level).toShort() }

    @Test fun requiresTwoHundredMillisecondsNotOneSpikeOrCallback() {
        val gate = CommandSoundAdmission()
        repeat(50) { assertNull(gate.observe(pcm(300), 320, -35.0)) }
        assertNull(gate.observe(pcm(30_000, 32), 32, -35.0))
        repeat(26) { assertNull(gate.observe(pcm(0), 320, -35.0)) }
        repeat(9) { assertNull(gate.observe(pcm(1_000), 320, -35.0)) }
        assertNotNull(gate.observe(pcm(1_000), 320, -35.0))
    }

    @Test fun actualSamplesRatherThanReadSizesDetermineAdmission() {
        val gate = CommandSoundAdmission()
        assertNull(gate.observe(pcm(1_000, 3_199), 3_199, -35.0))
        assertEquals(0L, gate.observe(pcm(1_000, 1), 1, -35.0))
    }

    @Test fun intermittentSyllablesQualifyWithinHalfSecondButSeparatedSpikesDoNot() {
        val gate = CommandSoundAdmission()
        repeat(5) { assertNull(gate.observe(pcm(1_000), 320, -35.0)) }
        repeat(25) { assertNull(gate.observe(pcm(100), 320, -35.0)) }
        repeat(5) { assertNull(gate.observe(pcm(1_000), 320, -35.0)) }
        repeat(5) { assertNull(gate.observe(pcm(100), 320, -35.0)) }
        repeat(4) { assertNull(gate.observe(pcm(1_000), 320, -35.0)) }
        assertEquals(9_600L, gate.observe(pcm(1_000), 320, -35.0))
    }

    @Test fun changingThresholdAndNewWakeInvalidateOldEvidence() {
        val gate = CommandSoundAdmission()
        repeat(9) { assertNull(gate.observe(pcm(1_000), 320, -35.0)) }
        repeat(9) { assertNull(gate.observe(pcm(1_000), 320, -34.0)) }
        assertNotNull(gate.observe(pcm(1_000), 320, -34.0))
        gate.reset()
        assertNull(gate.observe(pcm(1_000), 320, -34.0))
    }

    @Test fun quietSpeechCanBeEnabledByTheUserSetting() {
        val gate = CommandSoundAdmission()
        repeat(20) { assertNull(gate.observe(pcm(300), 320, -35.0)) }
        repeat(9) { assertNull(gate.observe(pcm(300), 320, -45.0)) }
        assertNotNull(gate.observe(pcm(300), 320, -45.0))
    }

    @Test fun speakerFloorUsesOlderFramesAndNeedsEnoughEvidence() {
        val floor = SpeakerResidualNoiseFloor()
        repeat(74) { floor.observe(pcm(500), 320) }
        assertNull(floor.estimate())
        repeat(25) { floor.observe(pcm(20_000), 320) }
        assertTrue(abs(checkNotNull(floor.estimate()) - (-36.33)) < 0.2)
        floor.reset()
        assertNull(floor.estimate())
    }

    @Test fun adaptiveGateKeepsUserFloorAndCapsMargin() {
        assertEquals(-35.0, commandSoundLevels(-35.0, null).admissionDbfs, 0.0)
        assertEquals(-35.0, commandSoundLevels(-35.0, -60.0).admissionDbfs, 0.0)
        assertEquals(-30.0, commandSoundLevels(-35.0, -38.0).admissionDbfs, 0.0)
        assertEquals(-23.0, commandSoundLevels(-35.0, -12.0).admissionDbfs, 0.0)
        assertEquals(-20.0, commandSoundLevels(-20.0, -12.0).admissionDbfs, 0.0)
        assertTrue(commandSoundLevels(-60.0, null).endpointDbfs < -60.0)
        assertTrue(commandSoundLevels(-35.0, -38.0).endpointDbfs < -30.0)
    }
}
