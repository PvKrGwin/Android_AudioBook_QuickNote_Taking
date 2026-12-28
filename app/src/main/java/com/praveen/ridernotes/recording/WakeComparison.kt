package com.praveen.ridernotes.recording

import android.content.Context
import android.os.SystemClock
import com.praveen.ridernotes.voice.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Independent model state. This low-priority worker has no session lease,
 * wake callback, playback handle or command grammar. */
private class AndroidComparisonModels(
    private val context: Context, private val options: WakeListeningPreferences.Options
) : ComparisonModels, AutoCloseable {
    private val kws = lazy { ChitChatWakePcm(context, .15f) }
    private val vad = lazy { HandsFreeSpeechActivityDetector(context) }
    private val verifier = lazy { VoiceSignatureVerifier(context, options.personalVoiceThreshold) }
    var route: VoiceSignatureRoute? = null

    override fun keyword(pcm: FloatArray): WakeSpan? {
        val detector = kws.value
        detector.reset()
        val block = ShortArray(640)
        // Process 40 ms at a time. Preserve the same 300 ms of silence as the
        // Android endpoint check. Each pass has a fresh sample origin.
        try {
            for (offset in 0 until pcm.size + 4_800 step block.size) {
                val count = minOf(block.size, pcm.size + 4_800 - offset)
                val real = (pcm.size - offset).coerceIn(0, count)
                for (i in 0 until real) block[i] =
                    (pcm[offset + i] * 32768f).toInt().coerceIn(-32768, 32767).toShort()
                block.fill(0, real, count)
                if (detector.accept(block, count, real)) return detector.lastTokenSpan
            }
            return null
        } finally { block.fill(0) }
    }

    override fun speech(pcm: FloatArray): ShadowSpeech? {
        val detector = vad.value
        val samples = ShortArray(pcm.size) { (pcm[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort() }
        var votes = 0
        var peak = 0f
        var active = false
        try {
            detector.accept(samples, 0, eligible = false)
            val state = detector.accept(samples, samples.size) {
                peak = maxOf(peak, it)
                votes = ((votes shl 1) and 31) or if (it >= .55f) 1 else 0
                if (votes.countOneBits() >= 3) active = true
            }
            if (state == RecordingSpeechActivity.UNAVAILABLE) return null
            return ShadowSpeech(peak, active)
        } finally { samples.fill(0) }
    }

    override fun templates(): Map<VoiceWakeAddress, List<WakeTrajectory>> {
        if (!options.personalVoiceEnabled) return emptyMap()
        val profile = verifier.value.profile(route) ?: return emptyMap()
        return buildMap {
            for (name in VoiceWakeAddress.entries) {
                val rows = profile.savedWakeTrajectories(VoiceSignatureCatalog.normalize(name.displayName))
                if (rows.isNotEmpty()) put(name, rows)
            }
        }
    }

    override fun speaker(address: VoiceWakeAddress, pcm: FloatArray): ShadowSpeaker {
        if (!options.personalVoiceEnabled) return ShadowSpeaker(true, "Personal voice off")
        val current = route ?: return ShadowSpeaker(false, "Unknown microphone")
        val v = verifier.value
        val profile = v.profile(current) ?: return ShadowSpeaker(false, "Unreadable profile")
        val ids = VoiceSignatureLearnedCommands.savedWakeIds(profile, address.wakeKeyword)
        if (ids.isEmpty()) return ShadowSpeaker(!options.requiresEnrolledWake, "No enrolled phrase on this mic")
        val evidence = v.evidence(current, pcm)
        val detail = v.verifyWake(evidence, address.wakeKeyword, address.displayName, ids, pcm,
            requireSpectrum = false, allowQuietRetry = false)
        evidence.embedding?.fill(0f)
        return ShadowSpeaker(evidence.decisionAccepted, detail)
    }

    override fun close() {
        if (kws.isInitialized()) runCatching { kws.value.close() }
        if (vad.isInitialized()) runCatching { vad.value.close() }
        if (verifier.isInitialized()) runCatching { verifier.value.close() }
    }
}

/** Reader-owned sliding window, cleared on every microphone/turn boundary. */
internal class ComparisonBuffer {
    private val left = ShortArray(WakeComparisonCore.LENGTH)
    private val right = ShortArray(left.size)
    private var next = 0
    private var remaining = left.size
    private var route: VoiceSignatureRoute? = null
    private var historyLag = 0
    private var last = -1L
    var samples = 0L
        private set

    fun reset() {
        left.fill(0)
        right.fill(0)
        route = null
        samples = 0
        next = 0
        remaining = left.size
        last = -1L
    }

    fun add(a: ShortArray, b: ShortArray?, count: Int, lag: Int, input: VoiceSignatureRoute?, now: Long): Boolean {
        if (input == null || count !in 1..minOf(a.size, WakeComparisonCore.STEP) ||
            (b != null && count > b.size)) {
            reset()
            return false
        }
        val bound = if (b == null) 0 else lag.coerceIn(0, 16)
        if (route != input || bound != historyLag || last >= 0 && (now < last || now - last > 320L + count / 16)) reset()
        route = input
        historyLag = bound
        last = now
        for (i in 0 until count) {
            left[next] = a[i]
            if (bound > 0) right[next] = b!![i]
            if (++next == left.size) next = 0
        }
        samples += count
        remaining -= count
        if (remaining > 0) return false
        remaining += WakeComparisonCore.STEP
        return true
    }

    fun snapshot(): WakeEnhancementWindow.Clip {
        require(samples >= left.size)
        fun copy(src: ShortArray) = FloatArray(src.size) { src[(next + it) % src.size] / 32768f }
        return WakeEnhancementWindow.Clip(copy(left), if (historyLag > 0) copy(right) else null,
            historyLag, endpoint = false)
    }
}

internal class WakeComparison(context: Context, private val options: WakeListeningPreferences.Options) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "RiderWakeComparison").apply { priority = Thread.MIN_PRIORITY }
    }
    private val models = AndroidComparisonModels(context.applicationContext, options)
    private val buffer = ComparisonBuffer()
    private val busy = AtomicBoolean()
    private val closed = AtomicBoolean()
    private val generation = AtomicLong()
    private val events = AtomicInteger()
    private val dropped = AtomicInteger()
    private var processed = 0
    private var matches = 0
    @Volatile var diagnostic = "M17.4 comparison only · waiting for audio"
        private set

    fun reset() {
        generation.incrementAndGet()
        buffer.reset()
    }

    /** At most one idle trial, no pending stream backlog. A delayed result can
     * only update a diagnostic. Never reuse that result for another event. */
    fun observe(a: ShortArray, b: ShortArray?, count: Int, lag: Int, route: VoiceSignatureRoute?) {
        if (closed.get() || !buffer.add(a, b, count, lag, route, SystemClock.elapsedRealtime())) return
        if (events.get() != 0 || !busy.compareAndSet(false, true)) { dropped.incrementAndGet(); return }
        val epoch = generation.get()
        val clip = buffer.snapshot()
        val end = buffer.samples
        executor.execute {
            try {
                if (closed.get() || generation.get() != epoch) return@execute
                models.route = route
                val beams = clip.other?.let { WakeBeamformer.beams(clip.primary, it, clip.maxLag) }.orEmpty()
                var result: WakeComparisonCore.Result? = null
                var source = "mono"
                try {
                    // Evaluate each direction separately. Never combine keyword and
                    // speaker evidence from two different sound sources.
                    for (i in -1 until beams.size) {
                        if (closed.get() || generation.get() != epoch) return@execute
                        val pcm = if (i < 0) clip.primary else beams[i].samples
                        val trial = WakeComparisonCore.trial(pcm, models, options.beamforming)
                        if (result == null || result.rank < trial.rank) {
                            result = trial
                            source = if (i < 0) "mic" else "beam ${i + 1}"
                        }
                        if (trial.confirmed) break
                    }
                } finally { beams.forEach { it.samples.fill(0f) } }
                val best = result ?: return@execute
                if (generation.get() == epoch && !closed.get()) {
                    processed++
                    if (best.confirmed) matches++
                    val label = best.span?.let {
                        val origin = end - clip.primary.size
                        " · ${it.name.displayName} ${(origin + it.start) / 16}–${(origin + it.end) / 16} ms"
                    }.orEmpty()
                    diagnostic = "M17.4 comparison only · $source$label · ${best.status.replace('_', ' ')}" +
                        " · $matches/$processed windows confirmed · ${dropped.get()} skipped"
                }
            } catch (_: Exception) {
                diagnostic = "M17.4 comparison unavailable · regular detector active"
            } finally { clip.clear(); busy.set(false) }
        }
    }

    /** Freeze exactly the audio associated with a detected wake or FN tap.
     * Results are relative to that clip. Drop excess work rather than blocking capture. */
    @Synchronized fun event(pcm: ShortArray, route: String): Future<JSONObject>? {
        if (closed.get() || events.get() >= 2 || pcm.size !in 3_200..80_000) return null
        val copy = pcm.copyOf()
        events.incrementAndGet()
        return executor.submit<JSONObject> {
            try {
                val now = SystemClock.elapsedRealtime()
                models.route = VoiceSignatureRoute.entries.firstOrNull { it.name == route }
                WakeComparisonReview.analyze(copy, models, options.beamforming).apply {
                    put("elapsedMs", SystemClock.elapsedRealtime() - now)
                    put("input", models.route?.name ?: "unknown")
                    put("trajectoryPhrases", models.templates().size)
                }
            } finally { copy.fill(0); events.decrementAndGet() }
        }
    }

    @Synchronized override fun close() {
        if (!closed.compareAndSet(false, true)) return
        reset()
        executor.execute { models.close() }
        executor.shutdown()
    }
}

/** Re-evaluate the exact clip even when the real-time shadow worker was busy. */
internal object WakeComparisonReview {
    fun analyze(pcm: ShortArray, models: ComparisonModels, filter: Boolean): JSONObject {
        val rows = JSONArray()
        var winner: WakeComparisonCore.Result? = null
        var at = 0
        val candidates = mutableListOf<WakeSpan>()
        for (offset in WakeComparisonCore.offsets(pcm.size)) {
            val x = FloatArray(minOf(pcm.size - offset, WakeComparisonCore.LENGTH)) { pcm[offset + it] / 32768f }
            val r = try { WakeComparisonCore.trial(x, models, filter) } finally { x.fill(0f) }
            val row = r.json.put("windowStartSample", offset)
            r.span?.shifted(offset)?.let { span ->
                row.put("phrase", span.name.displayName).put("firstTokenSample", span.start).put("lastTokenSample", span.end)
                candidates.add(span)
            }
            rows.put(row)
            if (winner == null || r.rank > winner.rank) { winner = r; at = offset }
        }
        val result = JSONObject().put("mode", "comparison_only").put("keywordThreshold", .15)
            .put("windows", rows).put("sampleRateHz", 16_000)
        val best = winner ?: return result.put("decision", "too_short")
        val hit = best.span?.shifted(at)
        if (hit != null && candidates.any { !hit.sameSound(it) }) return result.put("decision", "multiple_candidates")
        result.put("decision", best.status).put("selectedWindowStartSample", at)
        if (hit == null) return result
        result.put("phrase", hit.name.displayName)
            .put("firstTokenMs", hit.start / 16.0).put("lastTokenMs", hit.end / 16.0)
        // Token times are estimates. Only replace the descriptive FN region
        // for a single localized candidate with a matching manual label.
        if (hit.end - hit.start >= 3_200 && best.status != "alignment_conflict") {
            val samples = pcm.copyOfRange(hit.start, hit.end)
            val signal = try { WakeAudioAnalysis.measureCommand(samples) } finally { samples.fill(0) }
            signal.put("regionSource", "comparison_keyword_tokens")
                .put("regionStartMs", hit.start / 16.0).put("regionEndMs", hit.end / 16.0)
            result.put("localizedSignal", signal)
        }
        return result
    }
}
