package com.praveen.ridernotes.recording

/** Reader-owned hint for a brief volume dip. Speech alone can be the audiobook.
 * The existing wake detectors still decide whether to accept a phrase. */
internal class SpeakerWakeGate {
    private val history = LongArray(96)
    private val sorted = LongArray(history.size)
    private var next = 0
    private var filled = 0
    private var samplesInFrame = 0
    private var energy = 0L
    private var speech = 0
    private var possible = 0
    private var strongRise = 0
    private var speechRise = 0
    private var maskedRise = 0
    private var soundRise = 0
    private var soundGap = 0
    private var soundBaseline = 0L
    private var releaseLevel = 0L
    private var breakFrames = 0
    private var lastRead = -1L
    private var triggeredAt = -1L

    fun reset() {
        next = 0
        filled = 0
        clearFrame()
        strongRise = 0
        speechRise = 0
        maskedRise = 0
        soundRise = 0
        soundGap = 0
        soundBaseline = 0L
        releaseLevel = 0L
        breakFrames = 0
        lastRead = -1L
        // A brief loss of playback evidence must not buy another dip.
    }

    fun observe(samples: ShortArray, count: Int, activity: RecordingSpeechActivity, nowMs: Long): Boolean {
        if (count !in 1..samples.size || nowMs < 0L) {
            reset()
            return false
        }
        if (lastRead >= 0L && (nowMs < lastRead || nowMs - lastRead > 250L)) reset()
        lastRead = nowMs
        // Ignore the lower volume itself. It cannot provide a break or train a quieter baseline.
        if (triggeredAt >= 0L && nowMs - triggeredAt < HOLD_MS) return false
        var index = 0
        while (index < count) {
            val n = minOf(FRAME - samplesInFrame, count - index)
            if (activity == RecordingSpeechActivity.SPEECH) speech += n
            if (activity == RecordingSpeechActivity.POSSIBLE_SPEECH) possible += n
            val end = index + n
            while (index < end) {
                val value = samples[index++].toLong()
                energy += value * value
            }
            samplesInFrame += n
            if (samplesInFrame == FRAME) {
                val trigger = finishFrame(nowMs)
                clearFrame()
                if (trigger) return true
            }
        }
        return false
    }

    private fun finishFrame(nowMs: Long): Boolean {
        if (releaseLevel > 0L) {
            // The book may still be talking. A return to its old level also ends the foreground turn.
            if (energy > releaseLevel) {
                // Do not train the next baseline on the still-loud foreground voice.
                next = 0
                filled = 0
                breakFrames = 0
                return false
            }
            if (++breakFrames >= 10) releaseLevel = 0L
        }
        if (filled >= EARLY_BACKGROUND_FRAMES && releaseLevel == 0L &&
            (triggeredAt < 0L || nowMs - triggeredAt >= COOLDOWN_MS)) {
            // Only a strong speech onset over an audible background can use
            // the shorter initial history. Retain up to three seconds thereafter.
            history.copyInto(sorted, endIndex = filled)
            sorted.sort(0, filled)
            val background = sorted[(filled - 1) * 3 / 4]
            val ready = filled >= MIN_BACKGROUND_FRAMES
            // Count a strong onset while VAD settles. A smaller rise needs
            // full speech on both frames, even if the first frame was loud.
            val audible = energy >= MIN_ENERGY
            strongRise = if ((ready || background >= SOUND_MIN_ENERGY) &&
                audible && speech + possible >= FRAME / 2 &&
                energy >= background * POWER_9_DB) strongRise + 1 else 0
            speechRise = if (ready && audible && speech >= FRAME / 2 &&
                energy >= background * POWER_6_DB) speechRise + 1 else 0
            // A voice mixed into loud playback can look like noise to the speech
            // model. Freeze the upper quartile during a candidate so the
            // voice cannot become its own reference level.
            if (soundRise == 0) soundBaseline = background
            // When speech detection is unavailable or masked, a sustained 6 dB
            // rise can act sooner. Never bridge gaps, borrow a speech vote or
            // take this shortcut when playback is coming out of silence.
            maskedRise = if (ready && audible && speech + possible == 0 &&
                soundBaseline >= SOUND_MIN_ENERGY && energy >= soundBaseline * POWER_6_DB
            ) maskedRise + 1 else 0
            if (ready && energy >= SOUND_MIN_ENERGY && energy >= soundBaseline * POWER_3_DB) {
                soundRise++
            } else if (soundRise > 0 && ++soundGap > 2) {
                soundRise = 0
                soundGap = 0
            }
            if (strongRise >= 2 || speechRise >= 2 || maskedRise >= MASKED_FRAMES || soundRise >= SOUND_FRAMES) {
                triggeredAt = nowMs
                reset()
                releaseLevel = maxOf(MIN_ENERGY, 2L * background)
                return true
            }
        }
        history[next] = energy
        next = (next + 1) % history.size
        if (filled < history.size) filled++
        return false
    }

    private fun clearFrame() {
        energy = 0L
        samplesInFrame = 0
        speech = 0
        possible = 0
    }

    private companion object {
        const val EARLY_BACKGROUND_FRAMES = 12 // 384 ms for strong speech only
        const val MIN_BACKGROUND_FRAMES = 24
        const val FRAME = 512 // 32 ms at 16 kHz
        const val MIN_ENERGY = 130L * 130L * FRAME // about −48 dBFS
        const val SOUND_MIN_ENERGY = 82L * 82L * FRAME // about −52 dBFS
        const val POWER_3_DB = 1.995262315
        const val MASKED_FRAMES = 4 // 128 ms without a speech hint
        const val SOUND_FRAMES = 6 // 192 ms, independent of speech classification
        const val POWER_9_DB = 7.943282347 // 10^(9/10)
        const val POWER_6_DB = 3.981071706 // 10^(6/10)
        const val HOLD_MS = SpeakerWakeVolume.WINDOW_MS
        const val COOLDOWN_MS = HOLD_MS + 2_000L
    }
}
