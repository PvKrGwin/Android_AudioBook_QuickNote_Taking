package com.praveen.ridernotes.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/** Local streaming phrase spotter shared by wake and full-phrase recording stop detection. */
internal class ChitChatWakePcm(
    context: Context,
    val threshold: Float,
    private val target: Target = Target.Wake
) : AutoCloseable {
    enum class Target(internal val assetFileName: String, internal val resultKeyword: String) {
        Wake("chit_chat_wake.txt", "chit_chat_wake"),
        RecordingStop("chit_chat_stop.txt", "chit_chat_notes_stop")
    }

    private val spotter = KeywordSpotter(
        context.assets,
        KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "voice-keyword/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    decoder = "voice-keyword/decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
                    joiner = "voice-keyword/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
                ),
                tokens = "voice-keyword/tokens.txt", numThreads = 1, provider = "cpu", modelType = "zipformer2"
            ),
            maxActivePaths = 12, keywordsFile = "voice-keyword/${target.assetFileName}",
            keywordsScore = 2.0f, keywordsThreshold = threshold, numTrailingBlanks = 2
        )
    )
    private val stream = try { spotter.createStream() } catch (error: Throwable) {
        spotter.release()
        throw error
    }
    var decodedFrames = 0L
        private set
    var lastMatchedKeyword: String? = null
        private set
    private var closed = false

    fun accept(samples: ShortArray, count: Int): Boolean {
        lastMatchedKeyword = null
        if (closed || count <= 0) return false
        stream.acceptWaveform(FloatArray(count) { samples[it] / 32768f }, 16000)
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            decodedFrames++
            val keyword = spotter.getResult(stream).keyword
            if (keyword == target.resultKeyword ||
                (target == Target.Wake && keyword == BACK_SHORTCUT_KEYWORD)) {
                lastMatchedKeyword = keyword
                spotter.reset(stream)
                return true
            }
        }
        return false
    }

    fun reset() {
        if (!closed) spotter.reset(stream)
        decodedFrames = 0
        lastMatchedKeyword = null
    }

    override fun close() {
        if (closed) return
        closed = true
        try { stream.release() } finally { spotter.release() }
    }

    companion object {
        const val BACK_SHORTCUT_KEYWORD = "chit_chat_back"
    }
}

