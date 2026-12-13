package com.praveen.ridernotes.recording

/** POSSIBLE_SPEECH briefly protects an onset without refreshing the inactivity clock. */
internal enum class RecordingSpeechActivity { SPEECH, POSSIBLE_SPEECH, NO_SPEECH, UNAVAILABLE }

/**
 * Filters neural speech probabilities, never microphone loudness. Eight successive
 * 32 ms frames establish speech; separate thresholds and a short release interval
 * avoid flickering across syllables. An isolated high-probability frame is insufficient.
 */
internal class RecordingSpeechConfidence {
    private var active = false
    private var onsetSamples = 0
    private var releaseSamples = 0

    fun accept(probability: Float, samples: Int): RecordingSpeechActivity {
        if (!probability.isFinite() || probability !in 0f..1f || samples <= 0) {
            reset()
            return RecordingSpeechActivity.UNAVAILABLE
        }
        if (!active) {
            onsetSamples = if (probability >= START_THRESHOLD) onsetSamples + samples else 0
            if (onsetSamples >= MIN_SPEECH_SAMPLES) {
                active = true
                releaseSamples = 0
            }
        } else {
            releaseSamples = if (probability < END_THRESHOLD) releaseSamples + samples else 0
            if (releaseSamples >= RELEASE_SAMPLES) reset()
        }
        return when {
            active -> RecordingSpeechActivity.SPEECH
            onsetSamples > 0 -> RecordingSpeechActivity.POSSIBLE_SPEECH
            else -> RecordingSpeechActivity.NO_SPEECH
        }
    }

    fun reset() {
        active = false
        onsetSamples = 0
        releaseSamples = 0
    }

    private companion object {
        const val START_THRESHOLD = 0.60f
        const val END_THRESHOLD = 0.35f
        const val MIN_SPEECH_SAMPLES = 4_096 // 256 ms at 16 kHz.
        const val RELEASE_SAMPLES = 5_120 // 320 ms at 16 kHz.
    }
}
