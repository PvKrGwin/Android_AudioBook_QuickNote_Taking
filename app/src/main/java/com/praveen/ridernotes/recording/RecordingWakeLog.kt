package com.praveen.ridernotes.recording

import android.media.AudioDeviceInfo
import android.os.SystemClock
import com.praveen.ridernotes.voice.VoiceCommand
import com.praveen.ridernotes.voice.VoiceWakeAddress
import java.util.Locale
import kotlin.math.log10

/**
 * Serialized by VoiceStopDetector. One wake, including any Back question, owns
 * one event. The recording path never sends samples or the note to the log.
 */
internal class RecordingWakeLog(
    private val log: WakeLog,
    private val inputType: () -> Int?
) {
    private val levels = RecordingWakeLevels()
    private var active: WakeLog.Event? = null
    private var startedAt = 0L
    private var peakRms: Double? = null
    private var askedBack = false

    private fun input(): String = when (runCatching(inputType).getOrNull()) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "PHONE"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> "HEADSET"
        null -> "UNKNOWN"
        else -> "OTHER"
    }

    fun observe(phase: RecordingStopCommandGate.Phase, rms: Double, count: Int) {
        when (phase) {
            RecordingStopCommandGate.Phase.WAITING_WAKE -> levels.observe(rms, count)
            RecordingStopCommandGate.Phase.COMMAND_WINDOW -> peakRms = maxOf(peakRms ?: 0.0, rms)
            else -> Unit
        }
    }

    fun resetAmbient() = levels.reset()

    fun cueRequested() {
        active?.add("wakeCue" to "pending")
    }

    fun begin(words: String, keyword: String?, measuredDbfs: Double? = null, levelCheck: String? = null) {
        if (active != null) return
        val engine = if (keyword == null) "wake_scrib" else "wake_native"
        val phrase = VoiceWakeAddress.fromKeyword(keyword)?.displayName ?: addressedPhrase(words)
        startedAt = SystemClock.elapsedRealtime()
        askedBack = false
        peakRms = null
        // This recognizer uses the recording grammar, with no voice-signature
        // verification. Do not copy the personal score from the original Record.
        active = log.begin(phrase,
            "wakeEngine" to engine, "wakeInput" to input(),
            "wakeVoiceCheck" to "Not evaluated by recording grammar",
            "wakeDbfs" to measuredDbfs, "wakeLevelCheck" to levelCheck,
            "noiseFloorDbfs" to levels.floorDbfs(), "noiseWindowMs" to levels.noiseWindowMs,
            "preWakePeakDbfs" to levels.peakDbfs(),
            "preWakeWindowMs" to levels.windowMs, "wakeCue" to "not_requested")
        active?.transcript(engine, words, "accepted")
        levels.reset()
    }

    fun cue(tailMs: Long) {
        val event = active ?: return
        val name = if (askedBack) "rewindCue" else "wakeCue"
        event.add(name to "completed", (name + "TailMs") to tailMs,
            (name + "ElapsedMs") to (SystemClock.elapsedRealtime() - startedAt),
            "commandInput" to input(), "commandGateDbfs" to db(VoiceStopDetector.LOCAL_COMMAND_RMS))
    }

    fun scribBack(words: String) {
        if (active == null) {
            if (VoiceCommand.parse(words) != VoiceCommand.RequestRewindDuration) return
            begin(words, null)
        } else active?.transcript("command_scrib", words, "Back requested")
        askedBack = true
        active?.add("rewindRequested" to true, "rewindCue" to "pending")
    }

    fun local(text: String, decision: String, back: Boolean) {
        active?.transcript("command_local", text, decision)
        if (back) {
            askedBack = true
            active?.add("rewindRequested" to true, "rewindCue" to "pending")
        }
    }

    fun miss(words: String) {
        active?.transcript("command_scrib", words, "No complete recording-end command")
    }

    fun accepted(source: String, words: String, command: VoiceCommand, keyword: String?, measuredDbfs: Double? = null) {
        val scrib = source == "Scrib fallback"
        if (active == null) {
            // A one-shot addressed command can win before a separate wake.
            // A bare command or a synthetic default never creates a wake.
            if (scrib && VoiceCommand.parse(words) == null) return
            if (!scrib && VoiceWakeAddress.fromKeyword(keyword) == null) return
            begin(words, if (scrib) null else keyword, measuredDbfs)
            active?.add("inlineCommand" to true)
        } else when {
            scrib -> active?.transcript("command_scrib", words, "accepted")
            source == "Local keyword detector" -> active?.transcript("command_native", words, "accepted")
        }
        active?.add("commandSource" to source, "commandInput" to input())
        finish("command", "accepted", command.toString())
    }

    fun finish(outcome: String, decision: String, command: String? = null) {
        val event = active ?: return
        active = null
        if (outcome == "cue_failed") event.add((if (askedBack) "rewindCue" else "wakeCue") to "failed")
        event.add("commandPeakDbfs" to peakRms?.let(::db), "commandDecision" to decision)
        event.finish(outcome, command)
        levels.reset()
    }

    companion object {
        /** The continuation question also authorizes bare answers. Its words
         * must never be treated as the transcript of a wake command. */
        fun acceptsScribMiss(gate: RecordingStopCommandGate, generation: Long, nowMs: Long): Boolean =
            gate.phase == RecordingStopCommandGate.Phase.COMMAND_WINDOW &&
                gate.bareCommandGeneration(nowMs) == generation

        // Store only a known address as the label. Raw words belong solely to
        // the transcript field.
        fun addressedPhrase(words: String): String {
            val text = words.lowercase(Locale.ROOT).replace(Regex("[^a-z]+"), " ").trim()
                .removePrefix("scrib ")
            return VoiceWakeAddress.entries.firstOrNull { address ->
                address.spokenNames.any { text.startsWith("$it ") }
            }?.displayName ?: "Addressed recording command"
        }
    }
}

private fun db(rms: Double): Double = 20 * log10(rms.coerceAtLeast(1e-6))

/** Keep 40 ms RMS values, never samples. Like the idle path, reserve the final
 * two seconds for speech and estimate the floor from the preceding interval.
 * Earlier dictation and playback can still affect that estimate. */
internal class RecordingWakeLevels {
    private val rmsFrames = DoubleArray(87)
    private var next = 0
    private var size = 0
    private var partial = 0
    private var power = 0.0
    @get:Synchronized val windowMs: Int get() = size * 40
    @get:Synchronized val noiseWindowMs: Int? get() = (size - 50).takeIf { it >= 13 }?.times(40)

    @Synchronized
    fun observe(rms: Double, count: Int) {
        if (!rms.isFinite() || rms < 0.0) return
        var remaining = count
        while (remaining > 0) {
            val n = minOf(remaining, 640 - partial)
            power += rms * rms * n
            partial += n
            remaining -= n
            if (partial == 640) {
                rmsFrames[next] = kotlin.math.sqrt(power / 640)
                next = (next + 1) % rmsFrames.size
                if (size < rmsFrames.size) size++
                partial = 0
                power = 0.0
            }
        }
    }

    @Synchronized
    fun floorDbfs(): Double? {
        val frames = noiseWindowMs?.div(40) ?: return null
        val oldest = (next + rmsFrames.size - size) % rmsFrames.size
        val background = DoubleArray(frames) { rmsFrames[(oldest + it) % rmsFrames.size] }
        background.sort()
        return db(background[(frames - 1) / 5])
    }

    @Synchronized
    fun peakDbfs(): Double? = if (size == 0) null else db(rmsFrames.copyOf(size).max())

    @Synchronized
    fun reset() {
        next = 0
        size = 0
        partial = 0
        power = 0.0
    }
}
