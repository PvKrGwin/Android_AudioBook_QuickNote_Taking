package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class CommandSpeechBoundaryTest {
    private val sensitive = commandSoundLevels(-60.0, null)
    private val gate = CommandSpeechBoundary()
    private fun block(level: Int, n: Int = 512) =
        ShortArray(n) { (if (it % 32 < 16) level else -level).toShort() }
    private fun frame(level: Int, probability: Float?, limits: CommandSoundLevels = sensitive) =
        gate.observe(block(level), 512, limits) { probability }

    @Test fun roomAtMinusFiftyFiveDoesNotConsumeTurnOrPreventEndpointAtMinusSixty() {
        repeat(120) { assertNull(frame(59, .01f)) }
        assertTrue(gate.answerEnergy)
        repeat(2) { assertNull(frame(500, .81f)) }
        val start = frame(590, .92f)
        assertEquals(120 * 512L, start)
        assertTrue(gate.speechSupported)
        repeat(15) { frame(59, .05f) }
        assertEquals(CommandUtteranceDecision.KeepListening, commandUtteranceDecision(18 * 512L, gate.quietSamples))
        frame(59, .05f)
        assertEquals(CommandUtteranceDecision.Complete, commandUtteranceDecision(19 * 512L, gate.quietSamples))
    }

    @Test fun energyFallbackRejectsSteadyNoiseAndEndsOnReturnToAmbient() {
        repeat(120) { assertNull(frame(59, null)) }
        repeat(6) { assertNull(frame(600, null)) }
        assertEquals(120 * 512L, frame(410, null))
        assertFalse(gate.speechSupported)
        repeat(16) { frame(59, null) }
        assertTrue(gate.quietSamples >= 8_000)
    }

    @Test fun aShortWordNeedsThreeIndependentSpeechFramesAtTheChosenLevel() {
        val limits = commandSoundLevels(-35.0, null)
        repeat(32) { assertNull(frame(300, .99f, limits)) }
        assertNull(frame(2000, .8f, limits))
        assertNull(frame(2000, .8f, limits))
        repeat(16) { assertNull(frame(80, .02f, limits)) }
        repeat(2) { assertNull(frame(2000, .95f, limits)) }
        assertNotNull(frame(2000, .95f, limits))
    }

    @Test fun partialReadsAndThresholdChangesCannotReuseOrDuplicateSpeechEvidence() {
        var classified = 0
        val pcm = block(1000, 3 * 512)
        for (i in 0 until 1535) {
            assertNull(gate.observe(shortArrayOf(pcm[i]), 1, sensitive) { classified++; .8f })
        }
        assertEquals(2, classified)
        assertEquals(0L, gate.observe(shortArrayOf(pcm.last()), 1, sensitive) { classified++; .8f })
        assertEquals(3, classified)
        gate.reset()
        assertFalse(gate.answerEnergy)
        repeat(2) { assertNull(frame(1000, .9f)) }
        val louder = commandSoundLevels(-40.0, null)
        repeat(2) { assertNull(frame(1000, .9f, louder)) }
        assertEquals(1024L, frame(1000, .9f, louder))
    }

    @Test fun numberAfterShortPauseKeepsTheWholeBackCommandTogether() {
        repeat(6) { frame(1400, .9f) }
        repeat(12) { frame(59, .03f) }
        assertTrue(gate.quietSamples in 1 until 8_000)
        repeat(6) { frame(280, .83f) }
        assertEquals(0, gate.quietSamples)
        repeat(16) { frame(59, .01f) }
        assertTrue(gate.quietSamples >= 8_000)
    }

    @Test fun continuousSpeechStillCannotSubmitATruncatedCommand() {
        repeat(94) { frame(1200, .85f) }
        assertEquals(CommandUtteranceDecision.TooLong, commandUtteranceDecision(94 * 512L, gate.quietSamples))
        gate.reset()
        repeat(60) { assertNull(frame(1600, Float.NaN)) }
    }

    @Test fun muchQuieterOngoingSpeechCanEndOnlyAfterASeparateLongerInterval() {
        repeat(5) { frame(800, .92f) }
        repeat(21) { frame(65, .88f) }
        assertTrue(gate.quietSamples < 8_000)
        assertFalse(gate.endedOverBackground)
        frame(65, .85f)
        assertTrue(gate.endedOverBackground)
        assertEquals(CommandUtteranceDecision.Complete, commandUtteranceDecision(27 * 512L, gate.quietSamples))
        gate.reset()
        repeat(30) { frame(65, .88f) }
        assertEquals(0, gate.quietSamples)
    }

    @Test fun softSpokenNumberAfterBackGetsItsOwnInterval() {
        repeat(6) { frame(1600, .9f) }
        repeat(11) { frame(55, .02f) }
        repeat(14) { frame(170, .92f) }
        assertTrue(gate.quietSamples < 8_000)
        assertFalse(gate.endedOverBackground)
        repeat(3) { frame(650, .81f) }
        assertEquals(0, gate.quietSamples)
        repeat(16) { frame(55, .04f) }
        assertTrue(gate.quietSamples >= 8_000)
        assertFalse(gate.endedOverBackground)
    }

    @Test fun shortBurstOrLoudClickCannotSetTheForegroundForAQuieterVoice() {
        repeat(4) { frame(4000, .95f) }
        repeat(25) { frame(100, .85f) }
        frame(20_000, .93f)
        repeat(25) { frame(100, .85f) }
        assertEquals(0, gate.quietSamples)
    }

    @Test fun competingSpeechAtSimilarLevelStillRequiresAnActualBreak() {
        repeat(8) { frame(660, .91f) }
        repeat(86) { frame(180, .85f) }
        assertEquals(CommandUtteranceDecision.TooLong, commandUtteranceDecision(94 * 512L, gate.quietSamples))
        assertFalse(gate.endedOverBackground)
    }

    @Test fun onlyStandaloneStopMayAskForAnEarlierFinalDecodeAfterARealBreak() {
        repeat(15) { frame(800, .92f) }
        assertFalse(gate.stopReady("STOP", false))
        repeat(11) { frame(50, .05f) }
        assertFalse(gate.stopReady("STOP", false))
        frame(50, .05f)
        assertTrue(gate.stopReady(" STOP ", false))
        assertFalse(gate.stopReady("STOP", true))
        for (text in listOf(null, "Stop now", "don't stop", "Top", "Back", "Stop recording"))
            assertFalse(gate.stopReady(text, false))
        frame(800, .93f)
        assertFalse(gate.stopReady("STOP", false))
    }

    @Test fun backgroundTalkNeedsALongerDropAndSteadySpeechCannotTriggerStop() {
        repeat(20) { frame(800, .92f) }
        repeat(17) { frame(65, .88f) }
        assertFalse(gate.stopReady("stop", false))
        frame(65, .88f)
        assertTrue(gate.stopReady("stop", false))
        gate.reset()
        repeat(30) { frame(59, null) }
        repeat(8) { frame(780, null) }
        repeat(15) { frame(59, null) }
        assertFalse(gate.stopReady("stop", false))
    }

    @Test fun aSoftOnsetCannotPinTheEndpointBelowTheRoomForTheWholeCommand() {
        repeat(3) { frame(65, .88f) }
        repeat(4) { frame(1050, .91f) }
        repeat(16) { frame(59, .08f) }
        assertTrue(gate.quietSamples >= 8000)
        assertEquals(-29.9, gate.loudestDbfs!!, .2)
        assertEquals(.91f, gate.maxSpeech!!, .001f)
        gate.reset()
        assertNull(gate.loudestDbfs)
        assertNull(gate.maxSpeech)
    }
}
