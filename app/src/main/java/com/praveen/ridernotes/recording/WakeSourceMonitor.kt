package com.praveen.ridernotes.recording

import android.content.Context
import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.VoiceSignatureEngine
import com.praveen.ridernotes.voice.VoiceSignatureMatch
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Only the phone's idle wake PCM goes here. A new capture, route or cue
 * gets a new identity. A late decoder result stays anchored to its own frame. */
internal class WakeSourceBuffer(val stream: Any, val lag: Int) {
    // At most four seconds of decoder history plus three seconds of worker latency.
    private val left = ShortArray(112_000)
    private val right = if (lag > 0) ShortArray(left.size) else null
    var end = 0L
        private set

    fun append(first: ShortArray, other: ShortArray?, count: Int) {
        if (count !in 1..first.size || (right != null && (other == null || count > other.size))) {
            clear()
            return
        }
        for (i in 0 until count) {
            val at = (end++ % left.size).toInt()
            left[at] = first[i]
            if (right != null) right[at] = other!![i]
        }
    }

    class Part(val text: String, val first: FloatArray, val other: FloatArray?) {
        fun clear() { first.fill(0f); other?.fill(0f) }
    }

    fun parts(frameEnd: Long, timing: TimedWakeWords): List<Part> {
        val words = timing.words.take(4)
        if (words.size < 2 || timing.samples !in 1..64_000 || frameEnd !in 1L..end) return emptyList()
        val base = frameEnd - timing.samples
        if (base + words.first().from < maxOf(0L, end - left.size) ||
            words.any { it.from < 0 || it.until <= it.from || it.until > timing.samples } ||
            words.zipWithNext().any { (a, b) -> a.until > b.from }) return emptyList()
        return words.map { word ->
            fun slice(input: ShortArray) = FloatArray(word.until - word.from) { offset ->
                input[((base + word.from + offset) % input.size).toInt()] / 32768f
            }
            Part(word.text, slice(left), right?.let(::slice))
        }
    }

    fun clear() { left.fill(0); right?.fill(0); end = 0L }
}

/** Scores are exploratory within one utterance. Do not feed them into any
 * recognizer, saved profile, wake decision or command. */
internal object WakeSourceComparison {
    fun voice(score: Double?, shortestSamples: Int): String {
        if (score == null || !score.isFinite() || score !in -1.0..1.0 || shortestSamples < 4_800)
            return "Voice unclear"
        val label = when {
            score >= .70 -> "Similar voice"
            score <= .20 && shortestSamples >= 6_400 -> "Possible voice change"
            else -> "Voice unclear"
        }
        return String.format(Locale.ROOT, "%s (%.2f)", label, score)
    }

    fun describe(parts: List<WakeSourceBuffer.Part>, lag: Int,
                 embedding: ((FloatArray) -> FloatArray?)?): String {
        val vectors = mutableListOf<FloatArray?>()
        try {
            val delays = parts.map { part ->
                part.other?.let { WakeWordDirection.lag(part.first, it, lag) }
            }
            for (part in parts) vectors.add(if (part.first.size >= 4_800) embedding?.invoke(part.first) else null)
            return (1 until parts.size).joinToString("\n") { i ->
                val a = parts[i - 1]
                val b = parts[i]
                val estimates = mutableListOf<String>()
                if (lag > 0) estimates.add(WakeWordDirection.compare(listOf(delays[i - 1], delays[i])))
                if (embedding != null) {
                    val x = vectors[i - 1]
                    val y = vectors[i]
                    val score = if (x != null && y != null && x.isNotEmpty() && x.size == y.size &&
                        x.any { it != 0f } && y.any { it != 0f } && x.all { it.isFinite() } && y.all { it.isFinite() })
                        VoiceSignatureMatch.cosine(x, y) else null
                    estimates.add(voice(score, minOf(a.first.size, b.first.size)))
                }
                "${a.text} → ${b.text} · " + estimates.joinToString(" · ").ifBlank { "Source unclear" }
            }
        } finally { vectors.forEach { it?.fill(0f) } }
    }
}

/** Exists only while the live diagnostics panel is visible. Source estimates
 * have their own bounded, low-priority worker and never delay wake admission. */
internal class WakeSourceMonitor private constructor(context: Context, val session: Long) : AutoCloseable {
    data class Report(val mode: String = "Waiting for phone wake audio", val keyword: String = "",
                      val speech: String = "")
    val report = MutableStateFlow(Report())
    private val engine = VoiceSignatureEngine(context.applicationContext)
    private val executor = Executors.newSingleThreadExecutor {
        Thread(it, "RiderWordComparison").apply { priority = Thread.MIN_PRIORITY }
    }
    private var buffer: WakeSourceBuffer? = null
    private var compareVoice = false
    private val keywordPending = AtomicBoolean()
    private val speechPending = AtomicBoolean()
    @Volatile private var closed = false

    @Synchronized
    fun append(stream: Any, first: ShortArray, other: ShortArray?, count: Int, maxLag: Int, voice: Boolean) {
        if (closed) return
        val lag = if (other != null && maxLag in 1..16) maxLag else 0
        if (buffer?.stream !== stream || buffer?.lag != lag) {
            buffer?.clear()
            buffer = WakeSourceBuffer(stream, lag)
            compareVoice = voice
            val spatial = if (lag == 0) "Mono · direction unavailable" else "Two mics · direction estimated"
            val mode = spatial + if (voice) " · voice comparison on" else " · voice comparison off"
            if (mode != report.value.mode) report.value = Report(mode)
        }
        buffer?.append(first, other, count)
    }

    @Synchronized
    fun reset(stream: Any) {
        if (buffer?.stream !== stream) return
        buffer?.clear()
        buffer = null
    }

    inner class Anchor(private val origin: WakeSourceBuffer, private val end: Long) {
        fun compare(timing: TimedWakeWords?, keyword: Boolean) = submit(origin, end, timing, keyword)
    }

    @Synchronized
    fun anchor(stream: Any): Anchor? = buffer?.takeIf { !closed && it.stream === stream }?.let { Anchor(it, it.end) }

    @Synchronized
    private fun submit(origin: WakeSourceBuffer, end: Long, timing: TimedWakeWords?, keyword: Boolean) {
        if (closed || buffer !== origin) return
        val gate = if (keyword) keywordPending else speechPending
        if (!gate.compareAndSet(false, true)) return
        val parts = timing?.let { origin.parts(end, it) }.orEmpty()
        if (parts.size < 2) {
            gate.set(false)
            publish(keyword, "Source unclear · need two words with usable timing")
            return
        }
        val voice = compareVoice
        val mode = report.value.mode
        executor.execute {
            try {
                if (closed) return@execute
                val embed: ((FloatArray) -> FloatArray?)? = if (!voice) null else { samples ->
                    if (closed) null else runCatching { engine.embedding(samples) }.getOrNull()
                }
                val estimate = WakeSourceComparison.describe(parts, origin.lag, embed)
                if (mode == report.value.mode) publish(keyword, estimate)
            } catch (_: Exception) {
                publish(keyword, "Source comparison unavailable")
            } finally {
                parts.forEach { it.clear() }
                gate.set(false)
            }
        }
    }

    @Synchronized
    private fun publish(keyword: Boolean, text: String) {
        if (closed) return
        val previous = report.value
        report.value = if (keyword) previous.copy(keyword = text) else previous.copy(speech = text)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        if (active === this) active = null
        buffer?.clear()
        buffer = null
        report.value = Report()
        executor.execute { runCatching { engine.close() } }
        executor.shutdown()
    }

    companion object {
        @Volatile var active: WakeSourceMonitor? = null
            private set
        fun open(context: Context, session: Long): WakeSourceMonitor {
            active?.close()
            return WakeSourceMonitor(context, session).also { active = it }
        }
    }
}
