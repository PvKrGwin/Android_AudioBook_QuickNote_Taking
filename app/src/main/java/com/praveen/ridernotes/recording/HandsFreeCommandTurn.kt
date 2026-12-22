package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceCommand

/**
 * One wake reserves a bounded input turn, including its prompts and Back amount.
 * The controller still owns the lease and timers; this policy only admits exact
 * turn/prompt tokens and preserves the deadline across command windows.
 */
internal class HandsFreeCommandTurn {
    enum class Stage { COMMAND, REWIND_DURATION }

    data class Turn(val lease: ControlLease, val id: Long, val deadlineMs: Long)
    data class Prompt(val lease: ControlLease, val id: Long, val stage: Stage)

    sealed interface Resume {
        data class Ready(val deadlineMs: Long, val stage: Stage) : Resume
        data object Stale : Resume
        data object Expired : Resume
    }

    private var nextId = 0L
    private var turn: Turn? = null
    private var stage = Stage.COMMAND
    private var commandDeadlineMs = 0L
    private var prompt: Prompt? = null
    private var rewindAnswerAfterMs = 0L
    private var rewindAnswerUntilMs = 0L
    private var rewindAnswerHeard = false
    private var cooldownPending = false
    private var cooldownUntilMs = 0L

    @Synchronized
    fun begin(lease: ControlLease, nowMs: Long): Turn? {
        if (lease.owner != ControlOwner.HANDS_FREE || nowMs < 0L || !canWake(nowMs)) return null
        return Turn(lease, ++nextId, nowMs + TOTAL_TIMEOUT_MS).also {
            turn = it
            stage = Stage.COMMAND
            prompt = null
        }
    }

    @Synchronized
    fun current(): Turn? = turn

    @Synchronized
    fun isCurrent(turn: Turn): Boolean = this.turn === turn

    /** Only the completed wake chime opens this window. Noise and duplicate
     * callbacks cannot grant another four seconds or restart the prompt. */
    @Synchronized
    fun openAfterWake(lease: ControlLease, afterMs: Long): Long {
        val active = turn?.takeIf { it.lease == lease } ?: return 0L
        if (stage != Stage.COMMAND || afterMs >= active.deadlineMs) return 0L
        if (commandDeadlineMs == 0L) commandDeadlineMs = minOf(afterMs + COMMAND_WINDOW_MS, active.deadlineMs)
        return commandDeadlineMs
    }

    /** Unrecognized speech can be discarded within the original time budget. */
    @Synchronized
    fun canContinueAfterMiss(lease: ControlLease, nowMs: Long): Boolean =
        turn?.lease == lease && stage == Stage.COMMAND && nowMs < commandDeadlineMs

    /** A recognized Back starts one amount stage without renewing the wake deadline. */
    @Synchronized
    fun prepareRewindDuration(lease: ControlLease, nowMs: Long): Prompt? {
        val active = turn?.takeIf { it.lease == lease } ?: return null
        if (prompt != null || stage != Stage.COMMAND || nowMs >= active.deadlineMs ||
            (commandDeadlineMs != 0L && nowMs >= commandDeadlineMs)) return null
        stage = Stage.REWIND_DURATION
        rewindAnswerHeard = false
        rewindAnswerUntilMs = 0L
        return Prompt(lease, ++nextId, stage).also { prompt = it }
    }

    /** Identity is checked separately from time so expiry can still be claimed once. */
    @Synchronized
    fun isCurrentPrompt(prompt: Prompt): Boolean = this.prompt === prompt && turn?.lease == prompt.lease

    @Synchronized
    fun resume(prompt: Prompt, afterMs: Long): Resume {
        if (!isCurrentPrompt(prompt)) return Resume.Stale
        val active = checkNotNull(turn)
        this.prompt = null
        if (afterMs >= active.deadlineMs) return Resume.Expired
        val deadline = minOf(afterMs + REWIND_WINDOW_MS, active.deadlineMs)
        if (prompt.stage == Stage.REWIND_DURATION) {
            rewindAnswerAfterMs = afterMs
            rewindAnswerUntilMs = deadline
        }
        return Resume.Ready(deadline, prompt.stage)
    }

    /** Only audio after the amount question and its tail counts as an answer. */
    @Synchronized
    fun noteRewindAnswer(lease: ControlLease, nowMs: Long) {
        if (turn?.lease == lease && stage == Stage.REWIND_DURATION && prompt == null &&
            rewindAnswerUntilMs > 0L && nowMs >= rewindAnswerAfterMs && nowMs < rewindAnswerUntilMs) {
            rewindAnswerHeard = true
        }
    }

    /** Only an expired, silent answer window can claim this one terminal command. */
    @Synchronized
    fun takeSilentRewind(lease: ControlLease, nowMs: Long): VoiceCommand.Rewind? {
        if (turn?.lease != lease || stage != Stage.REWIND_DURATION || prompt != null ||
            rewindAnswerUntilMs == 0L || nowMs < rewindAnswerUntilMs || rewindAnswerHeard) return null
        clearTurn()
        return VoiceCommand.Rewind(VoiceCommand.DEFAULT_REWIND_SECONDS)
    }

    /** Terminal input ownership is claimed once; the cue may finish before rearming. */
    @Synchronized
    fun suspend(lease: ControlLease): Boolean {
        if (turn?.lease != lease) return false
        clearTurn()
        cooldownPending = true
        return true
    }

    /** Successful commands and owner cancellation invalidate input without a cooldown. */
    @Synchronized
    fun cancel(lease: ControlLease): Boolean {
        if (turn?.lease != lease) return false
        clearTurn()
        return true
    }

    /** Called only after the controller is free; repeated resume calls cannot move cooldown. */
    @Synchronized
    fun resumeWake(nowMs: Long) {
        clearTurn()
        if (cooldownPending) {
            cooldownUntilMs = nowMs + COOLDOWN_MS
            cooldownPending = false
        }
    }

    @Synchronized
    fun canWake(nowMs: Long): Boolean = turn == null && !cooldownPending && nowMs >= cooldownUntilMs

    @Synchronized
    fun cooldownRemaining(nowMs: Long): Long = if (cooldownPending) COOLDOWN_MS
        else (cooldownUntilMs - nowMs).coerceAtLeast(0L)

    private fun clearTurn() {
        turn = null
        commandDeadlineMs = 0L
        prompt = null
        stage = Stage.COMMAND
        rewindAnswerAfterMs = 0L
        rewindAnswerUntilMs = 0L
        rewindAnswerHeard = false
    }

    companion object {
        const val TOTAL_TIMEOUT_MS = 60_000L
        const val COMMAND_WINDOW_MS = 4_000L
        const val REWIND_WINDOW_MS = 15_000L
        const val COOLDOWN_MS = 5_000L
    }
}
