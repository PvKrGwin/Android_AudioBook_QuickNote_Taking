package com.praveen.ridernotes.recording

import android.content.Context
import android.os.SystemClock
import com.praveen.ridernotes.voice.ChitChatWakePcm
import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeListeningPreferences

/**
 * Recording wake and Stop/End use the same offline spotter and recording PCM.
 * The gate admits a bare command only after a wake; no second microphone or
 * full dictation transcription is needed for the two-stage interaction.
 */
internal class VoiceStopDetector(context: Context) : AutoCloseable {
    private val detector = ChitChatWakePcm(
        context,
        threshold = WakeListeningPreferences.read(context).threshold,
        target = ChitChatWakePcm.Target.RecordingStop
    )
    private var closed = false
    private val gate = RecordingStopCommandGate()
    private var resetPending = false

    val threshold: Float get() = detector.threshold
    val decodedFrames: Long get() = synchronized(this) { detector.decodedFrames }
    val phase: RecordingStopCommandGate.Phase get() = synchronized(this) { gate.phase }
    val generation: Long get() = synchronized(this) { gate.generation }

    @Synchronized
    fun accept(samples: ShortArray, count: Int): RecordingStopCommandGate.Event? {
        if (closed || count <= 0) return null
        val now = SystemClock.elapsedRealtime()
        gate.expire(now)?.let {
            detector.reset()
            resetPending = false
            return it
        }
        if (!gate.acceptsAudio(now)) return null
        if (resetPending) {
            detector.reset()
            resetPending = false
        }
        if (detector.accept(samples, count)) {
            val keyword = when {
                VoiceWakeAddress.isStopKeyword(detector.lastMatchedKeyword.orEmpty()) ->
                    RecordingStopCommandGate.Keyword.ADDRESSED_STOP
                VoiceWakeAddress.isWakeKeyword(detector.lastMatchedKeyword.orEmpty()) ->
                    RecordingStopCommandGate.Keyword.WAKE
                else -> RecordingStopCommandGate.Keyword.BARE_STOP
            }
            gate.match(keyword, detector.lastMatchedText.orEmpty(), now)?.let { return it }
        }
        val rms = kotlin.math.sqrt((0 until count).sumOf {
            val sample = samples[it] / 32768.0
            sample * sample
        } / count)
        return gate.afterAudio(rms >= 0.008, count, now)?.also { resetPending = true }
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
    fun suppressesCueAudio(): Boolean = !closed && gate.suppressesCueAudio(SystemClock.elapsedRealtime())

    @Synchronized
    fun bareCommandGeneration(): Long? = if (closed) null
        else gate.bareCommandGeneration(SystemClock.elapsedRealtime())

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        gate.close()
        detector.close()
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

