package com.praveen.ridernotes.recording

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/** Recognizes the full Chit-Chat Notes stop command in the PCM already being written to the note. */
internal class VoiceStopDetector(context: Context) : AutoCloseable {
    private val spotter = KeywordSpotter(
        context.assets,
        KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$MODEL/$ENCODER",
                    decoder = "$MODEL/$DECODER",
                    joiner = "$MODEL/$JOINER"
                ),
                tokens = "$MODEL/$TOKENS",
                numThreads = 1,
                provider = "cpu",
                modelType = "zipformer2"
            ),
            keywordsFile = "$MODEL/$KEYWORDS",
            keywordsScore = 1.5f,
            keywordsThreshold = 0.25f,
            numTrailingBlanks = 2
        )
    )
    private val stream = try {
        spotter.createStream()
    } catch (error: Throwable) {
        spotter.release()
        throw error
    }
    private var closed = false
    private var recognized = false

    @Synchronized
    fun accept(samples: ShortArray, count: Int): Boolean {
        if (closed || recognized || count <= 0) return false
        stream.acceptWaveform(FloatArray(count) { samples[it] / 32768f }, SAMPLE_RATE)
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            if (spotter.getResult(stream).keyword == STOP_KEYWORD) {
                recognized = true
                return true
            }
        }
        return false
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            stream.release()
        } finally {
            spotter.release()
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val MODEL = "voice-keyword"
        private const val ENCODER = "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        private const val DECODER = "decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
        private const val JOINER = "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        private const val TOKENS = "tokens.txt"
        private const val KEYWORDS = "chit_chat_stop.txt"
        private const val STOP_KEYWORD = "chit_chat_notes_stop"

        fun isSupported(context: Context): Boolean = runCatching {
            val assets = context.assets.list(MODEL).orEmpty().toSet()
            check(assets.containsAll(listOf(ENCODER, DECODER, JOINER, TOKENS, KEYWORDS)))
            System.loadLibrary("sherpa-onnx-jni")
        }.isSuccess
    }
}

