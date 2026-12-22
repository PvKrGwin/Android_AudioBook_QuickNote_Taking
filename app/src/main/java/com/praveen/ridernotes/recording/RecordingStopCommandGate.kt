package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceCommand

/**
 * One recording owns this gate. A bare ending command is admitted only after an
 * addressed wake, never from ordinary dictation. The cue and its acoustic tail
 * are excluded, and every callback belongs to one bounded wake generation.
 */
internal class RecordingStopCommandGate {
    enum class Keyword { WAKE, ADDRESSED_STOP, BARE_STOP, ADDRESSED_EXIT, BARE_EXIT }
    enum class Phase {
        WAITING_WAKE, WAITING_CUE, CUE_PLAYING, COMMAND_WINDOW, SUSPENSION_CUE,
        CONTINUATION_CUE, CONTINUATION_WINDOW, CONTINUED_CUE, STOPPED, CLOSED
    }
    sealed interface Event {
        data class WakeDetected(val generation: Long, val words: String) : Event
        data class CueRequested(val generation: Long, val words: String) : Event
        data class RewindAmountRequested(val generation: Long, val words: String) : Event
        data class ContinuationRequested(val generation: Long, val deadlineMs: Long) : Event
        data class ContinuationAnswered(
            val generation: Long, val reply: RecordingContinuationReply, val words: String,
            val deadlineMs: Long, val acceptedAtMs: Long
        ) : Event
        data class ContinuationTimedOut(val generation: Long) : Event
        data class Stop(
            val words: String,
            val command: VoiceCommand = VoiceCommand.Stop,
            val source: String = "Local keyword detector"
        ) : Event
        data class Expired(val generation: Long, val announceSuspended: Boolean = false) : Event
    }

    var phase: Phase = Phase.WAITING_WAKE
        private set
    var generation: Long = 0L
        private set
    var awaitingRewindDuration: Boolean = false
        private set
    private var rewindResponseHeard = false
    val awaitingContinuation: Boolean get() = phase == Phase.CONTINUATION_CUE || phase == Phase.CONTINUATION_WINDOW
    private var continuationDeadlineMs = 0L
    private var continuationRetryUsed = false
    private var wakeWords = ""
    private var wakeAtMs = 0L
    private var cueAtMs = 0L
    private var opensAtMs = 0L
    private var expiresAtMs = 0L
    private var suspensionAtMs = 0L
    private var wakeAfterMs = 0L
    private var quietSamples = 0

    fun acceptsAudio(nowMs: Long): Boolean = when (phase) {
        Phase.WAITING_WAKE -> nowMs >= wakeAfterMs
        Phase.WAITING_CUE -> true
        Phase.COMMAND_WINDOW, Phase.CONTINUATION_WINDOW -> nowMs >= opensAtMs && nowMs < expiresAtMs
        else -> false
    }

    fun suppressesCueAudio(nowMs: Long): Boolean = phase == Phase.CUE_PLAYING ||
        phase == Phase.CONTINUATION_CUE || phase == Phase.CONTINUED_CUE || phase == Phase.SUSPENSION_CUE || (phase == Phase.WAITING_WAKE && nowMs < wakeAfterMs) ||
        ((phase == Phase.COMMAND_WINDOW || phase == Phase.CONTINUATION_WINDOW) && (nowMs < opensAtMs || nowMs >= expiresAtMs))

    fun bareCommandGeneration(nowMs: Long): Long? =
        generation.takeIf { (phase == Phase.COMMAND_WINDOW || phase == Phase.CONTINUATION_WINDOW) && acceptsAudio(nowMs) }

    fun expire(nowMs: Long): Event? {
        if (awaitingContinuation && nowMs >= continuationDeadlineMs) {
            generation++
            phase = Phase.STOPPED
            return Event.ContinuationTimedOut(generation)
        }
        if (phase == Phase.CONTINUATION_CUE && nowMs - cueAtMs >= MAX_CONTINUATION_CUE_HOLD_MS) {
            generation++
            phase = Phase.CONTINUATION_WINDOW
            opensAtMs = nowMs + WATCHDOG_CUE_TAIL_MS
            expiresAtMs = continuationDeadlineMs
            return Event.Expired(generation)
        }
        val commandExpired = phase == Phase.COMMAND_WINDOW && nowMs >= expiresAtMs
        val cueHoldMs = if (awaitingRewindDuration) MAX_CUE_HOLD_MS else MAX_WAKE_CUE_HOLD_MS
        val cueExpired = phase == Phase.CUE_PLAYING && nowMs - cueAtMs >= cueHoldMs
        val suspensionExpired = (phase == Phase.SUSPENSION_CUE || phase == Phase.CONTINUED_CUE) && nowMs - suspensionAtMs >= MAX_CUE_HOLD_MS
        if (!commandExpired && !cueExpired && !suspensionExpired) return null
        val defaultRewind = commandExpired && awaitingRewindDuration && !rewindResponseHeard
        generation++
        awaitingRewindDuration = false
        rewindResponseHeard = false
        if (defaultRewind) {
            // Only a completed, silent amount window supplies a default. Claim
            // the stop before dispatch so a late decode cannot also rewind.
            phase = Phase.STOPPED
            quietSamples = 0
            return Event.Stop(
                "Default Back: ${VoiceCommand.DEFAULT_REWIND_SECONDS} seconds after silence",
                VoiceCommand.Rewind(VoiceCommand.DEFAULT_REWIND_SECONDS),
                "Default Back amount"
            )
        }
        if (commandExpired) {
            phase = Phase.SUSPENSION_CUE
            suspensionAtMs = nowMs
        } else {
            phase = Phase.WAITING_WAKE
            wakeAfterMs = if (suspensionExpired) nowMs + WATCHDOG_CUE_TAIL_MS else nowMs
        }
        quietSamples = 0
        return Event.Expired(generation, announceSuspended = commandExpired)
    }

    fun match(keyword: Keyword, words: String, nowMs: Long): Event? {
        if (!acceptsAudio(nowMs)) return null
        val exit = keyword == Keyword.ADDRESSED_EXIT || keyword == Keyword.BARE_EXIT
        if (awaitingContinuation) {
            // The announced Yes/No question also arms Exit, but its cue, tail
            // and original answer deadline still exclude every keyword.
            if (!exit) return null
            val expected = bareCommandGeneration(nowMs) ?: return null
            return acceptContinuationReply(RecordingContinuationReply.EXIT, words, expected, nowMs)
        }
        if (keyword == Keyword.WAKE) {
            // Another recognition of the same address cannot restart an armed
            // interaction, postpone its deadline, or request another cue.
            if (phase != Phase.WAITING_WAKE) return null
            generation++
            phase = Phase.WAITING_CUE
            awaitingRewindDuration = false
            wakeWords = words
            wakeAtMs = nowMs
            quietSamples = 0
            return Event.WakeDetected(generation, words)
        }
        if (keyword == Keyword.ADDRESSED_STOP || keyword == Keyword.ADDRESSED_EXIT || phase == Phase.WAITING_CUE ||
            phase == Phase.COMMAND_WINDOW) {
            phase = Phase.STOPPED
            awaitingRewindDuration = false
            return Event.Stop(words, if (exit) VoiceCommand.ExitHandsFree else VoiceCommand.Stop)
        }
        return null
    }

    /** A complete local utterance belongs to exactly one still-open wake window. */
    fun acceptCommand(
        command: VoiceCommand,
        words: String,
        expectedGeneration: Long,
        nowMs: Long
    ): Event? {
        if (phase != Phase.COMMAND_WINDOW || bareCommandGeneration(nowMs) != expectedGeneration) return null
        observeCommandSpeech(words.any(Char::isLetterOrDigit), expectedGeneration, nowMs)
        if (awaitingRewindDuration && command !is VoiceCommand.Rewind &&
            command != VoiceCommand.Stop && command != VoiceCommand.ExitHandsFree) return null
        if (command == VoiceCommand.RequestRewindDuration) return requestRewindDuration(words, nowMs)
        if (!isRecordingEndCommand(command)) return null
        phase = Phase.STOPPED
        awaitingRewindDuration = false
        return Event.Stop(words, command, "Local command decoder")
    }

    /** A failed or overlong spoken amount must not later become a silent default. */
    fun observeCommandSpeech(speech: Boolean, expectedGeneration: Long, nowMs: Long) {
        if (speech && awaitingRewindDuration && phase == Phase.COMMAND_WINDOW &&
            bareCommandGeneration(nowMs) == expectedGeneration) rewindResponseHeard = true
    }

    /** Final no-speech stop admission is atomic with new wake/command admission. */
    fun claimInactivityStop(nowMs: Long): Boolean {
        if (phase != Phase.WAITING_WAKE || !acceptsAudio(nowMs)) return false
        generation++
        phase = Phase.STOPPED
        return true
    }

    /** The timed recording warning owns its own purpose and cannot be extended by noise. */
    fun requestContinuation(deadlineMs: Long, nowMs: Long): Event.ContinuationRequested? {
        if (phase == Phase.CLOSED || phase == Phase.STOPPED || deadlineMs <= nowMs) return null
        if (awaitingContinuation || phase == Phase.CONTINUED_CUE) return null
        generation++
        awaitingRewindDuration = false
        continuationDeadlineMs = deadlineMs
        continuationRetryUsed = false
        phase = Phase.CONTINUATION_CUE
        cueAtMs = nowMs
        quietSamples = 0
        return Event.ContinuationRequested(generation, deadlineMs)
    }

    fun isCurrentContinuationCue(expectedGeneration: Long): Boolean =
        generation == expectedGeneration && phase == Phase.CONTINUATION_CUE

    fun finishContinuationCue(expectedGeneration: Long, nowMs: Long, tailMs: Long): Boolean {
        if (!isCurrentContinuationCue(expectedGeneration) || nowMs >= continuationDeadlineMs) return false
        phase = Phase.CONTINUATION_WINDOW
        opensAtMs = nowMs + tailMs.coerceAtLeast(0L)
        expiresAtMs = continuationDeadlineMs
        return true
    }

    fun acceptContinuationReply(
        reply: RecordingContinuationReply, words: String, expectedGeneration: Long, nowMs: Long
    ): Event.ContinuationAnswered? {
        if (phase != Phase.CONTINUATION_WINDOW || bareCommandGeneration(nowMs) != expectedGeneration) return null
        if (reply == RecordingContinuationReply.UNCLEAR) {
            // A blank decode is silence. One spoken retry belongs to the whole
            // question, even when its cue creates a new decoder generation.
            if (words.none { it.isLetterOrDigit() } || continuationRetryUsed) return null
            continuationRetryUsed = true
        }
        generation++
        phase = when (reply) {
            RecordingContinuationReply.YES -> Phase.CONTINUED_CUE
            RecordingContinuationReply.NO, RecordingContinuationReply.EXIT -> Phase.STOPPED
            RecordingContinuationReply.UNCLEAR -> Phase.CONTINUATION_CUE
        }
        cueAtMs = nowMs
        suspensionAtMs = nowMs
        return Event.ContinuationAnswered(generation, reply, words, continuationDeadlineMs, nowMs)
    }

    fun isCurrentContinuedCue(expectedGeneration: Long): Boolean =
        generation == expectedGeneration && phase == Phase.CONTINUED_CUE

    fun finishContinuedCue(expectedGeneration: Long, nowMs: Long, tailMs: Long): Boolean {
        if (!isCurrentContinuedCue(expectedGeneration)) return false
        phase = Phase.WAITING_WAKE
        wakeAfterMs = nowMs + tailMs.coerceAtLeast(0L)
        continuationDeadlineMs = 0L
        return true
    }

    /** Hold this recording open while its Back amount is requested. */
    fun requestRewindDuration(words: String, nowMs: Long): Event.RewindAmountRequested? {
        if (!acceptsAudio(nowMs) || awaitingContinuation) return null
        generation++
        awaitingRewindDuration = true
        rewindResponseHeard = false
        phase = Phase.CUE_PLAYING
        cueAtMs = nowMs
        quietSamples = 0
        return Event.RewindAmountRequested(generation, words)
    }

    /** Decode first, then consider the speech boundary so a one-shot Stop wins. */
    fun afterAudio(speech: Boolean, count: Int, nowMs: Long): Event? {
        if (phase != Phase.WAITING_CUE) return null
        quietSamples = if (speech) 0 else quietSamples + count.coerceAtLeast(0)
        if (quietSamples < CUE_QUIET_SAMPLES && nowMs - wakeAtMs < MAX_INLINE_WAIT_MS) return null
        phase = Phase.CUE_PLAYING
        cueAtMs = nowMs
        return Event.CueRequested(generation, wakeWords)
    }

    fun isCurrentCue(expectedGeneration: Long): Boolean =
        generation == expectedGeneration && phase == Phase.CUE_PLAYING

    fun finishCue(expectedGeneration: Long, nowMs: Long, tailMs: Long): Boolean {
        if (!isCurrentCue(expectedGeneration)) return false
        phase = Phase.COMMAND_WINDOW
        opensAtMs = nowMs + tailMs.coerceAtLeast(0L)
        val windowMs = if (awaitingRewindDuration) HandsFreeCommandTurn.REWIND_WINDOW_MS
            else HandsFreeCommandTurn.COMMAND_WINDOW_MS
        expiresAtMs = opensAtMs + windowMs
        return true
    }

    /** Playback failure cannot create a bare-command window or end the note. */
    fun rejectWakeCue(expectedGeneration: Long, nowMs: Long): Boolean {
        if (!isCurrentCue(expectedGeneration) || awaitingRewindDuration) return false
        generation++
        phase = Phase.WAITING_WAKE
        quietSamples = 0
        wakeAfterMs = nowMs + WATCHDOG_CUE_TAIL_MS
        return true
    }

    fun isCurrentSuspensionCue(expectedGeneration: Long): Boolean =
        generation == expectedGeneration && phase == Phase.SUSPENSION_CUE

    fun finishSuspensionCue(expectedGeneration: Long, nowMs: Long, tailMs: Long): Boolean {
        if (!isCurrentSuspensionCue(expectedGeneration)) return false
        phase = Phase.WAITING_WAKE
        wakeAfterMs = nowMs + tailMs.coerceAtLeast(0L)
        return true
    }

    fun close() {
        generation++
        awaitingRewindDuration = false
        continuationDeadlineMs = 0L
        continuationRetryUsed = false
        phase = Phase.CLOSED
    }

    private companion object {
        const val CUE_QUIET_SAMPLES = 8_000 // 500 ms at 16 kHz, after local decoding.
        const val MAX_INLINE_WAIT_MS = 2_000L
        const val MAX_CUE_HOLD_MS = 5_000L
        // Two bounded wake-player attempts, including cold preparation and output tail.
        const val MAX_WAKE_CUE_HOLD_MS = 15_000L
        const val MAX_CONTINUATION_CUE_HOLD_MS = 12_000L
        const val WATCHDOG_CUE_TAIL_MS = 350L
    }
}
