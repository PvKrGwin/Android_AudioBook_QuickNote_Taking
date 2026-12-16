package com.praveen.ridernotes.voice

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VoiceSignatureHybridTest {
    private val vector = floatArrayOf(1f, 0f)
    private fun train(phrase: String, alias: String): VoiceSignatureProfile {
        val id = VoiceSignatureCatalog.find(phrase)!!.id
        var profile = VoiceSignatureProfile()
        repeat(5) { profile = profile.withSample(id, vector, VoiceSignatureObservation(alias, alias)) }
        return profile.saveCompleted()
    }

    @Test fun defaultCommandsStayAvailableWithPartialOrAbsentEnrollment() {
        val profile = train("Play", "Plei")
        val engine = VoiceSignatureTextEngine.LOCAL
        assertEquals(VoiceCommand.Play, VoiceSignatureLearnedCommands.resolveHybrid(null, engine, "Play", false, false).command)
        val clay = VoiceSignatureLearnedCommands.resolveHybrid(profile, engine, "clay", false, false)
        assertEquals(VoiceCommand.Play, clay.command)
        assertEquals(setOf("play"), clay.phraseIds)
        val pause = VoiceSignatureLearnedCommands.resolveHybrid(profile, engine, "Pause", false, false)
        assertEquals(VoiceCommand.Pause, pause.command)
        assertTrue(pause.phraseIds.orEmpty().isEmpty())
        val resume = VoiceSignatureLearnedCommands.resolveHybrid(profile, engine, "Resume", false, false)
        assertEquals(VoiceCommand.Play, resume.command)
        assertTrue(resume.phraseIds.orEmpty().isEmpty())
        assertEquals(VoiceCommand.Play, VoiceSignatureLearnedCommands.resolveHybrid(profile, engine, "Plei", false, false).command)
    }

    @Test fun defaultMeaningCannotBeOverriddenByLearnedAlias() {
        val profile = train("Pause", "clay")
        assertEquals(VoiceCommand.Play, VoiceSignatureLearnedCommands.resolveHybrid(profile,
            VoiceSignatureTextEngine.LOCAL, "clay", false, false).command)
    }

    @Test fun wakeLookupRequiresOneCompleteAddressAndPreservesEveryAlias() {
        for (address in VoiceWakeAddress.entries) {
            for (name in address.spokenNames) for (suffix in VoiceWakeAddress.noteVariants) {
                val words = "$name $suffix"
                assertEquals(words, address.wakeKeyword, VoiceSignatureCatalog.wakeGroup(words))
            }
        }
        assertEquals("hey_wake", VoiceSignatureCatalog.wakeGroup("  HEY,\tNOTES! "))
        assertEquals("tik_tik_wake", VoiceSignatureCatalog.wakeGroup("Tik-Tik… Notes"))
        listOf("", "HERE WE GO", "Hey", "Notes", "HeyNotes", "say Hey Notes", "Hey Notes stop",
            "Hey Notes Panda Notes", "Panda Back").forEach { words ->
            assertNull(words, VoiceSignatureCatalog.wakeGroup(words))
        }
    }

    @Test fun normalizationExpandsOnlyStandaloneSupportedNumbers() {
        assertEquals("rewind ten twenty thirty forty fifty sixty seconds",
            VoiceSignatureCatalog.normalize(" REWIND 10,20 / 30\t40-50 60 seconds!"))
        assertEquals("x10 20x 130 40s 500 65", VoiceSignatureCatalog.normalize("X10 20X 130 40s 500 65"))
    }

    @Test fun fallbackOnlyUsesEnrolledWakeGroupsAndBoundedWholePhrase() {
        val profile = train("Rider Notes", "Right note")
        val engine = VoiceSignatureTextEngine.LOCAL
        val radar = VoiceSignatureLearnedCommands.fallbackWake(profile, engine, "Radar nuts")
        assertEquals("rider_wake", radar?.group)
        assertFalse(radar!!.novel)
        assertTrue(VoiceSignatureLearnedCommands.fallbackWake(profile, engine, "Right note")!!.novel)
        assertTrue(VoiceSignatureLearnedCommands.fallbackWake(profile, engine, "Rider nots") != null)
        assertNull(VoiceSignatureLearnedCommands.fallbackWake(profile, engine, "Panda Notes"))
        assertNull(VoiceSignatureLearnedCommands.fallbackWake(profile, engine, "Please open the door"))
        assertNull(VoiceSignatureLearnedCommands.fallbackWake(profile, engine, "Rider Notes stop"))
        assertFalse(VoiceSignatureLearnedCommands.hasSavedWake(VoiceSignatureProfile()))
        assertTrue(VoiceSignatureLearnedCommands.hasSavedWake(profile))
    }

    @Test fun robustSpectrumLimitsBriefSpikeAndIsGainIndependent() {
        val clean = listOf(.05, .30, .35, .15, .10, .05)
        val spike = listOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        val robust = VoiceSignatureSpectralMatch.robustBands(List(19) { clean } + listOf(spike))
        assertEquals(1.0, VoiceSignatureSpectralMatch.similarity(robust, clean)!!, 1e-9)
        assertEquals(1.0, VoiceSignatureSpectralMatch.similarity(clean.map { it * 10 }, clean)!!, 1e-9)
        val pcm = FloatArray(16000) { (.18 * sin(2 * PI * 180 * it / 16000) +
            .08 * sin(2 * PI * 1200 * it / 16000)).toFloat() }
        val a = VoiceSignatureAcousticAnalyzer.analyze(pcm)
        val b = VoiceSignatureAcousticAnalyzer.analyze(FloatArray(pcm.size) { pcm[it] * .25f })
        assertTrue(VoiceSignatureSpectralMatch.similarity(a.bandFractions, b.bandFractions)!! > .999)
    }
}
