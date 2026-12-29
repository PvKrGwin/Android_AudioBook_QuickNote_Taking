package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.WakeTrajectoryDsp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Evidence for the optional phone comparison. Never controls the player,
 * never changes the PCM used by the normal detector or the speaker verifier. */
internal object WakeSourceCheck {
    private const val SIZE = 512
    private const val HOP = SIZE / 2
    private const val COUNT = 7        // seven overlapping frames cover 128 ms
    private const val WIDTH = SIZE + (COUNT - 1) * HOP
    private val edges = intArrayOf(8, 12, 16, 24, 32, 48, 80, 128, HOP + 1)
    private val band = IntArray(HOP + 1) { k -> edges.indexOfFirst { k < it } }
    private val window = DoubleArray(SIZE) { sin(PI * (it + .5) / SIZE) }

    /** Return the original array unchanged on a no-op. Compare robust levels
     * surrounding a confirmed phone-speaker dip. Playback latency is uncertain,
     * so leave a gap around the request and wait for both readback and samples.
     * A drop is a clue, not proof: quiet syllables can also end during a dip. */
    fun suppress(audio: FloatArray, dip: WakeDip?, log: JSONObject): FloatArray {
        fun skip(reason: String): FloatArray {
            log.put("dipStatus", reason)
            return audio
        }
        if (dip == null) return skip("unavailable")
        if (audio.size != dip.size || dip.sample !in 0..audio.size || dip.verificationMs !in 0..1999 ||
            dip.toLevel !in 0 until dip.fromLevel || audio.size !in 3200..80000 ||
            audio.any { !it.isFinite() || it !in -1f..1f }) return skip("invalid_window")
        val before = dip.sample - 64 * 16 - WIDTH
        val after = dip.sample + maxOf(144, dip.verificationMs) * 16
        log.put("dipSample", dip.sample).put("dipVerificationMs", dip.verificationMs)
            .put("dipFromLevel", dip.fromLevel).put("dipToLevel", dip.toLevel)
            .put("dipBeforeSample", before).put("dipAfterSample", after)
        if (before < 0) return skip("insufficient_pre")
        if (after + WIDTH > audio.size) return skip("insufficient_post")

        val real = DoubleArray(SIZE)
        val imag = DoubleArray(SIZE)
        val level = DoubleArray(edges.size)
        fun spectrum(offset: Int) {
            for (j in real.indices) {
                val index = offset + j
                real[j] = if (index in audio.indices) audio[index] * window[j] else 0.0
            }
            imag.fill(0.0)
            WakeSpectralFilter.transform(real, imag, inverse = false)
            level.fill(0.0)
            for (k in 1..HOP) {
                val power = real[k] * real[k] + imag[k] * imag[k]
                level[band[k]] += if (k == HOP) power else 2.0 * power
            }
            for (b in level.indices)
                level[b] = 10.0 * log10(maxOf(1e-12, level[b] / (SIZE * HOP)))
        }
        fun statistics(start: Int): Array<DoubleArray> {
            val values = Array(edges.size) { DoubleArray(COUNT) }
            for (n in 0 until COUNT) {
                spectrum(start + n * HOP)
                for (b in values.indices) values[b][n] = level[b]
            }
            values.forEach { it.sort() }
            return values
        }
        try {
            val pre = statistics(before)
            val post = statistics(after)
            val old = DoubleArray(edges.size) { pre[it][3] }
            val new = DoubleArray(edges.size) { post[it][3] }
            val drop = DoubleArray(edges.size) { old[it] - new[it] }
            // Demand a consistent reduction across the central five frames.
            // Cap suppression at 4 dB even when the player becomes silent.
            val attenuation = DoubleArray(edges.size) { b ->
                val sustained = pre[b][1] - post[b][5]
                if (old[b] < -75.0 || drop[b] < 2.0 || sustained < 1.0 ||
                    pre[b][5] - pre[b][1] > 8.0) 0.0
                else minOf(4.0, .5 * drop[b], sustained)
            }
            val bands = attenuation.count { it > 0.0 }
            fun values(data: DoubleArray) = JSONArray().apply {
                for (v in data) put(round(v * 10) / 10.0)
            }
            log.put("dipBeforeDb", values(old)).put("dipAfterDb", values(new))
                .put("dipDropDb", values(drop)).put("dipBands", bands)
                .put("dipAttenuationDb", values(attenuation))
            if (bands == 0) return skip("no_consistent_drop")
            log.put("dipStatus", "estimated")

            // Sine-window overlap-add, with a quarter-second tail. Preserve
            // local speech rises above each measured background band.
            val out = audio.copyOf()
            val limit = minOf(audio.size, after + WIDTH + 4000)
            val gain = DoubleArray(edges.size)
            var offset = before - HOP
            while (offset < limit) {
                spectrum(offset)
                for (b in gain.indices) {
                    val protect = ((old[b] + 8.0 - level[b]) / 8.0).coerceIn(0.0, 1.0)
                    gain[b] = 10.0.pow(-attenuation[b] * protect / 20.0) - 1.0
                }
                // Synthesize the difference only, leaving unaffected bins alone.
                real[0] = 0.0
                imag[0] = 0.0
                for (k in 1..HOP) {
                    val delta = gain[band[k]]
                    real[k] *= delta
                    imag[k] *= delta
                    if (k != HOP) {
                        real[SIZE - k] = real[k]
                        imag[SIZE - k] = -imag[k]
                    }
                }
                WakeSpectralFilter.transform(real, imag, inverse = true)
                for (j in real.indices) {
                    val index = offset + j
                    if (index !in before until limit) continue
                    val fade = minOf(1.0, (index - before) / HOP.toDouble(), (limit - index) / HOP.toDouble())
                    out[index] += (real[j] * window[j] * fade / SIZE).toFloat()
                }
                offset += HOP
            }
            for (j in before until limit) out[j] = out[j].coerceIn(-1f, 1f)
            return out
        } finally {
            real.fill(0.0)
            imag.fill(0.0)
            level.fill(0.0)
        }
    }

    /** Compare voiced sections on either side of the name/Notes boundary.
     * A conflicting pair of reliable delays can veto a stitched phrase.
     * Mono spectral evidence is weaker and can never verify identity. */
    fun continuous(audio: FloatArray, start: Int, split: Int, end: Int,
                   stereo: WakeEnhancementWindow.Clip?, log: JSONObject): Boolean {
        fun result(reason: String, allowed: Boolean = true): Boolean {
            log.put("sourceContinuity", reason)
            return allowed
        }
        if (start < 0 || end > audio.size || split <= start || split >= end ||
            end - start !in 3200..64000) return result("uncertain")
        val right = stereo?.other
        val pair = stereo != null && right != null && stereo.maxLag in 1..16 &&
            stereo.primary.size == audio.size && right.size == audio.size
        log.put("sourcePairAvailable", pair).put("sourceStartSample", start)
            .put("sourceSplitSample", split).put("sourceEndSample", end)
        fun lag(a: Int, b: Int): Double? {
            if (!pair || b - a < 1600) return null
            val l = stereo.primary.copyOfRange(a, b)
            val r = right.copyOfRange(a, b)
            return try { WakeWordDirection.lag(l, r, stereo.maxLag) }
                   finally { l.fill(0f); r.fill(0f) }
        }
        val firstLag = lag(start, split)
        val lastLag = lag(split, end)
        firstLag?.let { log.put("sourceFirstLag", it) }
        lastLag?.let { log.put("sourceLastLag", it) }
        if (firstLag != null && lastLag != null) {
            val spread = abs(firstLag - lastLag)
            if (spread >= 2.0) return result("different_directions", false)
            if (spread <= .75) return result("same_direction")
        }

        val region = audio.copyOfRange(start, end)
        val frames = try { WakeTrajectoryDsp.extract(region)?.frames } finally { region.fill(0f) }
        if (frames == null) return result("uncertain")
        val cut = (split - start) / HOP
        // Discard the boundary frame. Require six clearly voiced frames on
        // each side and stable pitch before treating a large change as a veto.
        fun profile(lo: Int, hi: Int): Pair<DoubleArray, List<Int>>? {
            val shape = DoubleArray(9)
            val pitch = ArrayList<Int>()
            for (i in lo until hi) {
                val row = frames[i]
                if (row[9] < 120 || row[11] < 160 || row[10] == 0) continue
                pitch.add(row[10])
                for (b in shape.indices) shape[b] += row[b].toDouble()
            }
            if (pitch.size < 6) return null
            pitch.sort()
            val norm = sqrt(shape.sumOf { it * it })
            if (norm < 1.0) return null
            for (b in shape.indices) shape[b] /= norm
            return shape to pitch
        }
        val (leftShape, leftPitch) = profile(0, cut) ?: return result("uncertain")
        val (rightShape, rightPitch) = profile(cut + 1, frames.size) ?: return result("uncertain")
        val overlap = leftShape.indices.sumOf { leftShape[it] * rightShape[it] }.coerceIn(0.0, 1.0)
        // WakeTrajectoryDsp stores 1 + 254 * log_5(f0 / 80 Hz).
        val ratio = 5.0.pow(abs(leftPitch[leftPitch.size/2] - rightPitch[rightPitch.size/2]) / 254.0)
        fun stable(pitches: List<Int>) = pitches[pitches.lastIndex * 3 / 4] - pitches[pitches.lastIndex / 4] <= 25
        val stable = stable(leftPitch) && stable(rightPitch)
        log.put("sourceSpectralOverlap", overlap).put("sourcePitchRatio", ratio).put("sourcePitchStable", stable)
        return when {
            stable && overlap < .35 && ratio > 1.65 && ratio !in 1.90..2.10 -> result("mono_conflict", false)
            overlap >= .70 && ratio <= 1.40 -> result("mono_consistent")
            else -> result("uncertain")
        }
    }
}
