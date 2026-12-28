package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceSignatureAcousticAnalyzer
import com.praveen.ridernotes.voice.VoiceSignatureAudio
import com.praveen.ridernotes.voice.VoiceSignatureRoute
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

private const val SAMPLE_RATE = 16_000
private const val WINDOW = SAMPLE_RATE * 7 / 2
private const val FRAME = SAMPLE_RATE / 50

/** Reader-owned 3.5 s of mono PCM. Never opens a mic or performs I/O on the reader. */
internal class WakeAudioBuffer {
    private val ring = ShortArray(WINDOW)
    private var next = 0
    private var used = 0
    private var input: VoiceSignatureRoute? = null

    @Synchronized
    fun observe(samples: ShortArray, count: Int, route: VoiceSignatureRoute? = null) {
        val end = count.coerceIn(0, samples.size)
        if (end == 0) return
        if (input != route) {
            reset()
            input = route
        }
        val n = minOf(end, ring.size)
        val first = minOf(n, ring.size - next)
        samples.copyInto(ring, next, end - n, end - n + first)
        if (first < n) samples.copyInto(ring, 0, end - n + first, end)
        next = (next + n) % ring.size
        used = minOf(used + n, ring.size)
    }

    /** Independent copy, oldest first. The log worker clears it after use. */
    @Synchronized
    fun snapshot(): ShortArray {
        val out = ShortArray(used)
        val start = (ring.size + next - used) % ring.size
        val first = minOf(used, ring.size - start)
        ring.copyInto(out, 0, start, start + first)
        if (first < used) ring.copyInto(out, first, 0, used - first)
        return out
    }

    @Synchronized
    fun reset() {
        ring.fill(0)
        input = null
        next = 0
        used = 0
    }
}

/** Off-reader measurements only. Playback, background voices and mic processing
 * all contribute to the signal. No result here affects command admission. */
internal object WakeAudioAnalysis {
    fun measure(samples: ShortArray): JSONObject = measure(samples, maxOf(0, samples.size - 2 * SAMPLE_RATE))

    /** A command is already segmented. It has no separate background window. */
    fun measureCommand(samples: ShortArray): JSONObject = measure(samples, 0)

    private fun measure(samples: ShortArray, start: Int): JSONObject {
        val result = JSONObject()
            .put("sampleRateHz", SAMPLE_RATE)
            .put("durationMs", samples.size * 1000.0 / SAMPLE_RATE)
            .put("acousticsSource", "unavailable")
        if (samples.isEmpty()) return result
        var total = 0.0
        var peak = 0
        var clipped = 0
        for (sample in samples) {
            val amplitude = abs(sample.toInt())
            total += amplitude.toDouble() * amplitude
            peak = maxOf(peak, amplitude)
            if (amplitude >= 32_605) clipped++ // Same 99.5% criterion as enrollment.
        }
        result.put("rmsDbfs", db(total / samples.size))
            .put("peakDbfs", db(peak.toDouble() * peak))
            .put("clippedFraction", clipped.toDouble() / samples.size)
        measureLevels(samples, start, result)
        val signal = FloatArray(samples.size - start) { samples[start + it] / 32768f }
        val trimmed = VoiceSignatureAudio.trimmed(signal)
        try {
            val measured = runCatching { VoiceSignatureAcousticAnalyzer.analyze(trimmed ?: signal) }.getOrNull()
            if (measured != null) {
                result.put("acousticsSource", if (trimmed == null) "untrimmed" else "trimmed")
                    .put("acoustics", WakeReference.acoustics(listOf(measured)))
            }
        } finally {
            trimmed?.fill(0f)
            signal.fill(0f)
        }
        return result
    }

    private fun db(power: Double) = 10.0 * log10((power / (32768.0 * 32768.0)).coerceAtLeast(1e-12))

    /** Use disjoint 20 ms frames, ignoring a leading partial frame. The final
     * 2 s may contain both speech and noise. The preceding 0.5–1.5 s supplies a
     * separate ambient estimate. Silence or no measurable lift gives no SNR. */
    private fun measureLevels(samples: ShortArray, start: Int, result: JSONObject) {
        fun percentile(end: Int, count: Int, p: Double): Double {
            val powers = DoubleArray(count) { frame ->
                val offset = end - (count - frame) * FRAME
                var sum = 0.0
                for (i in offset until offset + FRAME) sum += samples[i].toDouble() * samples[i]
                sum / FRAME
            }
            powers.sort()
            return powers[((count - 1) * p).roundToInt()]
        }
        val frames = (samples.size - start) / FRAME
        if (frames == 0) return
        val signal = percentile(samples.size, frames, .90)
        result.put("signalDbfs", db(signal)).put("signalWindowMs", frames * 20)
        val history = minOf(start / FRAME, 75)
        if (history < 25) return
        val noise = percentile(start, history, .20)
        result.put("noiseFloorDbfs", db(noise)).put("noiseWindowMs", history * 20)
        if (noise > 0 && signal > noise) {
            result.put("snrEstimateDb", 10 * log10((signal - noise) / noise))
        }
    }

    /** Called only when the user opted into retaining short audio clips. */
    fun wav(samples: ShortArray): ByteArray {
        val bytes = samples.size * 2
        val out = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray(Charsets.US_ASCII))
            .putInt(36 + bytes)
            .put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            .putInt(16).putShort(1).putShort(1)
            .putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
            .put("data".toByteArray(Charsets.US_ASCII)).putInt(bytes)
        out.asShortBuffer().put(samples)
        return out.array()
    }
}
