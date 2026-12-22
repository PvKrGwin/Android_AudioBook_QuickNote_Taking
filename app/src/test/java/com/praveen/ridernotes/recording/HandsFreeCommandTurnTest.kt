package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.HandsFreeCommandTurn.Resume
import com.praveen.ridernotes.recording.HandsFreeCommandTurn.Stage
import com.praveen.ridernotes.voice.VoiceCommand
import org.junit.Assert.*
import org.junit.Test

class HandsFreeCommandTurnTest {
    private val lease = ControlLease("wake", ControlOwner.HANDS_FREE)
    private val nextLease = ControlLease("next-wake", ControlOwner.HANDS_FREE)

    @Test fun silentAmountUsesTenSecondsOnlyAtItsAnswerDeadlineAndOnlyOnce() {
        val policy = HandsFreeCommandTurn()
        policy.begin(lease, 0L)
        val prompt = policy.prepareRewindDuration(lease, 1_000L)!!
        assertNull(policy.takeSilentRewind(lease, 2_000L))
        assertEquals(Resume.Ready(18_000L, Stage.REWIND_DURATION), policy.resume(prompt, 3_000L))
        assertNull(policy.takeSilentRewind(lease, 17_999L))
        assertNull(policy.takeSilentRewind(nextLease, 18_000L))
        assertEquals(VoiceCommand.Rewind(10), policy.takeSilentRewind(lease, 18_000L))
        // The window timer and whole-turn timer cannot both execute the default.
        assertNull(policy.takeSilentRewind(lease, 60_000L))
        assertFalse(policy.suspend(lease))
        assertNull(policy.current())
        assertEquals(Resume.Stale, policy.resume(prompt, 60_000L))
        assertTrue(policy.canWake(60_000L))
    }

    @Test fun silentAmountCanFinishAtTheOriginalTotalDeadlineWithoutExtendingIt() {
        val policy = HandsFreeCommandTurn()
        val turn = policy.begin(lease, 0L)!!
        val prompt = policy.prepareRewindDuration(lease, 58_000L)!!
        assertEquals(Resume.Ready(60_000L, Stage.REWIND_DURATION), policy.resume(prompt, 59_000L))
        assertEquals(60_000L, turn.deadlineMs)
        assertNull(policy.takeSilentRewind(lease, 59_999L))
        assertEquals(VoiceCommand.Rewind(10), policy.takeSilentRewind(lease, 60_000L))
        assertFalse(policy.isCurrent(turn))
    }

    @Test fun attemptedAmountCannotBecomeASilentDefaultOrNewCommand() {
        val policy = HandsFreeCommandTurn()
        policy.begin(lease, 0L)
        policy.openAfterWake(lease, 100L)
        val prompt = policy.prepareRewindDuration(lease, 1_000L)!!
        policy.resume(prompt, 2_000L)
        policy.noteRewindAnswer(lease, 3_000L)
        assertFalse(policy.canContinueAfterMiss(lease, 3_001L))
        assertEquals(0L, policy.openAfterWake(lease, 3_002L))
        assertNull(policy.takeSilentRewind(lease, 17_000L))
        assertNull(policy.takeSilentRewind(lease, 60_000L))
        assertTrue(policy.suspend(lease))
    }

    @Test fun cueTailAndStaleOwnerSpeechDoNotCountAsAnAmountResponse() {
        val policy = HandsFreeCommandTurn()
        policy.begin(lease, 0L)
        val prompt = policy.prepareRewindDuration(lease, 1_000L)!!
        policy.noteRewindAnswer(lease, 1_500L)
        policy.resume(prompt, 3_080L)
        policy.noteRewindAnswer(lease, 3_079L)
        policy.noteRewindAnswer(nextLease, 4_000L)
        assertEquals(VoiceCommand.Rewind(10), policy.takeSilentRewind(lease, 18_080L))
    }

    @Test fun commandSilenceAndAnUnopenedOrExpiredQuestionCannotDefault() {
        val policy = HandsFreeCommandTurn()
        policy.begin(lease, 0L)
        assertNull(policy.takeSilentRewind(lease, 15_000L))
        val prompt = policy.prepareRewindDuration(lease, 59_000L)!!
        assertNull(policy.takeSilentRewind(lease, 60_000L))
        assertEquals(Resume.Expired, policy.resume(prompt, 60_000L))
        assertNull(policy.takeSilentRewind(lease, 60_001L))
        assertTrue(policy.suspend(lease))
    }

    @Test fun completionCancellationAndANewWakeInvalidateAnOldSilentAmount() {
        val policy = HandsFreeCommandTurn()
        policy.begin(lease, 0L)
        val prompt = policy.prepareRewindDuration(lease, 1_000L)!!
        policy.resume(prompt, 2_000L)
        // A supported amount, Exit, or owner cancellation ends this input turn.
        assertTrue(policy.cancel(lease))
        assertNull(policy.takeSilentRewind(lease, 17_000L))
        policy.begin(nextLease, 18_000L)
        val nextPrompt = policy.prepareRewindDuration(nextLease, 19_000L)!!
        policy.resume(nextPrompt, 20_000L)
        assertNull(policy.takeSilentRewind(lease, 35_000L))
        assertEquals(VoiceCommand.Rewind(10), policy.takeSilentRewind(nextLease, 35_000L))
    }

    @Test fun fourSecondsStartAfterTheChimeAndMissesDoNotRenewTheWindow() {
        val policy = HandsFreeCommandTurn()
        val turn = policy.begin(lease, 0L)!!
        assertFalse(policy.canContinueAfterMiss(lease, 2_000L))
        // Include a long headset handoff and playback before the microphone opens.
        assertEquals(11_500L, policy.openAfterWake(lease, 7_500L))
        for (now in listOf(8_000L, 10_500L, 11_499L)) {
            assertTrue(policy.canContinueAfterMiss(lease, now))
            assertEquals(11_500L, policy.openAfterWake(lease, now))
            assertFalse(policy.canContinueAfterMiss(nextLease, now))
        }
        assertFalse(policy.canContinueAfterMiss(lease, 11_500L))
        assertNull(policy.prepareRewindDuration(lease, 11_500L))
        assertTrue(policy.suspend(lease))
        assertFalse(policy.suspend(lease))
        assertFalse(policy.isCurrent(turn))
        assertEquals(0L, policy.openAfterWake(lease, 11_501L))
        assertFalse(policy.canWake(100_000L))
    }

    @Test fun explicitBackAtLastMillisecondKeepsItsSeparateAmountQuestion() {
        val policy = HandsFreeCommandTurn()
        val turn = policy.begin(lease, 1_000L)!!
        assertEquals(61_000L, turn.deadlineMs)
        assertEquals(7_000L, policy.openAfterWake(lease, 3_000L))
        val amountPrompt = policy.prepareRewindDuration(lease, 6_999L)!!
        assertEquals(Stage.REWIND_DURATION, amountPrompt.stage)
        assertNull(policy.prepareRewindDuration(lease, 7_000L))
        assertEquals(Resume.Ready(27_000L, Stage.REWIND_DURATION), policy.resume(amountPrompt, 12_000L))
        assertNull(policy.prepareRewindDuration(lease, 12_001L))
        assertSame(turn, policy.current())
    }

    @Test fun copiedAndDuplicatePromptsCannotReopenTheSameLease() {
        val policy = HandsFreeCommandTurn()
        val turn = policy.begin(lease, 0L)!!
        val prompt = policy.prepareRewindDuration(lease, 1_000L)!!
        assertTrue(policy.isCurrentPrompt(prompt))
        assertFalse(policy.isCurrentPrompt(prompt.copy()))
        assertEquals(Resume.Stale, policy.resume(prompt.copy(), 2_000L))
        assertEquals(Resume.Ready(17_000L, Stage.REWIND_DURATION), policy.resume(prompt, 2_000L))
        assertEquals(Resume.Stale, policy.resume(prompt, 2_001L))
        assertSame(turn, policy.current())
        assertTrue(turn.id < prompt.id)
    }

    @Test fun exactExpiryConsumesOnlyTheCurrentPromptAndLeavesOneTerminalClaim() {
        val policy = HandsFreeCommandTurn()
        val turn = policy.begin(lease, 1_000L)!!
        val question = policy.prepareRewindDuration(lease, 60_999L)!!
        // Identity remains true even at expiry; resume makes the clock decision.
        assertTrue(policy.isCurrentPrompt(question))
        assertEquals(Resume.Expired, policy.resume(question, 61_000L))
        assertFalse(policy.isCurrentPrompt(question))
        assertEquals(Resume.Stale, policy.resume(question, 61_001L))
        assertSame(turn, policy.current())
        assertNull(policy.prepareRewindDuration(lease, 61_000L))
        assertTrue(policy.suspend(lease))
        assertFalse(policy.suspend(lease))
    }

    @Test fun deadlineIsNeverRenewedByLatePreparationOrACommandWindowNearExpiry() {
        val late = HandsFreeCommandTurn()
        val turn = late.begin(lease, 0L)!!
        assertEquals(0L, late.openAfterWake(lease, 60_000L))
        assertNull(late.prepareRewindDuration(lease, 60_000L))
        assertFalse(late.canWake(120_000L))
        assertNull(late.begin(nextLease, 120_000L))
        assertSame(turn, late.current())

        val timely = HandsFreeCommandTurn()
        timely.begin(lease, 0L)
        assertEquals(60_000L, timely.openAfterWake(lease, 59_999L))
        assertFalse(timely.canContinueAfterMiss(lease, 60_000L))
    }

    @Test fun cooldownStartsAfterTheTerminalCueAndRepeatedResumeDoesNotMoveIt() {
        val policy = HandsFreeCommandTurn()
        policy.begin(lease, 1_000L)
        assertTrue(policy.suspend(lease))
        assertFalse(policy.cancel(lease))
        assertFalse(policy.canWake(100_000L))
        assertEquals(5_000L, policy.cooldownRemaining(100_000L))

        policy.resumeWake(100_000L)
        assertEquals(5_000L, policy.cooldownRemaining(100_000L))
        policy.resumeWake(100_001L)
        policy.resumeWake(102_000L)
        assertEquals(3_000L, policy.cooldownRemaining(102_000L))
        assertNull(policy.begin(nextLease, 104_999L))
        assertFalse(policy.canWake(104_999L))
        assertEquals(1L, policy.cooldownRemaining(104_999L))
        policy.resumeWake(104_999L)
        assertTrue(policy.canWake(105_000L))
        assertEquals(0L, policy.cooldownRemaining(105_000L))
        policy.resumeWake(105_000L)
        assertNotNull(policy.begin(nextLease, 105_000L))
    }

    @Test fun successfulCommandCancellationAndNewLeaseRestoreTheCommandBudget() {
        val policy = HandsFreeCommandTurn()
        val old = policy.begin(lease, 0L)!!
        assertEquals(5_000L, policy.openAfterWake(lease, 1_000L))
        assertTrue(policy.cancel(lease))
        assertFalse(policy.cancel(lease))
        assertTrue(policy.canWake(2_001L))
        assertEquals(0L, policy.cooldownRemaining(2_001L))
        val next = policy.begin(nextLease, 3_000L)!!
        assertTrue(next.id > old.id)
        assertFalse(policy.isCurrent(old))
        assertFalse(policy.isCurrent(next.copy()))
        assertTrue(policy.isCurrent(next))
        assertEquals(63_000L, next.deadlineMs)
        assertEquals(8_500L, policy.openAfterWake(nextLease, 4_500L))
        assertFalse(policy.canContinueAfterMiss(lease, 4_600L))
        assertTrue(policy.canContinueAfterMiss(nextLease, 4_600L))
    }

    @Test fun staleOldLeaseAndPromptCannotMutateTheNextWake() {
        val policy = HandsFreeCommandTurn()
        val old = policy.begin(lease, 0L)!!
        val oldPrompt = policy.prepareRewindDuration(lease, 1_000L)!!
        assertTrue(policy.cancel(lease))
        val next = policy.begin(nextLease, 2_000L)!!
        val nextPrompt = policy.prepareRewindDuration(nextLease, 3_000L)!!

        assertFalse(policy.isCurrent(old))
        assertFalse(policy.cancel(lease))
        assertFalse(policy.suspend(lease))
        assertNull(policy.prepareRewindDuration(lease, 4_000L))
        assertEquals(0L, policy.openAfterWake(lease, 4_000L))
        assertEquals(Resume.Stale, policy.resume(oldPrompt, 100_000L))
        assertSame(next, policy.current())
        assertTrue(policy.isCurrentPrompt(nextPrompt))
        assertEquals(Resume.Ready(20_000L, Stage.REWIND_DURATION), policy.resume(nextPrompt, 5_000L))
    }

    @Test fun suspensionInvalidatesAPendingCueBeforeItCanReopenInput() {
        val policy = HandsFreeCommandTurn()
        policy.begin(lease, 0L)
        val prompt = policy.prepareRewindDuration(lease, 1_000L)!!
        assertTrue(policy.suspend(lease))
        assertFalse(policy.isCurrentPrompt(prompt))
        assertEquals(Resume.Stale, policy.resume(prompt, 2_000L))
        assertNull(policy.current())
        assertFalse(policy.canWake(2_000L))
    }

    @Test fun freeControllerResumeInvalidatesInputWithoutInventingACooldown() {
        val policy = HandsFreeCommandTurn()
        val turn = policy.begin(lease, 0L)!!
        val prompt = policy.prepareRewindDuration(lease, 1_000L)!!
        policy.resumeWake(2_000L)
        assertFalse(policy.isCurrent(turn))
        assertEquals(Resume.Stale, policy.resume(prompt, 2_000L))
        assertTrue(policy.canWake(2_000L))
        assertEquals(0L, policy.cooldownRemaining(2_000L))
        assertNotNull(policy.begin(nextLease, 2_000L))
    }

    @Test fun anActiveTurnCannotBeReplacedOrStartedForAnotherInputOwner() {
        val policy = HandsFreeCommandTurn()
        for (owner in ControlOwner.entries.filter { it != ControlOwner.HANDS_FREE }) {
            assertNull(policy.begin(ControlLease("other-$owner", owner), 0L))
        }
        val turn = policy.begin(lease, 0L)!!
        assertNull(policy.begin(lease, 1_000L))
        assertNull(policy.begin(nextLease, 1_000L))
        assertSame(turn, policy.current())
    }
}
