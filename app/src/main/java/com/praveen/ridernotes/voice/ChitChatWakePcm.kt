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
    private val retainMatchAudio: Boolean = false,
    private val earlyWake: Boolean = false,
    private val pitchFallback: Boolean = false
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
            keywordsScore = 2.0f, keywordsThreshold = threshold,
            // Only the additional, speaker-verified phone scan can finish on
            // the first blank. Live wake, shortcuts and recording stay unchanged.
            numTrailingBlanks = if (earlyWake && target == Target.Wake) 0 else 2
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
    private var realStreamSamples = 0L
    var lastTimedWords: TimedWakeWords? = null
        private set
    private var closed = false
    // A native silence reset can restart token times inside a long-lived stream.
    // Never use an old slice as the speaker evidence for a new detection.
    private val matchHistory = if (pitchFallback || (retainMatchAudio && target == Target.Wake))
        RecentVoiceSamples(16_000 * 4) else null
    var lastMatchedAudio: FloatArray? = null
        private set

    fun accept(samples: ShortArray, count: Int, realSamples: Int = count): Boolean {
        lastMatchedKeyword = null
        lastMatchedText = null
        lastTimedWords = null
        lastMatchedAudio?.fill(0f)
        lastMatchedAudio = null
        if (closed || count <= 0) return false
        require(count <= samples.size && realSamples in 0..count)
        if (target == Target.Wake) realStreamSamples += realSamples
        val wave = FloatArray(count) { samples[it] / 32768f }
        try {
            if (realSamples == count) matchHistory?.append(wave)
            else if (realSamples > 0 && matchHistory != null) {
                val real = wave.copyOf(realSamples)
                try { matchHistory.append(real) } finally { real.fill(0f) }
            }
            stream.acceptWaveform(wave, 16000)
        } finally { wave.fill(0f) }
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
                if (target == Target.Wake) lastTimedWords = runCatching {
                    TimedWakeWords.read(result.tokens, result.timestamps, realStreamSamples)
                }.getOrNull()
                lastMatchedAudio = matchHistory?.let { history ->
                    keywordEvidenceAudio(history, result.timestamps, earlyWake, pitchFallback)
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
        lastTimedWords = null
        lastMatchedKeyword = null
        lastMatchedText = null
        lastMatchedAudio?.fill(0f)
        lastMatchedAudio = null
    }

    private fun replaceStream() {
        val next = spotter.createStream()
        val previous = stream
        stream = next
        realStreamSamples = 0L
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

/** Only the optional pitch preference may use recent audio when in-place decoder
 * resets leave unusable token times. Personal voice always needs a timed match. */
internal fun keywordEvidenceAudio(
    history: RecentVoiceSamples, timestamps: FloatArray, earlyWake: Boolean, pitchFallback: Boolean
): FloatArray? = liveKeywordAudio(history, timestamps, earlyWake)
    ?: if (pitchFallback) history.since((history.sampleCount - 20_000L).coerceAtLeast(0L)) else null

