package com.praveen.ridernotes.recording

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Optional second pass over a bounded 16 kHz wake candidate. Estimate persistent
 * background independently in each frequency bin, even on a single channel.
 * Overlapping voices can share bins and vary together, so callers should keep
 * the original candidate and apply the usual wake and speaker checks.
 */
internal object WakeSpectralFilter {
    private const val SIZE = 512 // 32 ms
    private const val HOP = SIZE / 2
    private const val BINS = HOP + 1
    private const val MIN_GAIN = 0.40
    private val window = DoubleArray(SIZE) { sin(PI * (it + .5) / SIZE) }
    private val cosine = DoubleArray(HOP) { cos(2 * PI * it / SIZE) }
    private val sine = DoubleArray(HOP) { sin(2 * PI * it / SIZE) }

    fun enhance(input: FloatArray): FloatArray {
        if (input.size !in 3_200..64_000 || input.any { !it.isFinite() || it !in -1f..1f }) {
            return FloatArray(input.size) { i ->
                val value = input[i]
                if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
            }
        }
        // Pad by a hop on each side so the squared sine windows sum to one
        // across the entire candidate, including the first and last sample.
        val frames = (input.size + HOP - 1) / HOP + 1
        val complete = (input.size - SIZE) / HOP + 1
        val spectra = FloatArray(frames * BINS * 2)
        val real = DoubleArray(SIZE)
        val imag = DoubleArray(SIZE)
        val floor = DoubleArray(BINS)
        val gains = DoubleArray(BINS) { 1.0 }
        val raw = DoubleArray(BINS)
        val levels = DoubleArray(complete - 2)
        val output = FloatArray(input.size)
        try {
            for (frame in 0 until frames) {
                val offset = (frame - 1) * HOP
                for (i in 0 until SIZE) {
                    val index = offset + i
                    real[i] = if (index in input.indices) input[index] * window[i] else 0.0
                }
                imag.fill(0.0)
                transform(real, imag, inverse = false)
                for (bin in 0 until BINS) {
                    val index = 2 * (frame * BINS + bin)
                    spectra[index] = real[bin].toFloat()
                    spectra[index + 1] = imag[bin].toFloat()
                }
            }

            // Exclude zero-padded edges. The lower quintile of smoothed power
            // captures a continuous hum while short syllables barely affect it.
            for (bin in 0 until BINS) {
                var previous = power(spectra, 1, bin)
                var current = power(spectra, 2, bin)
                for (i in levels.indices) {
                    val next = power(spectra, i + 3, bin)
                    levels[i] = .25 * previous + .5 * current + .25 * next
                    previous = current
                    current = next
                }
                levels.sort()
                floor[bin] = levels[levels.lastIndex / 5]
            }

            for (frame in 0 until frames) {
                for (bin in 0 until BINS) {
                    val energy = power(spectra, frame, bin)
                    raw[bin] = if (floor[bin] == 0.0) 1.0 else
                        (1.0 - .90 * floor[bin] / maxOf(energy, floor[bin])).coerceAtLeast(MIN_GAIN)
                }
                for (bin in 0 until BINS) {
                    // Smooth across adjacent bins and restore gain quickly on
                    // rising speech energy. Never amplify weak or missing bins.
                    val target = .75 * raw[bin] + .125 * (raw[maxOf(0, bin - 1)] + raw[minOf(HOP, bin + 1)])
                    val blend = if (frame == 0) 1.0 else if (target > gains[bin]) .85 else .45
                    gains[bin] += blend * (target - gains[bin])
                    val index = 2 * (frame * BINS + bin)
                    real[bin] = spectra[index] * gains[bin]
                    imag[bin] = spectra[index + 1] * gains[bin]
                    if (bin in 1 until HOP) {
                        real[SIZE - bin] = real[bin]
                        imag[SIZE - bin] = -imag[bin]
                    }
                }
                transform(real, imag, inverse = true)
                val offset = (frame - 1) * HOP
                for (i in 0 until SIZE) {
                    val index = offset + i
                    if (index in output.indices) output[index] += (real[i] * window[i] / SIZE).toFloat()
                }
            }
            for (i in output.indices) output[i] = output[i].coerceIn(-1f, 1f)
            return output
        } finally {
            spectra.fill(0f)
            real.fill(0.0)
            imag.fill(0.0)
            levels.fill(0.0)
            floor.fill(0.0)
        }
    }

    private fun power(spectra: FloatArray, frame: Int, bin: Int): Double {
        val index = 2 * (frame * BINS + bin)
        val re = spectra[index].toDouble()
        val im = spectra[index + 1].toDouble()
        return re * re + im * im
    }

    // In-place radix-2 FFT. The synthesis window applies the inverse scale.
    internal fun transform(real: DoubleArray, imag: DoubleArray, inverse: Boolean) {
        var j = 0
        for (i in 1 until SIZE) {
            var bit = HOP
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val re = real[i]
                val im = imag[i]
                real[i] = real[j]
                imag[i] = imag[j]
                real[j] = re
                imag[j] = im
            }
        }
        var width = 2
        while (width <= SIZE) {
            val half = width / 2
            val step = SIZE / width
            for (base in 0 until SIZE step width) {
                for (k in 0 until half) {
                    val a = base + k
                    val b = a + half
                    val wr = cosine[k * step]
                    val wi = if (inverse) sine[k * step] else -sine[k * step]
                    val re = wr * real[b] - wi * imag[b]
                    val im = wr * imag[b] + wi * real[b]
                    real[b] = real[a] - re
                    imag[b] = imag[a] - im
                    real[a] += re
                    imag[a] += im
                }
            }
            width *= 2
        }
    }
}
