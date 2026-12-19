package com.praveen.ridernotes.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import kotlin.math.log10

/** The same fixed pretrained model is used for enrollment and candidate audio. */
internal const val VOICE_SIGNATURE_MODEL_ID = "campplus-en-98daf9bc-v1"

internal object VoiceSignatureAudio {
    private const val RATE = 16_000
    private const val FRAME = 320

    /**
     * Reject absent, clipped, too short or overlong input. Trim only silence,
     * not the quiet syllables within an utterance. This is a quality screen,
     * not a voice/activity classifier or proof that a recording is live.
     */
    fun trimmed(input: FloatArray, admittedCommandDbfs: Double? = null): FloatArray? {
        if (input.size !in (RATE / 5)..(RATE * 6) ||
            input.any { !it.isFinite() || it < -1f || it > 1f }) return null
        if (input.count { kotlin.math.abs(it) >= .995f } * 100 > input.size) return null
        val frames = (0 until input.size / FRAME).map { frame ->
            val start = frame * FRAME
            var power = 0.0
            for (i in start until start + FRAME) power += input[i].toDouble() * input[i]
            10.0 * log10((power / FRAME).coerceAtLeast(1e-12))
        }
        val peak = frames.maxOrNull() ?: return null
        val gate = maxOf(-48.0, peak - 27.0)
        val ordinary = if (peak >= -40.0) frames.indices.filter { frames[it] >= gate } else emptyList()
        // Keep the original trim whenever it works. Only a command that
        // already passed live admission can retry at its actual input level.
        // Require the same 200 ms of qualifying sound, even after a loud spike.
        val active = if (ordinary.size >= 10) ordinary else {
            val level = admittedCommandDbfs ?: return null
            if (!level.isFinite() || level < WakeListeningPreferences.MIN_COMMAND_DBFS ||
                level > WakeListeningPreferences.MAX_COMMAND_DBFS) return null
            frames.indices.filter { frames[it] >= level }
        }
        if (active.size < 10) return null
        val first = (active.first() * FRAME - RATE / 20).coerceAtLeast(0)
        val last = ((active.last() + 1) * FRAME + RATE / 20).coerceAtMost(input.size)
        if (last - first > RATE * 4) return null
        return input.copyOfRange(first, last)
    }
}

/** Reader/worker-thread owned. The extractor is never called continuously on idle PCM. */
internal class VoiceSignatureEngine(private val context: Context) : AutoCloseable {
    private var extractor: SpeakerEmbeddingExtractor? = null

    @Synchronized
    fun embedding(audio: FloatArray, admittedCommandDbfs: Double? = null): FloatArray? {
        val pcm = VoiceSignatureAudio.trimmed(audio, admittedCommandDbfs)
            ?: admittedCommandDbfs?.let { SoftWakeSignal.shortCommand(audio, it) }
            ?: return null
        try {
            val model = extractor ?: SpeakerEmbeddingExtractor(
                assetManager = context.applicationContext.assets,
                config = SpeakerEmbeddingExtractorConfig(
                    model = "voice-signature/campplus.onnx",
                    numThreads = 1,
                    debug = false,
                    provider = "cpu"
                )
            ).also { extractor = it }
            val stream = model.createStream()
            try {
                stream.acceptWaveform(pcm, 16_000)
                stream.inputFinished()
                if (!model.isReady(stream)) return null
                val result = model.compute(stream)
                if (result.size != model.dim()) return null
                return VoiceSignatureMatch.normalized(result)
            } finally { stream.release() }
        } finally { pcm.fill(0f) }
    }

    @Synchronized
    override fun close() {
        val model = extractor
        extractor = null
        model?.release()
    }
}
