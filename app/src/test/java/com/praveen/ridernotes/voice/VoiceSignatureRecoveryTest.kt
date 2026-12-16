package com.praveen.ridernotes.voice

import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class VoiceSignatureRecoveryTest {
    // Five consistent takes with a shared speaker component and independent variation.
    private val references = List(5) { take ->
        FloatArray(7).apply {
            this[0] = .8f
            this[take + 1] = .6f
        }
    }

    private fun sample(median: Double): FloatArray = FloatArray(7).apply {
        this[0] = (median / .8).toFloat()
        this[6] = sqrt(1.0 - this[0].toDouble() * this[0]).toFloat()
    }

    private val profile = VoiceSignatureProfile(saved = mapOf("hey notes" to references, "stop" to references))

    @Test fun aKnownNativeAliasCanRecoverACloseMedianAtTheChosenThreshold() {
        val match = VoiceSignatureMatch.verify(profile, "hey_wake", "HEY NUTS", sample(.43), 48,
            setOf("hey notes"), knownWakeSpectrum = .95)
        assertEquals(.43, match.score!!, .0001)
        assertTrue(match.centroid!! >= .48)
        assertTrue(match.accepted)
        assertFalse(VoiceSignatureMatch.verify(profile, "hey_wake", "HEY NUTS", sample(.43), 60,
            setOf("hey notes"), knownWakeSpectrum = .99).accepted)
    }

    @Test fun spectrumAloneOrAnUnconfirmedAliasCannotRescueAnInsufficientSpeakerMatch() {
        fun wake(score: Double, spectrum: Double?) = VoiceSignatureMatch.verify(profile, "hey_wake", "Hey Notes",
            sample(score), 48, setOf("hey notes"), knownWakeSpectrum = spectrum)
        assertFalse(wake(.36, .99).accepted)
        assertFalse(wake(.43, .85).accepted)
        assertFalse(wake(.43, null).accepted)
        assertTrue(wake(.56, null).accepted)
        // The verifier withholds the known-wake spectrum for novel aliases.
        assertFalse(VoiceSignatureMatch.verify(profile, "hey_wake", "NOT", sample(.43), 48,
            setOf("hey notes")).accepted)
        assertFalse(VoiceSignatureMatch.verify(profile, "hey_wake", "Hey Notes", null, 48,
            setOf("hey notes"), knownWakeSpectrum = 1.0).accepted)
        val repeated = VoiceSignatureProfile(saved = mapOf("hey notes" to List(5) { references[0] }))
        assertFalse(VoiceSignatureMatch.verify(repeated, "hey_wake", "Hey Notes", sample(.47), 48,
            knownWakeSpectrum = .99).accepted)
    }

    @Test fun bothEnginesAcceptPunctuatedStopWithSpeakerEvidenceOnlyInTheRightWindow() {
        for (engine in VoiceSignatureTextEngine.entries) {
            val result = VoiceSignatureLearnedCommands.resolveHybrid(profile, engine, "Stop.", false, false)
            assertEquals(VoiceCommand.Stop, result.command)
            assertEquals(setOf("stop"), result.phraseIds)
            fun match(score: Double, words: String) = VoiceSignatureMatch.verify(profile,
                result.group!!, words, sample(score), 48, result.phraseIds)
            assertTrue(match(.43, "Stop.").accepted)
            assertFalse(match(.36, "Stop.").accepted)
            assertFalse(match(.43, "Top").accepted)
            assertNull(VoiceSignatureLearnedCommands.resolveHybrid(profile, engine, "Stop.", true, false).command)
            assertNull(VoiceSignatureLearnedCommands.resolveHybrid(profile, engine, "Stop.", false, true).command)
        }
    }
}
