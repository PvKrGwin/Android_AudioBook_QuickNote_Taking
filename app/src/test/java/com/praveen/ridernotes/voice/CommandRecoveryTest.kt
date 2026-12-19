package com.praveen.ridernotes.voice

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class CommandRecoveryTest {
    @Test fun anAdmittedSoftCommandGetsOneBoundedLinearGainWithoutChangingTheSpeakerAudio() {
        val original = FloatArray(16_000) {
            if (it in 3200 until 6400) (if (it % 32 < 16) .0032f else -.0032f) else 0f
        }
        val saved = original.copyOf()
        val leveled = CommandRecovery.normalizedPcm(original, -60.0)!!
        assertArrayEquals(saved, original, 0f)
        assertEquals(original.size, leveled.size)
        assertTrue(leveled[3200].toInt() in 1600..1670)
        assertEquals(-leveled[3200].toInt(), leveled[3216].toInt())
        assertTrue(leveled.take(3200).all { it.toInt() == 0 })
        assertNull(CommandRecovery.normalizedPcm(original, -35.0))
        assertNull(CommandRecovery.normalizedPcm(original, null))
        original[3500] = .25f
        val limited = CommandRecovery.normalizedPcm(original, -60.0)!!
        assertTrue(limited.maxOf { abs(it.toInt()) } <= 29492)
    }

    @Test fun silenceClicksClippingAndNonFiniteAudioAreNotAmplified() {
        val pcm = FloatArray(8000)
        assertNull(CommandRecovery.normalizedPcm(pcm, -60.0))
        pcm[3520] = .02f
        assertNull(CommandRecovery.normalizedPcm(pcm, -60.0))
        pcm.fill(.005f)
        for (invalid in listOf(1f, 4f, Float.NaN, Float.POSITIVE_INFINITY)) {
            pcm[0] = invalid
            assertNull(CommandRecovery.normalizedPcm(pcm, -60.0))
        }
    }

    @Test fun additionalDecoderRequiresAWholeCommandAndRespectsAmountMode() {
        assertEquals(VoiceCommand.Play, CommandRecovery.literal("Play.", false))
        assertEquals(VoiceCommand.Pause, CommandRecovery.literal("Pause!", false))
        assertEquals(VoiceCommand.Stop, CommandRecovery.literal("stop", false))
        assertEquals(VoiceCommand.VolumeUp, CommandRecovery.literal("Volume up", false))
        assertEquals(VoiceCommand.Rewind(20), CommandRecovery.literal("Back 20 seconds", false))
        assertEquals(VoiceCommand.Rewind(30), CommandRecovery.literal("30", true))
        assertEquals(VoiceCommand.ExitHandsFree, CommandRecovery.literal("exit", true))
        assertNull(CommandRecovery.literal("stop", true))
        for (text in listOf("don't stop", "20", "Back 15", "back -20", "play stop", "bus", "way", "clay", "top"))
            assertNull(text, CommandRecovery.literal(text, false))
        assertNull(VoiceSignatureObservation("a", "b").text(VoiceSignatureTextEngine.GOOGLE))
    }

    @Test fun aFailedOrLateDecoderCannotCancelOrRepeatTheOtherResult() {
        val google = VoiceSignatureTextEngine.GOOGLE
        val scrib = VoiceSignatureTextEngine.SCRIB
        for ((first, second) in listOf(google to scrib, scrib to google)) {
            val slow = CommandFallbacks(true)
            assertFalse(slow.shouldFinish(first, null))
            assertFalse(slow.shouldFinish(first, VoiceCommand.Stop))
            assertTrue(slow.shouldFinish(second, VoiceCommand.Play))
            val fast = CommandFallbacks(true)
            assertTrue(fast.shouldFinish(first, VoiceCommand.Stop))
            assertFalse(fast.shouldFinish(second, VoiceCommand.Play))
            val missed = CommandFallbacks(true)
            assertFalse(missed.shouldFinish(first, null))
            assertTrue(missed.shouldFinish(second, null))
        }
        val onlyScrib = CommandFallbacks(false)
        assertFalse(onlyScrib.shouldFinish(google, VoiceCommand.Record))
        assertTrue(onlyScrib.shouldFinish(scrib, null))
    }
}
