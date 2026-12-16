package com.praveen.ridernotes.voice

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VoiceSignatureObservationsTest {
    private val vector = floatArrayOf(1f, 0f)
    private fun train(profile: VoiceSignatureProfile, phrase: String,
                      local: String?, scrib: String?, repeats: Int = 5): VoiceSignatureProfile {
        val id = VoiceSignatureCatalog.find(phrase)!!.id
        var next = profile
        repeat(5) { i ->
            next = next.withSample(id, vector, if (i < repeats) VoiceSignatureObservation(local, scrib)
                else VoiceSignatureObservation(phrase, phrase))
        }
        return next.saveCompleted()
    }

    @Test fun measurementsRepresentTheCapturedSignalNotASpeakerIdentityClaim() {
        val pcm = FloatArray(16000) { (.12 * sin(2 * PI * 180 * it / 16000)).toFloat() }
        val a = VoiceSignatureAcousticAnalyzer.analyze(pcm)
        assertEquals(1000.0, a.durationMs, .01)
        assertEquals(180.0, a.pitchHz!![1], 3.0)
        assertTrue(a.bandFractions[0] > .85)
        assertEquals(1.0, a.bandFractions.sum(), .0001)
        assertTrue(a.rmsDbfs < a.peakDbfs)
    }

    @Test fun actualDecoderStringsAndAcousticsRoundTripWithEachVector() {
        val a = VoiceSignatureAcousticAnalyzer.analyze(FloatArray(8000) {
            (.1 * sin(2 * PI * 210 * it / 16000)).toFloat()
        })
        var profile = VoiceSignatureProfile()
        repeat(5) { profile = profile.withSample("play", vector, VoiceSignatureObservation("Plei!", "Plough.", a)) }
        val saved = profile.saveCompleted()
        val restored = VoiceSignatureProfileCodec.decode(VoiceSignatureProfileCodec.encode(saved))
        assertEquals(VoiceSignatureObservation("Plei!", "Plough.", a), restored.savedObservations["play"]!!.first())
        assertEquals(5, restored.saved["play"]!!.size)
        assertTrue(restored.retry("play").draftObservations.isEmpty())
        assertEquals(5, restored.refreshAll().savedObservations["play"]!!.size)
    }

    @Test fun oldProfilesWithoutObservationsRemainReadable() {
        val bytes = java.io.ByteArrayOutputStream().use { buffer ->
            java.io.DataOutputStream(buffer).use {
                it.writeUTF(VOICE_SIGNATURE_MODEL_ID)
                it.writeInt(1)
                it.writeUTF("play")
                it.writeInt(5)
                repeat(5) { _ -> it.writeInt(2); it.writeFloat(1f); it.writeFloat(0f) }
                it.writeInt(0)
            }
            buffer.toByteArray()
        }
        val restored = VoiceSignatureProfileCodec.decode(bytes)
        assertEquals(5, restored.saved["play"]!!.size)
        assertTrue(restored.savedObservations.isEmpty())
    }

    @Test fun aliasesRequireRepeatedSavedEngineSpecificEvidence() {
        val profile = train(VoiceSignatureProfile(), "Play", "Plei", "Plough", 2)
        val resolved = VoiceSignatureLearnedCommands.resolve(profile, VoiceSignatureTextEngine.LOCAL,
            "Plei!", false, false)
        assertEquals(VoiceCommand.Play, resolved.command)
        assertEquals(setOf("play"), resolved.phraseIds)
        assertFalse(VoiceSignatureMatch.verify(profile, "play", "Plei", floatArrayOf(0f, 1f),
            65, resolved.phraseIds).accepted)
        assertNull(VoiceSignatureLearnedCommands.resolve(profile, VoiceSignatureTextEngine.SCRIB,
            "Plei!", false, false).command)
        assertNull(VoiceSignatureLearnedCommands.resolve(train(VoiceSignatureProfile(), "Play", "Plei", null, 1),
            VoiceSignatureTextEngine.LOCAL, "Plei", false, false).command)
        assertNull(VoiceSignatureLearnedCommands.resolve(profile.copy(saved = emptyMap()),
            VoiceSignatureTextEngine.LOCAL, "Plei", false, false).command)
    }

    @Test fun collisionsAndCommandStageCannotBeBypassed() {
        var profile = train(VoiceSignatureProfile(), "Play", "Pause", "Plei")
        assertTrue(VoiceSignatureLearnedCommands.resolve(profile, VoiceSignatureTextEngine.LOCAL,
            "Pause", false, false).conflict)
        profile = train(profile, "Pause", "Plei", "Plei")
        assertTrue(VoiceSignatureLearnedCommands.resolve(profile, VoiceSignatureTextEngine.SCRIB,
            "Plei", false, false).conflict)
        assertNull(VoiceSignatureLearnedCommands.resolve(profile, VoiceSignatureTextEngine.SCRIB,
            "Plei", true, false).command)
        val duration = train(VoiceSignatureProfile(), "Forty", "Forest!", "Forty")
        assertNull(VoiceSignatureLearnedCommands.resolve(duration, VoiceSignatureTextEngine.LOCAL,
            "Forest!", false, false).command)
        assertEquals(VoiceCommand.Rewind(40), VoiceSignatureLearnedCommands.resolve(duration,
            VoiceSignatureTextEngine.LOCAL, "Forest!", false, true).command)
    }

    @Test fun genericAliasesDoNotAuthorizePersonalizedCommands() {
        val profile = train(VoiceSignatureProfile(), "Play", "Plei", "Plough")
        assertEquals(VoiceCommand.Play, VoiceCommand.parseAfterWake("clay"))
        assertNull(VoiceSignatureLearnedCommands.resolve(profile, VoiceSignatureTextEngine.LOCAL,
            "clay", false, false).command)
        assertEquals(VoiceCommand.Play, VoiceSignatureLearnedCommands.resolve(profile,
            VoiceSignatureTextEngine.LOCAL, "Play", false, false).command)
        assertNull(VoiceSignatureLearnedCommands.resolve(profile, VoiceSignatureTextEngine.LOCAL,
            "Resume", false, false).command)
        val learned = train(VoiceSignatureProfile(), "Pause", "clay", "Pause")
        assertEquals(VoiceCommand.Pause, VoiceSignatureLearnedCommands.resolve(learned,
            VoiceSignatureTextEngine.LOCAL, "clay", false, false).command)
        assertNull(VoiceSignatureLearnedCommands.resolve(learned, VoiceSignatureTextEngine.SCRIB,
            "clay", false, false).command)
    }

    @Test fun nativeWakeCandidatesNeedOwnSavedWords() {
        val profile = train(VoiceSignatureProfile(), "Rider Notes", "Right note", "Raider notes")
        assertEquals("rider_wake", VoiceSignatureLearnedCommands.resolveWake(profile,
            VoiceSignatureTextEngine.LOCAL, "Right note").group)
        assertEquals("rider_wake", VoiceSignatureLearnedCommands.resolveWake(profile,
            VoiceSignatureTextEngine.SCRIB, "Raider notes").group)
        assertNull(VoiceSignatureLearnedCommands.resolveWake(profile,
            VoiceSignatureTextEngine.LOCAL, "Radar nuts").group)
        assertNull(VoiceSignatureLearnedCommands.resolveWake(profile,
            VoiceSignatureTextEngine.LOCAL, "Raider notes").group)
        assertEquals("rider_wake", VoiceSignatureLearnedCommands.resolveWake(profile,
            VoiceSignatureTextEngine.LOCAL, "Rider Notes").group)
    }

    @Test fun inlineBackNeedsTheCompleteEnrolledShortcut() {
        val profile = train(VoiceSignatureProfile(), "Rider Back", "Radar bag", "Rider Back")
        assertEquals(VoiceCommand.RequestRewindDuration, VoiceSignatureLearnedCommands.resolve(profile,
            VoiceSignatureTextEngine.LOCAL, "Radar bag", true, false).command)
        assertNull(VoiceSignatureLearnedCommands.resolve(profile, VoiceSignatureTextEngine.LOCAL,
            "Radar bag 40", true, false).command)
        val timed = train(profile, "Rider Back forty", "Radar bag 40", "Rider Back forty")
        assertEquals(VoiceCommand.Rewind(40), VoiceSignatureLearnedCommands.resolve(timed,
            VoiceSignatureTextEngine.LOCAL, "Radar bag 40", true, false).command)
        assertNull(VoiceSignatureLearnedCommands.resolve(timed, VoiceSignatureTextEngine.LOCAL,
            "Radar bag 50", true, false).command)
    }

}
