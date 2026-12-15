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
    private val target: Target = Target.Wake,
    private val retainMatchAudio: Boolean = false
) : AutoCloseable {
    enum class Target(internal val assetFileName: String) {
        Wake("chit_chat_wake.txt"),
        RecordingStop("chit_chat_stop.txt")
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
            maxActivePaths = 24, keywordsFile = "voice-keyword/${target.assetFileName}",
            keywordsScore = 2.0f, keywordsThreshold = threshold, numTrailingBlanks = 2
        )
    )
    private var stream = try { spotter.createStream() } catch (error: Throwable) {
        spotter.release()
        throw error
    }
    var decodedFrames = 0L
        private set
    var lastMatchedKeyword: String? = null
        private set
    var lastMatchedText: String? = null
        private set
    private var closed = false
    // Kotlin timestamps for idle wake refer to this fresh native stream. The
    // recording-stop stream deliberately resets in-place and is not included.
    private val matchHistory = if (retainMatchAudio && target == Target.Wake) RecentVoiceSamples(16_000 * 4) else null
    var lastMatchedAudio: FloatArray? = null
        private set

    fun accept(samples: ShortArray, count: Int): Boolean {
        lastMatchedKeyword = null
        lastMatchedText = null
        lastMatchedAudio?.fill(0f)
        lastMatchedAudio = null
        if (closed || count <= 0) return false
        require(count <= samples.size)
        val wave = FloatArray(count) { samples[it] / 32768f }
        matchHistory?.append(wave)
        stream.acceptWaveform(wave, 16000)
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            decodedFrames++
            val result = spotter.getResult(stream)
            val keyword = result.keyword
            val accepted = when (target) {
                Target.Wake -> VoiceWakeAddress.isWakeKeyword(keyword) || VoiceWakeAddress.isBackKeyword(keyword)
                Target.RecordingStop -> VoiceWakeAddress.isStopKeyword(keyword) || VoiceWakeAddress.isExitKeyword(keyword) ||
                    VoiceWakeAddress.isWakeKeyword(keyword) ||
                    keyword == VoiceWakeAddress.RECORDING_STOP_COMMAND_KEYWORD ||
                    keyword == VoiceWakeAddress.RECORDING_EXIT_COMMAND_KEYWORD
            }
            if (accepted) {
                lastMatchedAudio = matchHistory?.let { history ->
                    voiceSignatureKeywordAudio(history, result.timestamps)
                }
                lastMatchedKeyword = keyword
                lastMatchedText = result.tokens.joinToString("").replace('\u2581', ' ').trim()
                    .ifBlank { VoiceWakeAddress.displayForKeyword(keyword).orEmpty() }
                if (target == Target.RecordingStop) {
                    // A wake can be a prefix of one-shot "Panda Notes Stop".
                    // Keep the queued feature frames containing its suffix;
                    // explicit cue/window resets still replace the whole stream.
                    spotter.reset(stream)
                } else replaceStream()
                return true
            }
        }
        return false
    }

    fun reset() {
        // A fresh stream discards buffered feature frames as well as decoder
        // state. Audio from the preceding cue/window must not leak into a later wake.
        if (!closed) replaceStream()
        decodedFrames = 0
        lastMatchedKeyword = null
        lastMatchedText = null
        lastMatchedAudio?.fill(0f)
        lastMatchedAudio = null
    }

    private fun replaceStream() {
        val next = spotter.createStream()
        val previous = stream
        stream = next
        matchHistory?.clear()
        previous.release()
    }

    override fun close() {
        if (closed) return
        closed = true
        matchHistory?.clear()
        lastMatchedAudio?.fill(0f)
        lastMatchedAudio = null
        try { stream.release() } finally { spotter.release() }
    }

    companion object {
        const val BACK_SHORTCUT_KEYWORD = "chit_chat_back"
    }
}

