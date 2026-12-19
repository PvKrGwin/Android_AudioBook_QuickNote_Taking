package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceSignatureLearnedCommands
import com.praveen.ridernotes.voice.VoiceSignatureProfile
import com.praveen.ridernotes.voice.VoiceSignatureTextEngine
import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeListeningPreferences
import org.junit.Assert.*
import org.junit.Test

class WakeSpeechWindowTest {
    @Test fun requiringEnrollmentIsExplicitAndDependsOnVoiceComparison() {
        val normal = WakeListeningPreferences.Options()
        assertFalse(normal.requiresEnrolledWake)
        assertFalse(normal.copy(savedWakesOnly = true).requiresEnrolledWake)
        assertFalse(normal.copy(personalVoiceEnabled = true).requiresEnrolledWake)
        assertTrue(normal.copy(personalVoiceEnabled = true, savedWakesOnly = true).requiresEnrolledWake)
    }

    @Test fun shortSyllablesCanScheduleAKeywordCheckAcrossDroppedFrames() {
        val wake = WakeSpeechWindow()
        val recording = RecordingSpeechConfidence()
        for (p in listOf(.8f, .10f, .95f, .25f, .9f)) {
            wake.observe(p)
            assertNotEquals(RecordingSpeechActivity.SPEECH, recording.accept(p, 512))
        }
        assertEquals(RecordingSpeechActivity.SPEECH, wake.activity)
        repeat(10) { wake.observe(.01f) }
        assertEquals(RecordingSpeechActivity.NO_SPEECH, wake.activity)
    }

    @Test fun aSpikeOrStaleFramesCannotQualify() {
        val wake = WakeSpeechWindow()
        repeat(2) { wake.observe(.99f) }
        wake.reset()
        wake.observe(.92f)
        assertNotEquals(RecordingSpeechActivity.SPEECH, wake.activity)
        repeat(5) { wake.observe(.1f) }
        assertEquals(RecordingSpeechActivity.NO_SPEECH, wake.activity)
        wake.observe(Float.NaN)
        assertEquals(RecordingSpeechActivity.NO_SPEECH, wake.activity)
    }

    @Test fun textRecoveryWithoutEnrollmentIsLiteralAndCannotEatAnInterruption() {
        for (address in VoiceWakeAddress.entries)
            assertEquals(address, VoiceSignatureLearnedCommands.literalWake(address.displayName + "!"))
        for (words in listOf("hey", "hey nodes", "play hey notes", "hey notes stop", "hey well notes"))
            assertNull(VoiceSignatureLearnedCommands.literalWake(words))
        val profile = VoiceSignatureProfile(saved = mapOf("hey notes" to List(5) { floatArrayOf(1f) }))
        for (text in listOf("hey no notes", "hey uh notes", "hey a notes", "hey play notes"))
            for (engine in VoiceSignatureTextEngine.entries)
                assertNull(text, VoiceSignatureLearnedCommands.fallbackWake(profile, engine, text))
    }

    @Test fun onlyConfirmedHeadphonesGetTheShortTailAfterCompletion() {
        assertEquals(20L, wakeOutputTailMs(true))
        assertEquals(120L, wakeOutputTailMs(false))
    }
}
