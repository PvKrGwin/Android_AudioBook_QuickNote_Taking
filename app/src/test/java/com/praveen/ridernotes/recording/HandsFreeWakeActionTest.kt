package com.praveen.ridernotes.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeWakeActionTest {
    private val lease = ControlLease("wake-turn", ControlOwner.HANDS_FREE)

    @Test fun individualRecordingNeedsAnAudibleCueAndTheCurrentWindow() {
        for (individual in listOf(false, true)) {
            for (played in listOf(false, true)) {
                for (current in listOf(false, true)) {
                    if (played && current) continue
                    assertEquals(HandsFreeWakeAction.FAIL, afterHandsFreeWakeCue(played, current, individual))
                }
            }
        }
        assertEquals(HandsFreeWakeAction.ASK, afterHandsFreeWakeCue(true, true, individualOnly = false))
        assertEquals(HandsFreeWakeAction.RECORD_INDIVIDUAL, afterHandsFreeWakeCue(true, true, individualOnly = true))
    }

    @Test fun rejectedCommandLeavesTheOriginalDeadlineAndRetryAvailable() {
        val turn = HandsFreeCommandTurn()
        val initial = checkNotNull(turn.begin(lease, 500L))
        assertEquals(IgnoredPitchAction.KEEP_LISTENING, turn.ignorePitch(lease, false, 2_000L))
        assertTrue(turn.isCurrent(initial))
        assertTrue(turn.prepareRetry(lease, 3_000L) != null)
        assertEquals(initial.deadlineMs, turn.current()?.deadlineMs)
    }

    @Test fun rejectedRewindAnswerCannotTriggerTheSilentDefault() {
        val turn = HandsFreeCommandTurn()
        checkNotNull(turn.begin(lease, 0L))
        val prompt = checkNotNull(turn.prepareRewindDuration(lease, 1_000L))
        val ready = turn.resume(prompt, 2_000L) as HandsFreeCommandTurn.Resume.Ready
        assertEquals(IgnoredPitchAction.KEEP_LISTENING, turn.ignorePitch(lease, false, 3_000L))
        assertNull(turn.takeSilentRewind(lease, ready.deadlineMs))
    }

    @Test fun rejectedInlineBackCancelsItsShortcutWithoutOpeningACommand() {
        val turn = HandsFreeCommandTurn()
        checkNotNull(turn.begin(lease, 0L))
        assertEquals(IgnoredPitchAction.CANCEL_SHORTCUT, turn.ignorePitch(lease, true, 1_000L))
        assertNull(turn.takeSilentRewind(lease, 15_000L))
    }
}
