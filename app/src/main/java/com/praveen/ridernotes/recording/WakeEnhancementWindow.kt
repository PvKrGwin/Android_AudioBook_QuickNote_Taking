package com.praveen.ridernotes.recording

/** Short, time-aligned PCM from one AudioRecord only. Reader thread owns the rings. */
internal class WakeEnhancementWindow {
    class Clip(val primary: FloatArray, val other: FloatArray?, val maxLag: Int, val endpoint: Boolean,
               val preferOther: Boolean = false) {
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

    fun accept(primary: ShortArray, other: ShortArray?, count: Int, maxLag: Int,
               primaryActivity: RecordingSpeechActivity, now: Long, otherActivity: RecordingSpeechActivity? = null): Clip? {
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
        if (activity == RecordingSpeechActivity.NO_SPEECH) {
            if (start < 0) return null
            quiet += count
            if (quiet < PAD) return null
        } else {
            if (start < 0) start = (before - PAD).coerceAtLeast(0)
            if (primaryActivity == RecordingSpeechActivity.SPEECH) lastPrimarySpeech = written
            if (activity == RecordingSpeechActivity.SPEECH) lastSpeech = written
            quiet = 0
            if (written - start < CAPACITY) return null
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
        val preferOther = lag > 0 && lastPrimarySpeech <= from
        if (ended) {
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
        if (!ended) lastScanEnd = written
        fun copy(buffer: ShortArray) = FloatArray((written - from).toInt()) {
            buffer[((from + it) % CAPACITY).toInt()] / 32768f
        }
        return Clip(copy(left), if (lag > 0) copy(right) else null, lag, isShort, preferOther)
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
        private const val INTERVAL_MS = 2_000L
    }
}
