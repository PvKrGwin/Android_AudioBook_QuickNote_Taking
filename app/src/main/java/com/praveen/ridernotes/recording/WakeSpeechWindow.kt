package com.praveen.ridernotes.recording

/** Short syllables are useful *scheduling* evidence. Never grant a wake with
 * this alone. Recording's much longer silence detector is independent. */
internal class WakeSpeechWindow {
    private var votes = 0
    private var release = 0
    var activity = RecordingSpeechActivity.NO_SPEECH
        private set

    fun observe(probability: Float) {
        if (probability !in 0f..1f) {
            reset()
            return
        }
        // A dropped 32 ms frame between syllables must not erase the onset.
        votes = ((votes shl 1) and 31) or (if (probability >= .55f) 1 else 0)
        if (votes.countOneBits() >= 3 || (release > 0 && probability >= .35f)) release = 5
        else if (release > 0) release--
        activity = when {
            release > 0 -> RecordingSpeechActivity.SPEECH
            votes != 0 -> RecordingSpeechActivity.POSSIBLE_SPEECH
            else -> RecordingSpeechActivity.NO_SPEECH
        }
    }

    fun classify(detector: HandsFreeSpeechActivityDetector, pcm: ShortArray, count: Int): RecordingSpeechActivity {
        var heard = false
        val result = detector.accept(pcm, count) {
            observe(it)
            if (activity == RecordingSpeechActivity.SPEECH) heard = true
        }
        if (result == RecordingSpeechActivity.UNAVAILABLE) {
            reset()
            return result
        }
        return if (heard) RecordingSpeechActivity.SPEECH else activity
    }

    fun reset() {
        votes = 0
        release = 0
        activity = RecordingSpeechActivity.NO_SPEECH
    }
}
