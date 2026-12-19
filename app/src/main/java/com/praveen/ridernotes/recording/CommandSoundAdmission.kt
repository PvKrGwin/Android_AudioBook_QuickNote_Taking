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

/**
 * Command-only segmentation. A quiet room can still be louder than a sensitive
 * slider setting. Estimate the room again on the selected command microphone,
 * since it can differ completely from the wake microphone. Count PCM samples,
 * independent of AudioRecord's variable read sizes.
 */
internal class CommandSpeechBoundary {
    private data class Frame(val start: Long, val db: Double, val speech: Boolean)

    private val samples = ShortArray(512) // One 32 ms Silero frame at 16 kHz.
    private val recent = ArrayDeque<Frame>()
    private val energyGate = CommandSoundAdmission()
    private var buffered = 0
    private var processed = 0L
    private var levels: CommandSoundLevels? = null
    private var start: Long? = null
    private var peak = -120.0
    private var previous = -120.0
    private var beforePrevious = -120.0
    private var ambient: Double? = null
    var loudestDbfs: Double? = null
        private set
    var maxSpeech: Float? = null
        private set
    var speechSupported = false
        private set
    // Rejected but audible input cannot authorize a default rewind.
    var answerEnergy = false
        private set
    private var ordinaryQuiet = 0
    private var weakerSound = 0
    private var voicedRun = 0
    private var foreground = -120.0
    // The usual endpoint needs 500 ms. A relative drop with speech still
    // present must last an extra 200 ms. Never add the two runs together.
    val quietSamples: Int get() = maxOf(ordinaryQuiet, weakerSound - 3_200)
    val endedOverBackground: Boolean get() = ordinaryQuiet < 8_000 && weakerSound >= 11_200

    // A standalone Stop has no trailing duration argument. It can ask for
    // final decoding after a genuine break, never issue a command by itself.
    fun stopReady(partial: String?, amountOnly: Boolean): Boolean =
        !amountOnly && speechSupported && partial?.trim().equals("stop", ignoreCase = true) &&
            (ordinaryQuiet >= 6_144 || weakerSound >= 9_216)

    fun observe(pcm: ShortArray, size: Int, limits: CommandSoundLevels, classify: (ShortArray) -> Float?): Long? {
        require(size in 0..pcm.size)
        if (start == null && levels != limits) {
            recent.clear()
            energyGate.reset()
            buffered = 0
            voicedRun = 0
            previous = -120.0
            beforePrevious = -120.0
            loudestDbfs = null
            maxSpeech = null
            levels = limits
        }
        var offset = 0
        while (offset < size) {
            val n = minOf(samples.size - buffered, size - offset)
            pcm.copyInto(samples, buffered, offset, offset + n)
            buffered += n
            processed += n
            offset += n
            if (buffered == samples.size) {
                buffered = 0
                val probability = classify(samples)?.takeIf { it in 0f..1f }
                val power = samples.sumOf { (it / 32768.0) * (it / 32768.0) } / samples.size
                advance(10.0 * log10(power.coerceAtLeast(1e-12)), probability, checkNotNull(levels))
            }
        }
        return start
    }

    private fun advance(db: Double, probability: Float?, limits: CommandSoundLevels) {
        loudestDbfs = maxOf(loudestDbfs ?: db, db)
        if (probability != null) maxSpeech = maxOf(maxSpeech ?: probability, probability)
        val sustained = minOf(db, previous, beforePrevious)
        beforePrevious = previous
        previous = db
        val strongSpeech = probability != null && probability >= .60f
        val voicedFrame = strongSpeech && db >= limits.admissionDbfs
        voicedRun = if (voicedFrame) voicedRun + 1 else 0
        if (start == null) {
            // Require at least 3 independently classified speech frames for a
            // short word. A single loud transient cannot take the fast path.
            recent.addLast(Frame(processed - samples.size, db, strongSpeech))
            if (recent.size > 15) recent.removeFirst()
            val above = recent.filter { it.db >= limits.admissionDbfs }
            val voiced = above.filter { it.speech }
            val energy = energyGate.observe(samples, samples.size, limits.admissionDbfs)
            if (energy != null) answerEnergy = true
            // Digital zeroes during headset activation are not a room estimate.
            val low = recent.map { it.db }.sorted()[(recent.size - 1) / 5].coerceAtLeast(-63.0)
            val onset = when {
                voiced.size >= 3 -> {
                    speechSupported = true
                    voiced.first()
                }
                // Preserve the full legacy duration on the energy path. An
                // additional level rise keeps a steady fan from taking a turn.
                energy != null -> above.filter { it.db >= low + 6.0 }
                    .takeIf { it.size >= 7 }?.first() ?: return
                else -> return
            }
            start = onset.start
            // Use a sustained level, so a single click cannot set the endpoint.
            peak = above.map { it.db }.sortedDescending()[2]
            ambient = low.takeIf { it <= peak - 6.0 }
        }
        // A quiet consonant or speech heard before a louder command must
        // not freeze the endpoint at the opening level for the whole turn.
        // Three consecutive frames prevent a single click moving the floor.
        peak = maxOf(peak, sustained)
        val nearRoom = db <= maxOf(ambient?.plus(3.0) ?: (peak - 9.0), peak - 15.0)
        val quiet = db < limits.endpointDbfs ||
            (nearRoom && (probability == null || probability < .35f)) ||
            (speechSupported && probability != null && probability < .20f && db <= peak - 4.0)
        // A quieter conversation can keep Silero active well after the
        // command. Require five consecutive voiced frames, then use the
        // weakest of the last three as a sustained reference. A click,
        // noise alone or a single high score cannot establish this level.
        if (voicedRun >= 5) foreground = maxOf(foreground, sustained)
        // A new syllable after a pause (e.g. Back ... twenty) gets a fresh
        // interval even if it is softer than the opening word.
        if (ordinaryQuiet >= 2_048 && voicedFrame) weakerSound = 0
        ordinaryQuiet = if (quiet) ordinaryQuiet + samples.size else 0
        weakerSound = if (db <= minOf(-44.4, foreground - 15.0)) weakerSound + samples.size else 0
    }

    fun reset() {
        samples.fill(0)
        recent.clear()
        energyGate.reset()
        buffered = 0
        processed = 0L
        levels = null
        start = null
        peak = -120.0
        previous = -120.0
        beforePrevious = -120.0
        loudestDbfs = null
        maxSpeech = null
        ambient = null
        speechSupported = false
        answerEnergy = false
        ordinaryQuiet = 0
        weakerSound = 0
        voicedRun = 0
        foreground = -120.0
    }
}
