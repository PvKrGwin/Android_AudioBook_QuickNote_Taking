package com.praveen.ridernotes.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/**
 * Local streaming text for one explicitly opened command window.
 *
 * The microphone reader owns this instance. It feeds only post-cue command PCM,
 * and its utterance endpoint decides when finish() may be called. Partial text
 * is diagnostic only: callers must parse the complete returned utterance before
 * performing an action, especially Back followed by an optional number.
 */
internal class CommandWindowPcm(context: Context) : AutoCloseable {
    private val recognizer = OnlineRecognizer(
        context.assets,
        OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$MODEL/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    decoder = "$MODEL/decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
                    joiner = "$MODEL/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
                ),
                tokens = "$MODEL/tokens.txt",
                numThreads = 1,
                provider = "cpu",
                modelType = "zipformer2"
            ),
            enableEndpoint = false,
            decodingMethod = "greedy_search"
        )
    )
    private var stream = try {
        recognizer.createStream()
    } catch (error: Throwable) {
        recognizer.release()
        throw error
    }
    private var closed = false
    private var finished = false

    var transcript: String = ""
        private set

    fun accept(samples: ShortArray, count: Int) {
        if (closed || finished || count <= 0) return
        require(count <= samples.size)
        stream.acceptWaveform(FloatArray(count) { samples[it] / 32768f }, SAMPLE_RATE)
        decodeAvailable()
    }

    fun finish(): String {
        if (closed) return transcript
        if (!finished) {
            // Flush right context after the real endpoint; do not make a short
            // Back prefix into an action before its following number is spoken.
            stream.acceptWaveform(FloatArray(SAMPLE_RATE * 3 / 10), SAMPLE_RATE)
            stream.inputFinished()
            finished = true
            decodeAvailable()
        }
        return transcript
    }

    /** Optional diagnostics only, before resetting the completed local stream. */
    fun finalWords(realSamples: Int): TimedWakeWords? {
        if (closed || !finished || realSamples <= 0) return null
        return runCatching {
            val result = recognizer.getResult(stream)
            TimedWakeWords.read(result.tokens, result.timestamps, realSamples.toLong())
        }.getOrNull()
    }

    fun reset() {
        if (closed) return
        val next = recognizer.createStream()
        val previous = stream
        stream = next
        previous.release()
        finished = false
        transcript = ""
    }

    private fun decodeAvailable() {
        while (recognizer.isReady(stream)) recognizer.decode(stream)
        transcript = recognizer.getResult(stream).text.trim()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            stream.release()
        } finally {
            recognizer.release()
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val MODEL = "voice-keyword"
    }
}
