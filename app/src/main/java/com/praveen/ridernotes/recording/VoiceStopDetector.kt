package com.praveen.ridernotes.recording

import android.content.Context
import com.praveen.ridernotes.voice.ChitChatWakePcm
import com.praveen.ridernotes.voice.WakeListeningPreferences

/**
 * One-shot full addressed Stop detection using the same offline spotter and
 * sensitivity as wake detection. Reuses recording PCM; no transcription or extra microphone.
 */
internal class VoiceStopDetector(context: Context) : AutoCloseable {
    private val detector = ChitChatWakePcm(
        context,
        threshold = WakeListeningPreferences.read(context).threshold,
        target = ChitChatWakePcm.Target.RecordingStop
    )
    private var closed = false
    private var recognized = false

    val threshold: Float get() = detector.threshold
    val decodedFrames: Long get() = synchronized(this) { detector.decodedFrames }
    val lastMatchedText: String? get() = synchronized(this) { detector.lastMatchedText }

    @Synchronized
    fun accept(samples: ShortArray, count: Int): Boolean {
        if (closed || recognized || count <= 0) return false
        recognized = detector.accept(samples, count)
        return recognized
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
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

