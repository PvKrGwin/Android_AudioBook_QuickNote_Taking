package com.praveen.ridernotes.recording

import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.security.MessageDigest

/**
 * Local speech classification on the recorder's existing 16 kHz PCM. This is not
 * speaker identification: nearby voices and audible TV speech may count as speech.
 * A missing, corrupt or failed model always disables silence-based stopping.
 */
internal class HandsFreeSpeechActivityDetector(context: Context) : AutoCloseable {
    private val confidence = RecordingSpeechConfidence()
    private val window = FloatArray(WINDOW_SAMPLES)
    private var windowCount = 0
    private var suspended = false
    private var closed = false
    private var latestActivity = RecordingSpeechActivity.NO_SPEECH
    private var latestProbability = 0f
    private var failure: String? = null
    private var vad: Vad? = runCatching {
        // Validate before entering the native model constructor, including on
        // devices with a partially copied or otherwise damaged APK resource.
        val digest = MessageDigest.getInstance("SHA-256")
        context.assets.open(MODEL).use { input ->
            val buffer = ByteArray(8_192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val checksum = digest.digest().joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
        check(checksum == MODEL_SHA256) { "Speech model checksum mismatch" }
        Vad(
            assetManager = context.assets,
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(model = MODEL, windowSize = WINDOW_SAMPLES),
                sampleRate = SAMPLE_RATE,
                numThreads = 1,
                provider = "cpu",
                debug = false
            )
        )
    }.onFailure { failure = it.javaClass.simpleName }.getOrNull()

    val diagnostic: String get() = synchronized(this) {
        val reason = failure
        when {
            reason != null -> "Speech activity unavailable ($reason) · silence auto-stop disabled"
            closed -> "Speech activity detector closed"
            suspended -> "Speech activity paused for a command or app announcement"
            else -> "Local Silero speech activity · ${latestActivity.name.lowercase()} · probability " +
                String.format(java.util.Locale.ROOT, "%.2f", latestProbability)
        }
    }

    /** Ineligible command/cue PCM is discarded and cannot refresh speech activity. */
    @Synchronized
    fun accept(samples: ShortArray, count: Int, eligible: Boolean = true,
               onProbability: ((Float) -> Unit)? = null): RecordingSpeechActivity {
        val active = vad ?: return RecordingSpeechActivity.UNAVAILABLE
        if (closed) return RecordingSpeechActivity.UNAVAILABLE
        if (count < 0 || count > samples.size) return disable(IllegalArgumentException("Invalid PCM count"))
        if (!eligible) {
            if (!suspended) {
                runCatching { active.reset() }.onFailure { return disable(it) }
                confidence.reset()
                windowCount = 0
                latestActivity = RecordingSpeechActivity.NO_SPEECH
                latestProbability = 0f
            }
            suspended = true
            return RecordingSpeechActivity.NO_SPEECH
        }
        suspended = false
        var speechInChunk = false
        for (index in 0 until count) {
            window[windowCount++] = samples[index] / 32768f
            if (windowCount != WINDOW_SAMPLES) continue
            val probability = runCatching { active.compute(window) }.getOrElse { return disable(it) }
            windowCount = 0
            latestProbability = probability
            latestActivity = confidence.accept(probability, WINDOW_SAMPLES)
            if (latestActivity == RecordingSpeechActivity.UNAVAILABLE) {
                return disable(IllegalStateException("Invalid speech probability"))
            }
            onProbability?.invoke(probability)
            speechInChunk = speechInChunk || latestActivity == RecordingSpeechActivity.SPEECH
        }
        return if (speechInChunk) RecordingSpeechActivity.SPEECH else latestActivity
    }

    private fun disable(error: Throwable): RecordingSpeechActivity {
        failure = error.javaClass.simpleName
        runCatching { vad?.release() }
        vad = null
        confidence.reset()
        windowCount = 0
        latestActivity = RecordingSpeechActivity.UNAVAILABLE
        return RecordingSpeechActivity.UNAVAILABLE
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { vad?.release() }
        vad = null
        confidence.reset()
        windowCount = 0
    }

    /** One exact model frame for the post-cue command gate. The recorder's
     * longer speech-onset and release policy stays independent. */
    fun commandFrameProbability(pcm: ShortArray): Float? {
        require(pcm.size == WINDOW_SAMPLES)
        return if (accept(pcm, pcm.size) == RecordingSpeechActivity.UNAVAILABLE) null else latestProbability
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW_SAMPLES = 512
        const val MODEL = "voice-vad/silero_vad.onnx"
        const val MODEL_SHA256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"
    }
}
