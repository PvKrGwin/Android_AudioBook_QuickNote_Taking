package com.praveen.ridernotes.recording

import kotlin.math.log10

/** Fixed 20 ms frames, independent of Android read sizes. Reader-thread owned. */
private class CommandLevelFrames {
    data class Frame(val startSample: Long, val dbfs: Double)
    private var total = 0L
    private var count = 0
    private var power = 0.0

    fun append(pcm: ShortArray, size: Int, emit: (Frame) -> Unit) {
        require(size in 0..pcm.size)
        for (i in 0 until size) {
            val value = pcm[i] / 32768.0
            power += value * value
            count++
            total++
            if (count == FRAME_SAMPLES) {
                val frame = Frame(total - FRAME_SAMPLES, 10.0 * log10((power / count).coerceAtLeast(1e-12)))
                discardPartial()
                emit(frame)
            }
        }
    }

    fun discardPartial() {
        count = 0
        power = 0.0
    }

    fun reset() {
        total = 0L
        discardPartial()
    }

    companion object {
        const val FRAME_SAMPLES = 320 // 16 kHz, 20 ms
    }
}

/**
 * Admit only after 200 ms of qualifying sound in a rolling 500 ms window.
 * Short spikes are insufficient. Changing the effective threshold invalidates
 * previous evidence. Returns the first qualifying sample for bounded pre-roll.
 */
internal class CommandSoundAdmission {
    private val frames = CommandLevelFrames()
    private val evidence = ArrayDeque<CommandLevelFrames.Frame>()
    private var threshold: Double? = null
    private var accepted: Long? = null

    fun observe(pcm: ShortArray, size: Int, minimumDbfs: Double): Long? {
        accepted?.let { return it }
        require(minimumDbfs.isFinite())
        if (threshold != minimumDbfs) {
            threshold = minimumDbfs
            evidence.clear()
            frames.discardPartial()
        }
        frames.append(pcm, size) { frame ->
            if (accepted == null) {
                evidence.addLast(frame)
                if (evidence.size > 25) evidence.removeFirst()
                val above = evidence.filter { it.dbfs >= minimumDbfs }
                if (above.size >= 10) accepted = above.first().startSample
            }
        }
        return accepted
    }

    fun reset() {
        frames.reset()
        evidence.clear()
        accepted = null
        threshold = null
    }
}

/**
 * Estimate residual background after the existing native input filters.
 * Observe only during idle, confirmed phone-speaker media capture. Exclude
 * the most recent 500 ms to reduce wake-phrase contamination. This is a
 * robust level estimate, not a digital playback reference or voice identity.
 */
internal class SpeakerResidualNoiseFloor {
    private val frames = CommandLevelFrames()
    private val history = ArrayDeque<Double>()

    fun observe(pcm: ShortArray, size: Int) {
        frames.append(pcm, size) {
            history.addLast(it.dbfs)
            if (history.size > 150) history.removeFirst()
        }
    }

    fun estimate(): Double? {
        val older = history.toList().dropLast(25)
        if (older.size < 50) return null
        val sorted = older.sorted()
        return sorted[(sorted.size - 1) * 35 / 100]
    }

    fun reset() {
        frames.reset()
        history.clear()
    }
}

internal data class CommandSoundLevels(val admissionDbfs: Double, val endpointDbfs: Double)

/** Conservative adaptive margin; do not make a user's chosen floor stricter by over 12 dB. */
internal fun commandSoundLevels(configuredDbfs: Double, speakerResidualDbfs: Double?): CommandSoundLevels {
    val base = configuredDbfs.coerceIn(-60.0, -20.0)
    val residual = speakerResidualDbfs?.takeIf { it.isFinite() }
    val admission = if (residual != null) maxOf(base, minOf(residual + 8.0, base + 12.0, -20.0)) else base
    // Keep an independent quieter endpoint to preserve syllables after admission.
    // Avoid raising it above the gate, including at the most sensitive setting.
    val ordinaryEndpoint = minOf(-44.4, admission - 3.0)
    val endpoint = if (residual != null) maxOf(ordinaryEndpoint, minOf(admission - 3.0, residual + 3.0))
        else ordinaryEndpoint
    return CommandSoundLevels(admission, endpoint)
}
