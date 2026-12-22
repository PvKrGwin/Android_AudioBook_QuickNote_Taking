package com.praveen.ridernotes.recording

import android.content.Context
import android.os.SystemClock
import com.praveen.ridernotes.voice.ChitChatWakePcm
import com.praveen.ridernotes.voice.CommandWindowPcm
import com.praveen.ridernotes.voice.VoiceCommand
import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeListeningPreferences
import java.util.Locale

/**
 * Recording wake, Stop/End and Exit use the offline spotter and existing recording PCM.
 * A warm local command decoder receives audio only after an accepted wake and
 * completed acknowledgement. It waits for the full utterance before accepting
 * Play/Pause/Back, including a Back amount. Neither path opens a second microphone.
 */
internal class VoiceStopDetector(
    context: Context,
    private val linkedMedia: Boolean = true,
    private val phoneInput: (() -> Boolean)? = null
) : AutoCloseable {
    private val options = WakeListeningPreferences.read(context)
    private val speakerWakeLevel = if (phoneInput == null) null else SpeakerWakeLevel.create(options,
        bluetoothWake = false, routeSupported = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU)
    private val wakeRoute = speakerWakeLevel?.let { VoiceCueAudioRoute(context) }
    private val detector = ChitChatWakePcm(
        context,
        threshold = options.threshold,
        target = ChitChatWakePcm.Target.RecordingStop
    )
    private var closed = false
    private val gate = RecordingStopCommandGate()
    private var resetPending = false
    private var pendingRewindRequest: Pair<Long, String>? = null
    private var pendingContinuationDeadline: Long? = null
    private var pendingContinuationReply: Triple<Long, RecordingContinuationReply, String>? = null
    private var commandStatus = "Local recording command decoder ready"
    private var finalCommandWords = "No recording command words decoded yet"
    private var commandRecognizer: CommandWindowPcm? = runCatching { CommandWindowPcm(context) }
        .onFailure { commandStatus = "Local recording command decoder unavailable: ${it.javaClass.simpleName}" }
        .getOrNull()
    private val commandUtterance = RecordingCommandUtterance()
    private var commandGeneration: Long? = null

    val threshold: Float get() = detector.threshold
    val decodedFrames: Long get() = synchronized(this) { detector.decodedFrames }
    val phase: RecordingStopCommandGate.Phase get() = synchronized(this) { gate.phase }
    val generation: Long get() = synchronized(this) { gate.generation }
    val awaitingRewindDuration: Boolean get() = synchronized(this) { gate.awaitingRewindDuration }
    val awaitingContinuation: Boolean get() = synchronized(this) { gate.awaitingContinuation }
    val lastCommandWords: String get() = synchronized(this) { finalCommandWords }
    val commandDiagnostics: String get() = synchronized(this) {
        "Local recording command words: $finalCommandWords\n$commandStatus" +
            (speakerWakeLevel?.let { "\n${it.detail}" } ?: "")
    }

    @Synchronized
    fun accept(samples: ShortArray, count: Int): RecordingStopCommandGate.Event? {
        if (closed || count <= 0) return null
        val now = SystemClock.elapsedRealtime()
        gate.expire(now)?.let {
            detector.reset()
            speakerWakeLevel?.live?.reset()
            resetCommandCapture()
            resetPending = false
            return it
        }
        pendingContinuationDeadline?.let { deadline ->
            // Finish an already accepted Stop/Back interaction first. The exact
            // recording deadline remains active while its warning waits.
            if (gate.phase == RecordingStopCommandGate.Phase.WAITING_WAKE && gate.acceptsAudio(now) &&
                pendingRewindRequest == null && pendingContinuationReply == null) {
                pendingContinuationDeadline = null
                pendingRewindRequest = null
                pendingContinuationReply = null
                gate.requestContinuation(deadline, now)?.let {
                    resetPending = true
                    return it
                }
            } else if (gate.phase == RecordingStopCommandGate.Phase.STOPPED || now >= deadline) {
                pendingContinuationDeadline = null
            }
        }
        pendingContinuationReply?.let { (expected, reply, words) ->
            pendingContinuationReply = null
            gate.acceptContinuationReply(reply, words, expected, now)?.let {
                resetPending = true
                return it
            }
        }
        pendingRewindRequest?.let { (expected, words) ->
            pendingRewindRequest = null
            if (gate.generation == expected) gate.requestRewindDuration(words, now)?.let {
                resetPending = true
                return it
            }
        }
        if (!gate.acceptsAudio(now)) return null
        if (resetPending) {
            detector.reset()
            speakerWakeLevel?.live?.reset()
            resetCommandCapture(gate.bareCommandGeneration(now))
            resetPending = false
        }
        if (gate.phase == RecordingStopCommandGate.Phase.WAITING_WAKE)
            speakerWakeLevel?.live?.observe(samples, count)
        if (detector.accept(samples, count)) {
            recordingKeyword(detector.lastMatchedKeyword)?.let { keyword ->
                // Filter only a wake that would open a new command window.
                // Direct Stop/Exit and an already-open window retain their own rules.
                if (keyword == RecordingStopCommandGate.Keyword.WAKE && speakerWakeLevel != null &&
                    gate.phase == RecordingStopCommandGate.Phase.WAITING_WAKE) {
                    val phone = phoneInput?.invoke() == true
                    if (!speakerWakeLevel.accepts(speakerWakeLevel.live.finish(), phone,
                            phone && wakeRoute?.selectedSpeaker(requirePlayback = false) == true)) return null
                }
                gate.match(keyword, detector.lastMatchedText.orEmpty(), SystemClock.elapsedRealtime())?.let { return it }
            }
        }
        val rms = kotlin.math.sqrt((0 until count).sumOf {
            val sample = samples[it] / 32768.0
            sample * sample
        } / count)
        acceptCommandAudio(samples, count, rms >= 0.006, now)?.let { return it }
        return gate.afterAudio(rms >= 0.008, count, now)?.also { resetPending = true }
    }

    /** PCM-thread only, called while synchronized with cue completion and close. */
    private fun acceptCommandAudio(
        samples: ShortArray,
        count: Int,
        speech: Boolean,
        nowMs: Long
    ): RecordingStopCommandGate.Event? {
        val generation = gate.bareCommandGeneration(nowMs) ?: return null
        // Keep speech evidence across decoder resets and unavailable/failed
        // recognizers, so an unrecognized amount is not treated as silence.
        gate.observeCommandSpeech(speech, generation, nowMs)
        if (generation != commandGeneration) resetCommandCapture(generation)
        val recognizer = commandRecognizer ?: return null
        if (commandUtterance.acceptsDecoderAudio && runCatching {
                recognizer.accept(samples, count)
            }.onFailure(::disableCommandRecognizer).isFailure) return null
        when (commandUtterance.accept(speech, count)) {
            RecordingCommandUtterance.Event.COMPLETE -> {
                val text = runCatching { recognizer.finish().trim() }
                    .onFailure(::disableCommandRecognizer).getOrNull() ?: return null
                if (text.isNotBlank()) finalCommandWords = text
                if (gate.phase == RecordingStopCommandGate.Phase.CONTINUATION_WINDOW) {
                    val completedAtMs = SystemClock.elapsedRealtime()
                    val event = gate.acceptContinuationReply(parseRecordingContinuationReply(text), text,
                        generation, completedAtMs)
                    commandStatus = when {
                        event != null -> "Recording continuation reply decoded: ${event.reply}"
                        gate.bareCommandGeneration(completedAtMs) != generation ->
                            "Continuation reply arrived after its recording window expired"
                        text.none { it.isLetterOrDigit() } ->
                            "No continuation words decoded · still listening for Yes, No or Exit before the current deadline"
                        else -> "Unclear continuation reply · still listening for Yes, No or Exit before the current deadline"
                    }
                    if (event == null) resetCommandCapture(generation)
                    return event
                }
                val decodedCommand = if (gate.awaitingRewindDuration) {
                    VoiceCommand.parseRewindDuration(text) ?: VoiceCommand.parseAfterWake(text)?.takeIf { it == VoiceCommand.Stop }
                } else VoiceCommand.parseAfterWake(text)?.takeIf {
                        isRecordingEndCommand(it) || it == VoiceCommand.RequestRewindDuration
                    }
                val command = decodedCommand?.let { recordingCommandForMediaContext(it, linkedMedia) }
                val completedAtMs = SystemClock.elapsedRealtime()
                val windowStillOpen = gate.bareCommandGeneration(completedAtMs) == generation
                val event = command?.let {
                    gate.acceptCommand(it, text, generation, completedAtMs)
                }
                commandStatus = when {
                    event != null -> "Local recording command accepted after complete utterance"
                    !windowStillOpen -> "Recording command arrived after its wake window expired"
                    else -> "No complete ending command in local words · listening window remains open"
                }
                // A failed utterance cannot prefix a later command or retain an
                // old Back amount. Keep its actual words available to diagnostics.
                if (event == null) resetCommandCapture(generation)
                return event
            }
            RecordingCommandUtterance.Event.TOO_LONG -> {
                commandStatus = "Long recording command ignored · waiting for a quiet boundary"
            }
            RecordingCommandUtterance.Event.RESET -> {
                resetCommandCapture(generation)
                commandStatus = "Local recording command decoder ready for another short command"
            }
            null -> Unit
        }
        return null
    }

    private fun resetCommandCapture(generation: Long? = null) {
        commandGeneration = generation
        commandUtterance.reset()
        commandRecognizer?.let { recognizer ->
            runCatching { recognizer.reset() }.onFailure(::disableCommandRecognizer)
        }
    }

    private fun disableCommandRecognizer(error: Throwable) {
        commandStatus = "Local recording command decoder unavailable: ${error.javaClass.simpleName}"
        runCatching { commandRecognizer?.close() }
        commandRecognizer = null
        commandUtterance.reset()
    }

    @Synchronized
    fun queueContinuation(deadlineMs: Long): Boolean {
        if (closed || gate.phase == RecordingStopCommandGate.Phase.STOPPED || deadlineMs <= SystemClock.elapsedRealtime()) return false
        pendingContinuationDeadline = deadlineMs
        return true
    }

    @Synchronized
    fun queueContinuationReply(reply: RecordingContinuationReply, words: String, expectedGeneration: Long): Boolean {
        if (closed || !gate.awaitingContinuation || gate.bareCommandGeneration(SystemClock.elapsedRealtime()) != expectedGeneration) return false
        pendingContinuationReply = Triple(expectedGeneration, reply, words)
        return true
    }

    @Synchronized
    fun claimInactivityStop(): Boolean = !closed && pendingContinuationDeadline == null &&
        pendingRewindRequest == null && pendingContinuationReply == null && gate.claimInactivityStop(SystemClock.elapsedRealtime())

    @Synchronized
    fun isHandlingCommand(): Boolean = closed || gate.phase != RecordingStopCommandGate.Phase.WAITING_WAKE ||
        gate.suppressesCueAudio(SystemClock.elapsedRealtime()) || pendingContinuationDeadline != null ||
        pendingRewindRequest != null || pendingContinuationReply != null

    @Synchronized
    fun isCurrentContinuationCue(generation: Long): Boolean = !closed && gate.isCurrentContinuationCue(generation)

    @Synchronized
    fun finishContinuationCue(generation: Long, tailMs: Long): Boolean {
        if (closed || !gate.finishContinuationCue(generation, SystemClock.elapsedRealtime(), tailMs)) return false
        resetPending = true
        return true
    }

    @Synchronized
    fun isCurrentContinuedCue(generation: Long): Boolean = !closed && gate.isCurrentContinuedCue(generation)

    @Synchronized
    fun finishContinuedCue(generation: Long, tailMs: Long): Boolean {
        if (closed || !gate.finishContinuedCue(generation, SystemClock.elapsedRealtime(), tailMs)) return false
        resetPending = true
        return true
    }

    @Synchronized
    fun queueRewindDuration(words: String): Boolean {
        if (closed || gate.awaitingContinuation || !gate.acceptsAudio(SystemClock.elapsedRealtime())) return false
        pendingRewindRequest = gate.generation to words
        return true
    }

    @Synchronized
    fun isCurrentCue(generation: Long): Boolean = !closed && gate.isCurrentCue(generation)

    @Synchronized
    fun finishWakeCue(generation: Long, tailMs: Long): Boolean {
        if (closed || !gate.finishCue(generation, SystemClock.elapsedRealtime(), tailMs)) return false
        resetPending = true
        return true
    }

    @Synchronized
    fun rejectWakeCue(generation: Long): Boolean {
        if (closed || !gate.rejectWakeCue(generation, SystemClock.elapsedRealtime())) return false
        resetPending = true
        return true
    }

    @Synchronized
    fun isCurrentSuspensionCue(generation: Long): Boolean = !closed && gate.isCurrentSuspensionCue(generation)

    @Synchronized
    fun finishSuspensionCue(generation: Long, tailMs: Long): Boolean {
        if (closed || !gate.finishSuspensionCue(generation, SystemClock.elapsedRealtime(), tailMs)) return false
        resetPending = true
        return true
    }

    @Synchronized
    fun acceptsFallbackResult(): Boolean = !closed && gate.acceptsAudio(SystemClock.elapsedRealtime())

    @Synchronized
    fun suppressesCueAudio(): Boolean = !closed && gate.suppressesCueAudio(SystemClock.elapsedRealtime())

    @Synchronized
    fun bareCommandGeneration(): Long? = if (closed) null
        else gate.bareCommandGeneration(SystemClock.elapsedRealtime())

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        pendingRewindRequest = null
        pendingContinuationDeadline = null
        pendingContinuationReply = null
        gate.close()
        try {
            commandRecognizer?.close()
        } finally {
            commandRecognizer = null
            detector.close()
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val MODEL = "voice-keyword"
        private const val ENCODER = "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        private const val DECODER = "decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
        private const val JOINER = "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        private const val TOKENS = "tokens.txt"
        private val KEYWORDS = ChitChatWakePcm.Target.RecordingStop.assetFileName

        fun isSupported(context: Context): Boolean = runCatching {
            val assets = context.assets.list(MODEL).orEmpty().toSet()
            check(assets.containsAll(listOf(ENCODER, DECODER, JOINER, TOKENS, KEYWORDS)))
            System.loadLibrary("sherpa-onnx-jni")
        }.isSuccess
    }
}

/** Native labels carry distinct intent; an unknown label must never become Stop. */
internal fun recordingKeyword(label: String?): RecordingStopCommandGate.Keyword? {
    val keyword = label.orEmpty().trim().lowercase(Locale.ROOT)
    return when {
        VoiceWakeAddress.isExitKeyword(keyword) -> RecordingStopCommandGate.Keyword.ADDRESSED_EXIT
        VoiceWakeAddress.isStopKeyword(keyword) -> RecordingStopCommandGate.Keyword.ADDRESSED_STOP
        VoiceWakeAddress.isWakeKeyword(keyword) -> RecordingStopCommandGate.Keyword.WAKE
        keyword == VoiceWakeAddress.RECORDING_EXIT_COMMAND_KEYWORD -> RecordingStopCommandGate.Keyword.BARE_EXIT
        keyword == VoiceWakeAddress.RECORDING_STOP_COMMAND_KEYWORD -> RecordingStopCommandGate.Keyword.BARE_STOP
        else -> null
    }
}

