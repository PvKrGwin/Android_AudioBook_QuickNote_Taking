package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.RecentVoiceSamples

/** Reader-owned bounded speech endpoint for the optional second wake path.
 * No amplitude is treated as identity or distance. Continuous conversation
 * is rejected instead of being chopped into successive candidates. */
internal class PersonalWakeSpeechCandidate {
    private val history = RecentVoiceSamples(16_000 * 4)
    private var start = -1L
    private var sawSpeech = false
    private var quiet = 0
    private var oversize = false
    private var lastAttemptAt = Long.MIN_VALUE
    var detail = "Waiting for likely speech"
        private set

    fun accept(pcm: ShortArray, count: Int, activity: RecordingSpeechActivity, nowMs: Long): FloatArray? {
        if (count <= 0 || count > pcm.size) return null
        if (activity == RecordingSpeechActivity.UNAVAILABLE) {
            reset()
            detail = "Speech candidate detector unavailable · native wake remains active"
            return null
        }
        val wave = FloatArray(count) { pcm[it] / 32768f }
        history.append(wave)
        wave.fill(0f)
        if (activity == RecordingSpeechActivity.SPEECH || activity == RecordingSpeechActivity.POSSIBLE_SPEECH) {
            if (start < 0 && !oversize) start = (history.sampleCount - count - 3200L).coerceAtLeast(0)
            if (activity == RecordingSpeechActivity.SPEECH) sawSpeech = true
            quiet = 0
            if (start >= 0 && history.sampleCount - start > 48_000) {
                oversize = true
                start = -1L
                sawSpeech = false
            }
            detail = if (oversize) "Long speech ignored · waiting for a quiet break"
                else "Likely speech · collecting bounded candidate"
            return null
        }
        quiet += count
        if (quiet < 3_200) return null
        if (oversize || start < 0 || !sawSpeech) {
            start = -1L
            sawSpeech = false
            oversize = false
            quiet = 3_200
            detail = "Waiting for likely speech"
            return null
        }
        val from = start
        start = -1L
        sawSpeech = false
        if (lastAttemptAt != Long.MIN_VALUE && nowMs - lastAttemptAt < 3_000L) {
            detail = "Speech candidate skipped · bounded second-stage cooldown"
            return null
        }
        val length = history.sampleCount - from
        if (length !in 3_200L..60_000L) {
            detail = "Speech candidate rejected · invalid duration"
            return null
        }
        lastAttemptAt = nowMs
        detail = "Speech endpoint · stage 2 requested"
        return history.since(from)
    }

    fun reset() {
        history.clear()
        start = -1L
        sawSpeech = false
        quiet = 0
        oversize = false
        detail = "Waiting for likely speech"
        // Keep the inference rate limit across route and wake resets.
    }
}
