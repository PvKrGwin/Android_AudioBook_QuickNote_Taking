package com.praveen.ridernotes.voice

import kotlin.math.roundToLong

/** Approximate [from, until) in the last four seconds of the same 16 kHz stream. */
internal data class WakeWord(val text: String, val from: Int, val until: Int)

/** Offsets measured from the beginning of the last [samples] real samples.
 * The reference is the input frame, never the later asynchronous callback. */
internal data class TimedWakeWords(val words: List<WakeWord>, val samples: Int) {
    companion object {
        fun read(tokens: Array<String>, timestamps: FloatArray, samples: Long): TimedWakeWords =
            TimedWakeWords(WakeWordTiming.words(tokens, timestamps, samples), minOf(64_000L, samples).toInt())
    }
}

/** Decoder times mark token emissions. Use them only for diagnostic comparisons. */
internal object WakeWordTiming {
    private const val RATE = 16_000
    private const val MARGIN = RATE / 5
    private const val HISTORY = 4L * RATE

    private class Pieces(val first: Int, var last: Int = first, val text: StringBuilder = StringBuilder())

    fun words(tokens: Array<String>, timestamps: FloatArray, samples: Long): List<WakeWord> {
        if (samples <= 0L || tokens.isEmpty() || tokens.size != timestamps.size) return emptyList()
        val origin = (samples - HISTORY).coerceAtLeast(0L)
        val length = (samples - origin).toInt()
        val groups = mutableListOf<Pieces>()
        for (i in tokens.indices) {
            val seconds = timestamps[i]
            if (!seconds.isFinite() || seconds < 0f) return emptyList()
            val absolute = (seconds * RATE.toDouble()).roundToLong()
            if (absolute < origin || absolute >= samples) return emptyList()
            val at = (absolute - origin).toInt()
            val token = tokens[i]
            if (token.isEmpty()) return emptyList()
            val starts = token.first() == '\u2581' || token.first() == ' '
            val previous = groups.lastOrNull()
            // Widely separated emissions can belong to unrelated speakers or
            // to separate utterances in the same decoder window.
            if (previous != null && at - previous.last !in 1..RATE) return emptyList()
            if (starts) {
                if (previous != null && previous.text.isEmpty()) return emptyList()
                groups.add(Pieces(at))
            } else if (previous == null || at - previous.last > 3 * MARGIN) {
                // A truncated first word or a long gap within one spelling.
                return emptyList()
            }
            val group = groups.last()
            // Some valid BPE encodings begin with a standalone word marker.
            val piece = if (starts) token.drop(1) else token
            if (piece.any { !it.isLetterOrDigit() && it != '\'' && it != '’' && it != '-' }) return emptyList()
            group.text.append(piece)
            group.last = at
        }
        // A clock reset inside a live decoder must not point at older speech.
        if (length - groups.last().last > RATE) return emptyList()
        if (origin > 0L && groups.first().first < MARGIN) return emptyList()
        return groups.mapIndexed { i, group ->
            if (group.text.none { it.isLetterOrDigit() }) return emptyList()
            // Split close neighbours halfway between the adjacent pieces.
            // Keep long inter-word gaps out of both measurements.
            val left = groups.getOrNull(i - 1)?.let { (it.last + group.first) / 2 } ?: 0
            val right = groups.getOrNull(i + 1)?.let { (group.last + it.first) / 2 } ?: length
            val from = maxOf(left, group.first - MARGIN)
            val until = minOf(right, group.last + MARGIN)
            if (until <= group.last || from > group.first) return emptyList()
            WakeWord(group.text.toString(), from, until)
        }
    }
}
