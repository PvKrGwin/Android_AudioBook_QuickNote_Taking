package com.praveen.ridernotes.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.KeywordSpotterResult
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.Locale

/** Local, streaming command recognition for an explicitly started hands-free session. */
internal class LockScreenVoiceCommandDetector(context: Context, private val onDiagnosticSpeech: (FloatArray) -> Unit = {}, private val wakeOnly: Boolean = false, private val onWake: () -> Unit = {}) : AutoCloseable {
    sealed interface Result {
        data class Command(val command: VoiceCommand) : Result
        data object Unclear : Result
    }

    private val assets = context.assets
    private val features = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80)
    private val model = OnlineModelConfig(
        transducer = OnlineTransducerModelConfig(
            encoder = "$MODEL/$ENCODER",
            decoder = "$MODEL/$DECODER",
            joiner = "$MODEL/$JOINER"
        ),
        tokens = "$MODEL/$TOKENS",
        numThreads = 1,
        provider = "cpu",
        modelType = "zipformer2"
    )
    private val spotter = KeywordSpotter(
        assets,
        KeywordSpotterConfig(
            featConfig = features,
            modelConfig = model,
            maxActivePaths = 6,
            keywordsFile = "$MODEL/$KEYWORDS",
            keywordsScore = 1.5f,
            keywordsThreshold = 0.25f,
            numTrailingBlanks = 5
        )
    )
    private val rewindRecognizer = lazy(LazyThreadSafetyMode.NONE) {
        OnlineRecognizer(
            assets,
            OnlineRecognizerConfig(
                featConfig = features,
                modelConfig = model,
                enableEndpoint = false,
                decodingMethod = "greedy_search"
            )
        )
    }
    private var stream = try {
        spotter.createStream(if (wakeOnly) wakeGrammar() else BARE_REWIND_LINE)
    } catch (error: Throwable) {
        spotter.release()
        throw error
    }
    private val history = RecentVoiceSamples(SAMPLE_RATE * 4)
    private var rewindDeadline: Long? = null
    private var rewindPhraseStart: Long? = null
    private var closed = false
    private var diagnosticSpeech = false
    private var diagnosticQuietSamples = 0
    private var diagnosticSpeechStart = 0L
    var lastTranscript: String = "No speech decoded yet"
        private set

    // Decode a bounded speech segment only after a short silence. Diagnostic
    // text never triggers actions; the existing keyword grammar remains authoritative.
    private fun inspectSpeech(waveform: FloatArray) {
        val rms = kotlin.math.sqrt(waveform.sumOf { (it * it).toDouble() } / waveform.size)
        if (rms >= 0.006) {
            if (!diagnosticSpeech) {
                diagnosticSpeech = true
                diagnosticSpeechStart = (history.sampleCount - waveform.size - SAMPLE_RATE / 5).coerceAtLeast(0L)
            }
            diagnosticQuietSamples = 0
        } else if (diagnosticSpeech) {
            diagnosticQuietSamples += waveform.size
        }
        if (!diagnosticSpeech || (diagnosticQuietSamples < SAMPLE_RATE / 2 &&
                history.sampleCount - diagnosticSpeechStart < SAMPLE_RATE * 3L)) return
        diagnosticSpeech = false
        diagnosticQuietSamples = 0
        val utterance = history.since(diagnosticSpeechStart)
        onDiagnosticSpeech(utterance)
        lastTranscript = runCatching {
            val recognizer = rewindRecognizer.value
            val audio = recognizer.createStream()
            try {
                audio.acceptWaveform(utterance, SAMPLE_RATE)
                audio.acceptWaveform(FloatArray(SAMPLE_RATE * 3 / 10), SAMPLE_RATE)
                audio.inputFinished()
                while (recognizer.isReady(audio)) recognizer.decode(audio)
                recognizer.getResult(audio).text.ifBlank { "(No text decoded)" }
            } finally {
                audio.release()
            }
        }.getOrElse { "Diagnostic decode failed: " + (it.message ?: it.javaClass.simpleName) }
    }

    @Synchronized
    fun accept(samples: ShortArray, count: Int): Result? {
        if (closed || count <= 0) return null
        require(count <= samples.size)
        val waveform = FloatArray(count) { samples[it] / 32768f }
        history.append(waveform)
        if (!wakeOnly) inspectSpeech(waveform)
        stream.acceptWaveform(waveform, SAMPLE_RATE)

        var found = decodeKeyword()
        if (wakeOnly) {
            if (found?.keyword == "ganesha_wake") {
                reset()
                onWake()
            }
            return null
        }
        if (found?.keyword == BARE_REWIND) {
            val phraseStart = phraseStart(found)
            val phrase = history.since(phraseStart)
            // Replay only when a bare rewind matched. The second grammar omits
            // the bare keyword so it cannot hide a number spoken after it.
            replaceStream(spotter.createStream())
            stream.acceptWaveform(phrase, SAMPLE_RATE)
            rewindDeadline = history.sampleCount + REWIND_FOLLOW_UP_SAMPLES
            rewindPhraseStart = phraseStart
            found = decodeKeyword()
        }

        found?.let { match ->
            val result = resultForHandsFreeKeyword(match.keyword) { seconds ->
                verifyRewind(seconds, rewindPhraseStart ?: phraseStart(match))
            }
            reset()
            return result
        }
        if (rewindDeadline?.let { history.sampleCount >= it } == true) {
            val result = rewindPhraseStart?.let { start ->
                resultForHandsFreeKeyword(BARE_REWIND) { seconds -> verifyRewind(seconds, start) }
            }
            reset()
            return result
        }
        return null
    }

    @Synchronized
    fun reset() {
        if (closed) return
        replaceStream(spotter.createStream(BARE_REWIND_LINE))
        history.clear()
        rewindDeadline = null
        rewindPhraseStart = null
        diagnosticSpeech = false
        diagnosticQuietSamples = 0
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        history.clear()
        try {
            stream.release()
        } finally {
            try {
                spotter.release()
            } finally {
                if (rewindRecognizer.isInitialized()) rewindRecognizer.value.release()
            }
        }
    }

    private fun wakeGrammar(): String {
        // Use the packaged vocabulary rather than assuming a particular BPE split.
        val tokens = assets.open("$MODEL/$TOKENS").bufferedReader().useLines { lines ->
            lines.map { it.substringBeforeLast(' ') }.toSet()
        }
        fun encode(word: String): String? {
            val value = "▁" + word
            val paths = arrayOfNulls<List<String>>(value.length + 1)
            paths[0] = emptyList()
            for (i in value.indices) {
                val prefix = paths[i] ?: continue
                for (j in i + 1..value.length) {
                    val token = value.substring(i, j)
                    if (token in tokens && (paths[j] == null || paths[j]!!.size > prefix.size + 1))
                        paths[j] = prefix + token
                }
            }
            return paths.last()?.joinToString(" ")
        }
        val words = listOf("GANESHA", "NOTES").map { encode(it) ?: error("Wake phrase token unavailable: $it") }
        return words.joinToString(" ") + " @ganesha_wake"
    }

    private fun decodeKeyword(): KeywordSpotterResult? {
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            val result = spotter.getResult(stream)
            if (result.keyword.isNotBlank()) return result
        }
        return null
    }

    private fun replaceStream(next: OnlineStream) {
        val previous = stream
        stream = next
        previous.release()
    }

    private fun phraseStart(result: KeywordSpotterResult): Long =
        result.timestamps.firstOrNull()?.let { (it * SAMPLE_RATE).toLong() - REWIND_LEAD_IN_SAMPLES }
            ?: (history.sampleCount - REWIND_REPLAY_SAMPLES)

    private fun verifyRewind(seconds: Int?, start: Long): VoiceCommand.Rewind? = runCatching {
        // The keyword match recognizes the command prefix. A separate decode
        // checks the number, which otherwise may be guessed from loud speech.
        val verifier = rewindRecognizer.value
        val audio = verifier.createStream()
        try {
            audio.acceptWaveform(history.since(start), SAMPLE_RATE)
            audio.acceptWaveform(FloatArray(SAMPLE_RATE * 3 / 10), SAMPLE_RATE)
            audio.inputFinished()
            while (verifier.isReady(audio)) verifier.decode(audio)
            confirmedHandsFreeRewind(seconds, verifier.getResult(audio).text)
        } finally {
            audio.release()
        }
    }.getOrNull()

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val MODEL = "voice-keyword"
        private const val ENCODER = "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        private const val DECODER = "decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
        private const val JOINER = "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        private const val TOKENS = "tokens.txt"
        private const val KEYWORDS = "hands_free_commands.txt"
        private const val BARE_REWIND = "rewind"
        private const val BARE_REWIND_LINE = "▁RI DER ▁NOT ES ▁RE W IN D @rewind"
        private const val REWIND_REPLAY_SAMPLES = SAMPLE_RATE * 3
        private const val REWIND_LEAD_IN_SAMPLES = SAMPLE_RATE * 450 / 1_000
        private const val REWIND_FOLLOW_UP_SAMPLES = SAMPLE_RATE * 1_200 / 1_000

        fun isSupported(context: Context): Boolean = runCatching {
            val assets = context.assets.list(MODEL).orEmpty().toSet()
            check(assets.containsAll(listOf(ENCODER, DECODER, JOINER, TOKENS, KEYWORDS)))
            System.loadLibrary("sherpa-onnx-jni")
        }.isSuccess
    }
}

private val rewindDurationWords = mapOf(
    10 to "TEN", 20 to "TWENTY", 30 to "THIRTY", 40 to "FORTY", 50 to "FIFTY", 60 to "SIXTY"
)
private val rewindUnitWords = setOf("SEC", "SECS", "SECOND", "SECONDS")
private val rewindNumberWords = setOf(
    "ZERO", "ONE", "TWO", "THREE", "FOUR", "FIVE", "SIX", "SEVEN", "EIGHT", "NINE", "TEN",
    "ELEVEN", "TWELVE", "THIRTEEN", "FOURTEEN", "FIFTEEN", "SIXTEEN", "SEVENTEEN", "EIGHTEEN",
    "NINETEEN", "TWENTY", "THIRTY", "FORTY", "FIFTY", "SIXTY", "SEVENTY", "EIGHTY", "NINETY",
    "HUNDRED", "THOUSAND", "HALF", "POINT"
)
private val rewindWordPattern = Regex("[A-Z0-9]+")

internal fun confirmedHandsFreeRewind(seconds: Int?, transcript: String): VoiceCommand.Rewind? {
    val words = rewindWordPattern.findAll(transcript.uppercase(Locale.ROOT)).map { it.value }.toList()
    if (words.isEmpty()) return null
    if (seconds == null) {
        val attemptedDuration = words.any { it in rewindUnitWords || it in rewindNumberWords || it.any(Char::isDigit) }
        return if (attemptedDuration) null else VoiceCommand.Rewind(10)
    }
    val expected = rewindDurationWords[seconds] ?: return null
    val withoutUnits = words.dropLastWhile { it in rewindUnitWords }
    val last = withoutUnits.lastOrNull()
    val previous = withoutUnits.getOrNull(withoutUnits.lastIndex - 1)
    return if (last == expected && previous !in rewindNumberWords) VoiceCommand.Rewind(seconds) else null
}

internal fun resultForHandsFreeKeyword(
    keyword: String,
    verifyRewind: (Int?) -> VoiceCommand.Rewind?
): LockScreenVoiceCommandDetector.Result? {
    val command = when (keyword) {
        "record" -> VoiceCommand.Record
        "stop" -> VoiceCommand.Stop
        "pause" -> VoiceCommand.Pause
        "play" -> VoiceCommand.Play
        "rewind" -> verifyRewind(null)
        "rewind_10" -> verifyRewind(10)
        "rewind_20" -> verifyRewind(20)
        "rewind_30" -> verifyRewind(30)
        "rewind_40" -> verifyRewind(40)
        "rewind_50" -> verifyRewind(50)
        "rewind_60" -> verifyRewind(60)
        "reject" -> return LockScreenVoiceCommandDetector.Result.Unclear
        else -> return null
    }
    return if (command != null) LockScreenVoiceCommandDetector.Result.Command(command)
    else LockScreenVoiceCommandDetector.Result.Unclear
}

/** Bounded PCM history used only to replay the current rewind phrase through the longer grammar. */
internal class RecentVoiceSamples(capacity: Int) {
    private val samples = FloatArray(capacity)
    var sampleCount = 0L
        private set

    fun append(waveform: FloatArray) {
        val offset = (waveform.size - samples.size).coerceAtLeast(0)
        val start = ((sampleCount + offset) % samples.size).toInt()
        val count = waveform.size - offset
        val first = minOf(count, samples.size - start)
        waveform.copyInto(samples, start, offset, offset + first)
        waveform.copyInto(samples, 0, offset + first)
        sampleCount += waveform.size
    }

    fun since(startSample: Long): FloatArray {
        val firstAvailable = (sampleCount - samples.size).coerceAtLeast(0L)
        val position = startSample.coerceIn(firstAvailable, sampleCount)
        val outputSize = (sampleCount - position).toInt()
        val start = (position % samples.size).toInt()
        val first = minOf(outputSize, samples.size - start)
        return FloatArray(outputSize).also { waveform ->
            samples.copyInto(waveform, 0, start, start + first)
            samples.copyInto(waveform, first, 0, outputSize - first)
        }
    }

    fun clear() {
        samples.fill(0f)
        sampleCount = 0L
    }
}
