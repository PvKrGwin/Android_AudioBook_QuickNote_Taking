package com.praveen.ridernotes.voice

import kotlin.math.*

/** Descriptive measurements of one trimmed 16-kHz utterance; not a new identity gate. */
internal data class VoiceSignatureAcoustics(
    val durationMs: Double,
    val rmsDbfs: Double,
    val peakDbfs: Double,
    val voicedFraction: Double,
    // Robust low/median/high F0 (10th/50th/90th percentile), only if reliably voiced.
    val pitchHz: List<Double>?,
    val centroidHz: Double,
    val rolloffHz: Double,
    // Relative spectral power: 0–250, 250–500, 500–1000, 1000–2000,
    // 2000–4000 and 4000–8000 Hz. Measures timbre through this microphone.
    val bandFractions: List<Double>
) {
    fun validate() {
        require(durationMs.isFinite() && durationMs in 200.0..4000.0)
        require(rmsDbfs.isFinite() && rmsDbfs in -120.0..0.0)
        require(peakDbfs.isFinite() && peakDbfs in rmsDbfs..0.0)
        require(voicedFraction.isFinite() && voicedFraction in 0.0..1.0)
        pitchHz?.let { values ->
            require(values.size == 3 && values.all { it.isFinite() && it in 65.0..420.0 })
            require(values[0] <= values[1] && values[1] <= values[2])
        }
        require(centroidHz.isFinite() && centroidHz in 0.0..8000.0)
        require(rolloffHz.isFinite() && rolloffHz in 0.0..8000.0)
        require(bandFractions.size == 6 && bandFractions.all { it.isFinite() && it in 0.0..1.0 })
        require(abs(bandFractions.sum() - 1.0) < .001)
    }
}

/** Bounded, offline DSP. Called for enrollment only, never on every wake-listening frame. */
internal object VoiceSignatureAcousticAnalyzer {
    private const val RATE = 16000
    private const val FFT = 1024
    private const val FRAME = 640 // 40 ms
    private const val HOP = 320
    private val edges = doubleArrayOf(250.0, 500.0, 1000.0, 2000.0, 4000.0, 8001.0)
    private val taper = DoubleArray(FRAME) { .5 - .5 * cos(2 * PI * it / (FRAME - 1)) }

    fun analyze(pcm: FloatArray): VoiceSignatureAcoustics {
        require(pcm.size in 3200..64000 && pcm.all { it.isFinite() && it in -1f..1f })
        val rms = sqrt(pcm.sumOf { it.toDouble() * it } / pcm.size)
        val peak = pcm.maxOf { abs(it).toDouble() }
        val powers = DoubleArray(FFT / 2 + 1)
        val pitches = mutableListOf<Double>()
        val frameBands = mutableListOf<List<Double>>()
        var frames = 0
        for (start in 0..(pcm.size - FRAME) step HOP) {
            val mean = (0 until FRAME).sumOf { pcm[start + it].toDouble() } / FRAME
            val energy = (0 until FRAME).sumOf { (pcm[start + it] - mean).pow(2) } / FRAME
            // Ignore near-silent windows; the same relative gate is used for
            // all samples independent of absolute microphone gain.
            if (energy < maxOf(1e-7, rms * rms * .01)) continue
            frames++
            pitch(pcm, start)?.let { pitches.add(it) }
            val real = DoubleArray(FFT)
            val imag = DoubleArray(FFT)
            for (i in 0 until FRAME) real[i] = (pcm[start + i] - mean) * taper[i]
            fft(real, imag)
            val bands = DoubleArray(6)
            for (i in 1 until powers.size) {
                val power = real[i] * real[i] + imag[i] * imag[i]
                powers[i] += power
                val frequency = i.toDouble() * RATE / FFT
                bands[edges.indexOfFirst { frequency < it }.coerceAtLeast(0)] += power
            }
            val frameTotal = bands.sum()
            if (frameTotal > 1e-12) frameBands += bands.map { it / frameTotal }
        }
        val total = powers.sum()
        require(frames > 0 && total > 1e-12) { "No measurable speech spectrum; record again" }
        var weighted = 0.0
        var accumulated = 0.0
        var rolloff = 0.0
        var found = false
        for (i in powers.indices) {
            val frequency = i.toDouble() * RATE / FFT
            val power = powers[i]
            weighted += frequency * power
            accumulated += power
            if (!found && accumulated >= .85 * total) {
                rolloff = frequency
                found = true
            }
        }
        pitches.sort()
        val quantiles = if (pitches.size >= 3) listOf(.1, .5, .9).map {
            pitches[((pitches.size - 1) * it).roundToInt()]
        } else null
        return VoiceSignatureAcoustics(
            pcm.size * 1000.0 / RATE,
            20 * log10(rms.coerceAtLeast(1e-6)),
            20 * log10(peak.coerceAtLeast(1e-6)),
            pitches.size.toDouble() / frames,
            quantiles,
            weighted / total,
            rolloff,
            VoiceSignatureSpectralMatch.robustBands(frameBands)
        ).also { it.validate() }
    }

    /** Normalized autocorrelation on an anti-aliased 4-kHz frame. */
    private fun pitch(pcm: FloatArray, start: Int): Double? {
        val reduced = DoubleArray(FRAME / 4) { j ->
            (0..3).sumOf { pcm[start + j * 4 + it].toDouble() } / 4
        }
        val mean = reduced.average()
        for (i in reduced.indices) reduced[i] -= mean
        val correlations = DoubleArray(63)
        for (lag in 9..62) {
            var a = 0.0
            var b = 0.0
            var dot = 0.0
            for (i in 0 until reduced.size - lag) {
                val x = reduced[i]
                val y = reduced[i + lag]
                dot += x * y
                a += x * x
                b += y * y
            }
            correlations[lag] = if (a > 1e-10 && b > 1e-10) dot / sqrt(a * b) else 0.0
        }
        val peaks = (10..61).filter { correlations[it] >= correlations[it - 1] &&
            correlations[it] >= correlations[it + 1] && correlations[it] >= .72 }
        val best = peaks.maxOfOrNull { correlations[it] } ?: return null
        val lag = peaks.first { correlations[it] >= maxOf(.72, best * .92) }
        val l = correlations[lag - 1]
        val c = correlations[lag]
        val r = correlations[lag + 1]
        val denominator = l - 2 * c + r
        val shift = if (abs(denominator) > 1e-9) (.5 * (l - r) / denominator).coerceIn(-.5, .5) else 0.0
        return (4000.0 / (lag + shift)).takeIf { it in 65.0..420.0 }
    }

    private fun fft(real: DoubleArray, imag: DoubleArray) {
        var j = 0
        for (i in 1 until FFT) {
            var bit = FFT shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val t = real[i]; real[i] = real[j]; real[j] = t
            }
        }
        var len = 2
        while (len <= FFT) {
            val angle = -2 * PI / len
            val c = cos(angle); val s = sin(angle)
            for (start in 0 until FFT step len) {
                var wr = 1.0; var wi = 0.0
                for (offset in 0 until len / 2) {
                    val a = start + offset; val b = a + len / 2
                    val tr = wr * real[b] - wi * imag[b]
                    val ti = wr * imag[b] + wi * real[b]
                    real[b] = real[a] - tr; imag[b] = imag[a] - ti
                    real[a] += tr; imag[a] += ti
                    val next = wr * c - wi * s
                    wi = wr * s + wi * c
                    wr = next
                }
            }
            len *= 2
        }
    }
}

/** Relative per-frame power; transient loudness cannot dominate the distribution.
 * Trim the highest/lowest decile by band, then re-normalize. This is descriptive
 * timbre evidence, not source separation or a standalone speaker identifier. */
internal object VoiceSignatureSpectralMatch {
    fun robustBands(rows: List<List<Double>>): List<Double> {
        require(rows.isNotEmpty() && rows.all { it.size == 6 })
        val means = List(6) { band ->
            val sorted = rows.map { it[band] }.sorted()
            val trim = sorted.size / 10
            sorted.subList(trim, sorted.size - trim).average()
        }
        val total = means.sum()
        require(total.isFinite() && total > 0)
        return means.map { it / total }
    }

    /** Bhattacharyya overlap of normalized distributions, in [0, 1]. */
    fun similarity(a: List<Double>, b: List<Double>): Double? {
        if (a.size != 6 || b.size != 6 ||
            (a + b).any { !it.isFinite() || it < 0 } || a.sum() <= 0 || b.sum() <= 0) return null
        val asTotal = a.sum()
        val bsTotal = b.sum()
        return a.indices.sumOf { sqrt(a[it] / asTotal * b[it] / bsTotal) }.coerceIn(0.0, 1.0)
    }

    fun referenceScore(profile: VoiceSignatureProfile, ids: Set<String>, bands: List<Double>): Double? =
        ids.mapNotNull { id ->
            val scores = profile.savedObservations[id].orEmpty().mapNotNull { row ->
                row.acoustics?.bandFractions?.let { similarity(bands, it) }
            }.sorted()
            if (scores.size < 3) null else scores[scores.size / 2]
        }.maxOrNull()
}
