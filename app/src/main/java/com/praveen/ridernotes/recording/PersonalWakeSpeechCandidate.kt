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
    private val nativeGroups = mutableSetOf<String>()
    private var speakerRejected = false
    private var completedGroup: String? = null
    /** Applies only to the clip just returned by accept, until the next frame or reset. */
    val endpointWakeGroup: String? get() = completedGroup
    var detail = "Waiting for likely speech"
        private set

    fun accept(pcm: ShortArray, count: Int, activity: RecordingSpeechActivity, nowMs: Long,
               nativeWakeGroup: String? = null, rejectedSpeaker: Boolean = false): FloatArray? {
        completedGroup = null
        if (count !in 1..pcm.size) {
            reset()
            return null
        }
        if (activity == RecordingSpeechActivity.UNAVAILABLE) {
            reset()
            detail = "Speech candidate detector unavailable · native wake remains active"
            return null
        }
        val wave = FloatArray(count) { pcm[it] / 32768f }
        history.append(wave)
        wave.fill(0f)
        val speaking = activity == RecordingSpeechActivity.SPEECH || activity == RecordingSpeechActivity.POSSIBLE_SPEECH
        if (speaking && start < 0 && !oversize) {
            nativeGroups.clear()
            start = (history.sampleCount - count - 3200L).coerceAtLeast(0)
        }
        // The spotter may finish in the trailing quiet, including the endpoint
        // frame. A result outside this utterance cannot label the next clip.
        if (start >= 0 && !nativeWakeGroup.isNullOrBlank()) nativeGroups.add(nativeWakeGroup)
        if (start >= 0 && rejectedSpeaker) speakerRejected = true
        if (speaking) {
            if (activity == RecordingSpeechActivity.SPEECH) sawSpeech = true
            quiet = 0
            if (start >= 0 && history.sampleCount - start > 48_000) {
                oversize = true
                clearCandidate()
            }
            detail = if (oversize) "Long speech ignored · waiting for a quiet break"
                else "Likely speech · collecting bounded candidate"
            return null
        }
        quiet += count
        if (quiet < 3_200) return null
        if (oversize || start < 0 || !sawSpeech) {
            clearCandidate()
            oversize = false
            quiet = 3_200
            detail = "Waiting for likely speech"
            return null
        }
        val from = start
        val group = nativeGroups.singleOrNull()
        val ambiguous = nativeGroups.size > 1
        val mismatch = speakerRejected
        clearCandidate()
        if (mismatch) {
            detail = "Different voice · skipping full-utterance retry"
            return null
        }
        if (ambiguous) {
            detail = "Speech candidate rejected · conflicting native wake phrases"
            return null
        }
        // Only a native match qualifies for the faster speaker-only retry.
        val interval = if (group == null) 3_000L else 1_000L
        if (lastAttemptAt != Long.MIN_VALUE && nowMs - lastAttemptAt < interval) {
            detail = "Speech candidate skipped · bounded second-stage cooldown"
            return null
        }
        val length = history.sampleCount - from
        if (length !in 3_200L..60_000L) {
            detail = "Speech candidate rejected · invalid duration"
            return null
        }
        lastAttemptAt = nowMs
        completedGroup = group
        detail = if (group == null) "Speech endpoint · stage 2 requested"
            else "Speech endpoint · checking complete native wake audio"
        return history.since(from)
    }

    private fun clearCandidate() {
        speakerRejected = false
        start = -1L
        sawSpeech = false
        nativeGroups.clear()
    }

    fun reset() {
        history.clear()
        clearCandidate()
        completedGroup = null
        quiet = 0
        oversize = false
        detail = "Waiting for likely speech"
        // Keep the inference rate limit across route and wake resets.
    }
}
