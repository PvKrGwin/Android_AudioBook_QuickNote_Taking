package com.praveen.ridernotes.recording

/** Short, time-aligned PCM from one AudioRecord only. Reader thread owns the rings. */
internal class WakeEnhancementWindow {
    class Clip(val primary: FloatArray, val other: FloatArray?, val maxLag: Int, val endpoint: Boolean,
               val preferOther: Boolean = false, val early: Boolean = false,
               val expectedGroup: String? = null) {
        fun clear() {
            primary.fill(0f)
            other?.fill(0f)
        }
    }

    private val left = ShortArray(CAPACITY)
    private val right = ShortArray(CAPACITY)
    private var written = 0L
    private var lag = 0
    private var start = -1L
    private var lastSpeech = -1L
    private var lastPrimarySpeech = -1L
    private var lastScanEnd = 0L
    private var quiet = 0
    private var rolling = false
    private var lastAttempt: Long? = null
    private var lastEarlyEnd = 0L
    private var speakerCheckAt = -1L

    fun accept(primary: ShortArray, other: ShortArray?, count: Int, maxLag: Int,
               primaryActivity: RecordingSpeechActivity, now: Long, otherActivity: RecordingSpeechActivity? = null,
               earlyChecks: Boolean = false, enrolledHit: String? = null,
               speakerPlaying: Boolean = false, foregroundOnset: Boolean = false): Clip? {
        val activity = merge(primaryActivity, if (other == null) null else otherActivity)
        if (count !in 1..primary.size || (other != null && count > other.size) ||
            activity == RecordingSpeechActivity.UNAVAILABLE) {
            reset()
            return null
        }
        val bound = if (other != null) maxLag.coerceIn(0, 16) else 0
        if (bound != lag) reset()
        lag = bound
        val before = written
        for (i in 0 until count) {
            val index = (written++ % CAPACITY).toInt()
            left[index] = primary[i]
            if (bound > 0) right[index] = other!![i]
        }
        // A book may keep VAD continuously active. Align a single acoustic
        // recheck with the voice rise instead of waiting for three seconds
        // of dialogue. A rolling clip never authorizes a text-only wake.
        if (!speakerPlaying) speakerCheckAt = -1L
        else if (foregroundOnset && speakerCheckAt < 0L) speakerCheckAt = written + SPEAKER_LOOKAHEAD
        // Freeze at the detector's frame, even if the room never goes quiet.
        // A failed native voice check may retry just that name on this snapshot.
        // KWS itself is sufficient to schedule it if the speech gate missed onset.
        if (earlyChecks && enrolledHit != null && written >= PAD) {
            lastEarlyEnd = written
            return snapshot(maxOf(0L, written - EARLY_LENGTH), endpoint = false,
                early = true, expectedGroup = enrolledHit)
        }
        if (activity == RecordingSpeechActivity.NO_SPEECH) {
            if (start < 0) return null
            quiet += count
            if (quiet < PAD) return null
        } else {
            if (start < 0) start = (before - PAD).coerceAtLeast(0)
            if (primaryActivity == RecordingSpeechActivity.SPEECH) lastPrimarySpeech = written
            if (activity == RecordingSpeechActivity.SPEECH) lastSpeech = written
            quiet = 0
            if (speakerCheckAt >= 0L && written >= speakerCheckAt) {
                speakerCheckAt = -1L
                return snapshot(maxOf(0L, written - EARLY_LENGTH), endpoint = false)
            }
            val rollingDue = written - start >= CAPACITY &&
                (lastAttempt?.let { now - it >= INTERVAL_MS } ?: true)
            if (!rollingDue) {
                // This does not consume an endpoint or its rate limit. At most
                // one short keyword-only trial per hop of *new* speech audio.
                if (!earlyChecks || written - start < FIRST_CHECK || lastSpeech <= lastEarlyEnd ||
                    written - lastEarlyEnd < EARLY_HOP) return null
                lastEarlyEnd = written
                return snapshot(maxOf(start, written - EARLY_LENGTH), endpoint = false, early = true)
            }
        }

        // Continuous competing speech may never give us an endpoint. In that
        // case scan overlapping 3 s windows with the acoustic grammar only.
        val ended = quiet >= PAD
        val from = maxOf(start, written - CAPACITY)
        val isShort = ended && !rolling && written - start <= CAPACITY
        // A wake can start immediately after the last rolling scan. Allow
        // one short tail retry only if that scan missed >= 400 ms of speech span.
        val tail = ended && rolling && lastScanEnd > 0 && lastSpeech - lastScanEnd >= 6_400
        val usable = lastSpeech > from && written - from >= PAD &&
            (tail || lastAttempt?.let { now - it >= INTERVAL_MS } ?: true)
        val result = if (usable) snapshot(from, isShort) else null
        if (ended) {
            speakerCheckAt = -1L
            start = -1L
            lastSpeech = -1L
            lastPrimarySpeech = -1L
            lastScanEnd = 0L
            quiet = 0
            rolling = false
        } else {
            rolling = true
        }
        if (!usable) return null
        lastAttempt = now
        lastEarlyEnd = written
        if (!ended) lastScanEnd = written
        return result
    }

    private fun snapshot(from: Long, endpoint: Boolean, early: Boolean = false, expectedGroup: String? = null): Clip {
        fun copy(buffer: ShortArray) = FloatArray((written - from).toInt()) {
            buffer[((from + it) % CAPACITY).toInt()] / 32768f
        }
        return Clip(copy(left), if (lag > 0) copy(right) else null, lag, endpoint,
            preferOther = lag > 0 && lastPrimarySpeech <= from, early = early, expectedGroup = expectedGroup)
    }

    fun reset() {
        left.fill(0)
        right.fill(0)
        written = 0L
        lag = 0
        start = -1L
        lastSpeech = -1L
        lastPrimarySpeech = -1L
        lastScanEnd = 0L
        lastEarlyEnd = 0L
        speakerCheckAt = -1L
        quiet = 0
        rolling = false
        // Keep the minimum interval across route changes.
    }

    companion object {
        fun merge(a: RecordingSpeechActivity, b: RecordingSpeechActivity?): RecordingSpeechActivity {
            if (b == null || b == RecordingSpeechActivity.UNAVAILABLE) return a
            if (a == RecordingSpeechActivity.UNAVAILABLE) return b
            return when {
                a == RecordingSpeechActivity.SPEECH || b == RecordingSpeechActivity.SPEECH ->
                    RecordingSpeechActivity.SPEECH
                a == RecordingSpeechActivity.POSSIBLE_SPEECH || b == RecordingSpeechActivity.POSSIBLE_SPEECH ->
                    RecordingSpeechActivity.POSSIBLE_SPEECH
                else -> RecordingSpeechActivity.NO_SPEECH
            }
        }

        private const val PAD = 3_200 // 200 ms before speech and after the last voiced frame
        private const val CAPACITY = 48_000
        private const val FIRST_CHECK = 14_080 // 880 ms including pre-roll
        private const val EARLY_LENGTH = 23_680 // 1.48 s with a fresh keyword stream
        private const val SPEAKER_LOOKAHEAD = 16_000 // 1 s after onset, retaining 480 ms of pre-roll
        private const val EARLY_HOP = 11_520 // 720 ms
        private const val INTERVAL_MS = 2_000L
    }
}
