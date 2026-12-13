package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Test

class CommandUtteranceEndpointTest {
    @Test
    fun speakingAtTheCaptureLimitCannotSubmitAnIncompleteBackCommand() {
        assertEquals(CommandUtteranceDecision.TooLong,
            commandUtteranceDecision(utteranceSamples = 48_000, quietSamples = 0))
        assertEquals(CommandUtteranceDecision.TooLong,
            commandUtteranceDecision(utteranceSamples = 48_000, quietSamples = 7_000))
    }

    @Test
    fun aBriefPauseStillAllowsAFollowingNumber() {
        assertEquals(CommandUtteranceDecision.KeepListening,
            commandUtteranceDecision(utteranceSamples = 24_000, quietSamples = 4_800))
    }

    @Test
    fun aCompleteUtteranceCanSubmitOnlyAfterTheSilenceEndpoint() {
        assertEquals(CommandUtteranceDecision.Complete,
            commandUtteranceDecision(utteranceSamples = 32_000, quietSamples = 8_000))
    }
}
