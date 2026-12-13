package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceCommand

/**
 * One recording owns this gate. A bare ending command is admitted only after an
 * addressed wake, never from ordinary dictation. The cue and its acoustic tail
 * are excluded, and every callback belongs to one bounded wake generation.
 */
internal class RecordingStopCommandGate {
    enum class Keyword { WAKE, ADDRESSED_STOP, BARE_STOP }
    enum class Phase { WAITING_WAKE, WAITING_CUE, CUE_PLAYING, COMMAND_WINDOW, SUSPENSION_CUE, STOPPED, CLOSED }
    sealed interface Event {
        data class WakeDetected(val generation: Long, val words: String) : Event
        data class CueRequested(val generation: Long, val words: String) : Event
        data class RewindAmountRequested(val generation: Long, val words: String) : Event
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
        Phase.COMMAND_WINDOW -> nowMs >= opensAtMs && nowMs < expiresAtMs
        else -> false
    }

    fun suppressesCueAudio(nowMs: Long): Boolean = phase == Phase.CUE_PLAYING ||
        phase == Phase.SUSPENSION_CUE || (phase == Phase.WAITING_WAKE && nowMs < wakeAfterMs) ||
        (phase == Phase.COMMAND_WINDOW && (nowMs < opensAtMs || nowMs >= expiresAtMs))

    fun bareCommandGeneration(nowMs: Long): Long? =
        generation.takeIf { phase == Phase.COMMAND_WINDOW && acceptsAudio(nowMs) }

    fun expire(nowMs: Long): Event? {
        val commandExpired = phase == Phase.COMMAND_WINDOW && nowMs >= expiresAtMs
        val cueExpired = phase == Phase.CUE_PLAYING && nowMs - cueAtMs >= MAX_CUE_HOLD_MS
        val suspensionExpired = phase == Phase.SUSPENSION_CUE && nowMs - suspensionAtMs >= MAX_CUE_HOLD_MS
        if (!commandExpired && !cueExpired && !suspensionExpired) return null
        generation++
        awaitingRewindDuration = false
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
        if (keyword == Keyword.WAKE) {
            generation++
            phase = Phase.WAITING_CUE
            awaitingRewindDuration = false
            wakeWords = words
            wakeAtMs = nowMs
            quietSamples = 0
            return Event.WakeDetected(generation, words)
        }
        if (keyword == Keyword.ADDRESSED_STOP || phase == Phase.WAITING_CUE ||
            phase == Phase.COMMAND_WINDOW) {
            phase = Phase.STOPPED
            return Event.Stop(words)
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
        if (bareCommandGeneration(nowMs) != expectedGeneration) return null
        if (awaitingRewindDuration && command !is VoiceCommand.Rewind && command != VoiceCommand.Stop) return null
        if (command == VoiceCommand.RequestRewindDuration) return requestRewindDuration(words, nowMs)
        if (!isRecordingEndCommand(command)) return null
        phase = Phase.STOPPED
        return Event.Stop(words, command, "Local command decoder")
    }

    /** Hold this recording open while its Back amount is requested. */
    fun requestRewindDuration(words: String, nowMs: Long): Event.RewindAmountRequested? {
        if (!acceptsAudio(nowMs)) return null
        generation++
        awaitingRewindDuration = true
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
        expiresAtMs = opensAtMs + COMMAND_WINDOW_MS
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
        phase = Phase.CLOSED
    }

    private companion object {
        const val CUE_QUIET_SAMPLES = 8_000 // 500 ms at 16 kHz, after local decoding.
        const val MAX_INLINE_WAIT_MS = 2_000L
        const val MAX_CUE_HOLD_MS = 5_000L
        const val COMMAND_WINDOW_MS = 15_000L
        const val WATCHDOG_CUE_TAIL_MS = 350L
    }
}
