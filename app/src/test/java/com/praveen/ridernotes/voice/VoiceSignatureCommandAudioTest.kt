package com.praveen.ridernotes.voice

import com.praveen.ridernotes.recording.CommandSoundAdmission
import org.junit.Assert.*
import org.junit.Test

class VoiceSignatureCommandAudioTest {
    // 10 frames at 59 / 32768 RMS are just above -55 dBFS.
    private fun command(level: Int = 59, frames: Int = 10) = ShortArray(16_000) { i ->
        if (i in 3200 until 3200 + frames * 320) {
            (if (i % 80 < 40) level else -level).toShort()
        } else 0
    }

    private fun ShortArray.normalized() = FloatArray(size) { this[it] / 32768f }

    @Test fun admittedQuietCommandKeepsSpeechAndPaddingWithoutRelaxingWakeOrEnrollment() {
        val samples = command()
        assertEquals(3200L, CommandSoundAdmission().observe(samples, samples.size, -55.0))
        val audio = samples.normalized()
        assertNull(VoiceSignatureAudio.trimmed(audio))
        assertNull(VoiceSignatureAudio.trimmed(audio, -50.0))
        assertArrayEquals(audio.copyOfRange(2400, 7200), VoiceSignatureAudio.trimmed(audio, -55.0), 0f)
    }

    @Test fun normalTrimStillExcludesQuietBackgroundAndKeepsTheSameSamples() {
        val audio = command(level = 2000).normalized()
        audio.fill(.002f, 0, 1600)
        val ordinary = checkNotNull(VoiceSignatureAudio.trimmed(audio))
        assertArrayEquals(ordinary, VoiceSignatureAudio.trimmed(audio, -55.0), 0f)
    }

    @Test fun loudOnsetCannotHideAQuietCommandOrReplaceItsDuration() {
        val audio = command().normalized()
        audio.fill(.1f, 3200, 3520)
        assertNull(VoiceSignatureAudio.trimmed(audio))
        assertNotNull(VoiceSignatureAudio.trimmed(audio, -55.0))
        assertNull(VoiceSignatureAudio.trimmed(command(frames = 9).normalized(), -55.0))
    }

    @Test fun unsupportedLevelsCannotRelaxTheScreen() {
        val audio = command(level = 33).normalized()
        assertNotNull(VoiceSignatureAudio.trimmed(audio, -60.0))
        for (level in listOf(-61.0, -19.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertNull(VoiceSignatureAudio.trimmed(audio, level))
        }
    }

    @Test fun quietFallbackStillRejectsInvalidClippedSilentAndOverlongInput() {
        assertNull(VoiceSignatureAudio.trimmed(FloatArray(16_000), -55.0))
        assertNull(VoiceSignatureAudio.trimmed(FloatArray(3199) { .002f }, -55.0))
        assertNull(VoiceSignatureAudio.trimmed(FloatArray(80_000) { .002f }, -55.0))
        assertNull(VoiceSignatureAudio.trimmed(command().normalized().apply { this[0] = Float.NaN }, -55.0))
        assertNull(VoiceSignatureAudio.trimmed(command().normalized().apply { fill(1f, 0, 161) }, -55.0))
    }
}
