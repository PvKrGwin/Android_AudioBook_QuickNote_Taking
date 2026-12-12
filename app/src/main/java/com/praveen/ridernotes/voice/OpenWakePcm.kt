/*
 * Adapted from msnilsen/openwakeword-android (b49f3ab14cf558ac0c2aef73a5e6c83da7a08558).
 * Apache-2.0; upstream: https://github.com/msnilsen/openwakeword-android
 * Modified to consume Rider Notes' existing PCM stream rather than open a second microphone.
 */
package com.praveen.ridernotes.voice

import android.content.Context
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.util.Log
import java.nio.FloatBuffer

internal class OpenWakePcm(context: Context, val threshold: Float = 0.5f) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1); setInterOpNumThreads(1) }
    private val ortEnv = env
    private val melSpecSession = env.createSession(context.assets.open("openwakeword/melspectrogram.onnx").use { it.readBytes() }, opts)
    private val embeddingSession = env.createSession(context.assets.open("openwakeword/embedding_model.onnx").use { it.readBytes() }, opts)
    private val wakeWordSession = env.createSession(context.assets.open("openwakeword/hey_jarvis_v0.1.onnx").use { it.readBytes() }, opts)
    private val wakeWordInputName = wakeWordSession.inputNames.first()
    private val rawBuffer = FloatArray(16000 * 10)
    private var rawWritePos = 0
    private var rawTotalWritten = 0L
    private val melBuffer = ArrayList<FloatArray>()
    private val featureBuffer = ArrayList<FloatArray>()
    private val frame = ShortArray(1280)
    private var filled = 0
    var score = 0f
        private set
    var peakScore = 0f
        private set
    var predictionCount = 0
        private set
    init { reset() }
    fun reset() {
        rawBuffer.fill(0f); rawWritePos = 0; rawTotalWritten = 0L; filled = 0
        melBuffer.clear(); featureBuffer.clear()
        repeat(MEL_WINDOW_FRAMES) { melBuffer.add(FloatArray(MEL_BINS) { 1f }) }
        repeat(FEATURE_WINDOW) { featureBuffer.add(FloatArray(EMBEDDING_DIM)) }
        score = 0f; peakScore = 0f; predictionCount = 0
    }
    fun accept(samples: ShortArray, count: Int): Boolean {
        var detected = false
        for (i in 0 until count) {
            frame[filled++] = samples[i]
            if (filled != frame.size) continue
            filled = 0
            addToRawBuffer(frame)
            if (rawTotalWritten < 1760) continue
            val mel = computeMelSpectrogram(getLastNSamples(1760)) ?: error("Wake mel inference failed")
            melBuffer.addAll(mel)
            while (melBuffer.size > MEL_WINDOW_FRAMES) melBuffer.removeAt(0)
            val embedding = computeEmbedding(melBuffer) ?: error("Wake embedding inference failed")
            featureBuffer.add(embedding)
            while (featureBuffer.size > FEATURE_WINDOW) featureBuffer.removeAt(0)
            score = runWakeWordModel(featureBuffer)
            check(score.isFinite() && score in 0f..1f) { "Wake classifier returned invalid score: $score" }
            if (++predictionCount > 5) {
                peakScore = maxOf(peakScore, score)
                if (score >= threshold) detected = true
            }
        }
        return detected
    }
    override fun close() {
        runCatching { wakeWordSession.close() }
        runCatching { embeddingSession.close() }
        runCatching { melSpecSession.close() }
        runCatching { opts.close() }
    }
    private companion object {
        const val TAG = "OpenWakePcm"
        const val MEL_WINDOW_FRAMES = 76
        const val MEL_BINS = 32
        const val EMBEDDING_DIM = 96
        const val FEATURE_WINDOW = 16
    }
    private fun addToRawBuffer(frame: ShortArray) {
        for (sample in frame) {
            rawBuffer[rawWritePos] = sample.toFloat()
            rawWritePos = (rawWritePos + 1) % rawBuffer.size
        }
        rawTotalWritten += frame.size
    }

    private fun getLastNSamples(n: Int): FloatArray {
        val result = FloatArray(n)
        val available = minOf(n.toLong(), rawBuffer.size.toLong(), rawTotalWritten).toInt()
        var readPos = (rawWritePos - available + rawBuffer.size) % rawBuffer.size
        for (i in 0 until available) {
            result[n - available + i] = rawBuffer[readPos]
            readPos = (readPos + 1) % rawBuffer.size
        }
        return result
    }

    // ------------------------------------------------------------------

    private fun computeMelSpectrogram(audio: FloatArray): List<FloatArray>? {
        val env = ortEnv ?: return null
        val session = melSpecSession ?: return null
        return try {
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(audio), longArrayOf(1, audio.size.toLong())
            ).use { input ->
                session.run(mapOf("input" to input)).use { result ->
                    val output = result[0] as OnnxTensor
                    val shape = output.info.shape // [1, 1, T, 32]
                    val flat = output.floatBuffer
                    val numFrames = shape[2].toInt()
                    val numBins = shape[3].toInt()

                    ArrayList<FloatArray>(numFrames).also { frames ->
                        for (f in 0 until numFrames) {
                            val melFrame = FloatArray(numBins)
                            for (b in 0 until numBins) {
                                melFrame[b] = flat.get(f * numBins + b) / 10.0f + 2.0f
                            }
                            frames.add(melFrame)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Mel spectrogram error", e)
            null
        }
    }

    private fun computeEmbedding(melWindow: List<FloatArray>): FloatArray? {
        val env = ortEnv ?: return null
        val session = embeddingSession ?: return null
        return try {
            val flatData = FloatArray(MEL_WINDOW_FRAMES * MEL_BINS)
            for (i in 0 until MEL_WINDOW_FRAMES) {
                System.arraycopy(melWindow[i], 0, flatData, i * MEL_BINS, MEL_BINS)
            }
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(flatData),
                longArrayOf(1, MEL_WINDOW_FRAMES.toLong(), MEL_BINS.toLong(), 1)
            ).use { input ->
                session.run(mapOf("input_1" to input)).use { result ->
                    val buf = (result[0] as OnnxTensor).floatBuffer
                    FloatArray(EMBEDDING_DIM) { buf.get(it) }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Embedding error", e)
            null
        }
    }

    private fun runWakeWordModel(features: List<FloatArray>): Float {
        val env = ortEnv
        val session = wakeWordSession
        val inputName = wakeWordInputName
        return try {
            val flatData = FloatArray(FEATURE_WINDOW * EMBEDDING_DIM)
            for (i in 0 until FEATURE_WINDOW) {
                System.arraycopy(features[i], 0, flatData, i * EMBEDDING_DIM, EMBEDDING_DIM)
            }
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(flatData),
                longArrayOf(1, FEATURE_WINDOW.toLong(), EMBEDDING_DIM.toLong())
            ).use { input ->
                session.run(mapOf(inputName to input)).use { result ->
                    (result[0] as OnnxTensor).floatBuffer.get(0)
                }
            }
        } catch (e: Exception) {
            throw IllegalStateException("Wake classifier inference failed: ${e.message}", e)
        }
    }

}
