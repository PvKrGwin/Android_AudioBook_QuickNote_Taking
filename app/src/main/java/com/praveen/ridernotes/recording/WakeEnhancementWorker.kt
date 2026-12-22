package com.praveen.ridernotes.recording

import android.content.Context
import android.os.SystemClock
import com.praveen.ridernotes.voice.ChitChatWakePcm
import com.praveen.ridernotes.voice.CommandWindowPcm
import com.praveen.ridernotes.voice.SoftWakeSignal
import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.VoiceSignatureLearnedCommands
import com.praveen.ridernotes.voice.VoiceSignatureRoute
import com.praveen.ridernotes.voice.VoiceSignatureTextEngine
import com.praveen.ridernotes.voice.VoiceSignatureVerifier
import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeListeningPreferences
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** The reader submits clips and drains results. Only the worker touches its
 * own native models. With event logging enabled, one accepted keyword can
 * retain its bounded microphone clip until delivery or cancellation. */
internal class WakeEnhancementWorker(
    private val context: Context,
    private val options: WakeListeningPreferences.Options,
    private val logAcceptedWake: Boolean = false
) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "RiderWakeEnhancement") }
    private val busy = AtomicBoolean()
    private val closed = AtomicBoolean()
    class AcceptedSample(val audio: FloatArray, val words: String?, val check: String)
    class Pending(private val sample: AcceptedSample?, private val callback: () -> Unit) {
        fun clear() { sample?.audio?.fill(0f) }
        fun deliver() = try { callback() } finally { clear() }
    }
    private val pending = AtomicReference<Pending?>(null)
    private class Transcript(val audio: FloatArray, val deliver: () -> Unit)
    private val transcript = AtomicReference<Transcript?>(null)
    private val decoding = AtomicBoolean()
    private val waiting = WakeClipSlot() // reader-owned, at most one waiting clip
    private val sourceMeter = if (options.filterSpeakerWakeLevel || logAcceptedWake) SpeakerWakeLevel.Meter() else null
    private var spotter: ChitChatWakePcm? = null
    private var earlySpotter: ChitChatWakePcm? = null
    private var verifier: VoiceSignatureVerifier? = null
    private var decoder: CommandWindowPcm? = null

    fun drain() {
        if (!busy.get()) {
            pending.getAndSet(null)?.deliver()
            waiting.runNext()
        }
        transcript.getAndSet(null)?.let {
            try { it.deliver() } finally { it.audio.fill(0f) }
        }
    }

    fun discardQueued() {
        waiting.clear()
        pending.getAndSet(null)?.clear()
        transcript.getAndSet(null)?.audio?.fill(0f)
    }

    /** Reuse the worker's local recognizer for original phone endpoints.
     * The mic reader stays available for the next streaming keyword. Only a
     * current reader frame may use the transcript and its own original PCM. */
    fun decodeOriginal(audio: FloatArray, capturedAt: Long, eligible: () -> Boolean,
                       result: (FloatArray, String, TimedWakeWords?) -> Unit) {
        fun current() = !closed.get() && SystemClock.elapsedRealtime() - capturedAt < 3_000L && eligible()
        if (!current() || transcript.get() != null || !decoding.compareAndSet(false, true)) return
        val copy = audio.copyOf()
        executor.execute {
            var transferred = false
            try {
                if (!current()) return@execute
                val pcm = ShortArray(copy.size) { (copy[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort() }
                val decoded = try { decode(pcm, pcm.size) } finally { pcm.fill(0) }
                if (current()) {
                    transferred = transcript.compareAndSet(null,
                        Transcript(copy) { if (current()) result(copy, decoded.first, decoded.second) })
                }
            } catch (_: Throwable) {
                runCatching { decoder?.close() }
                decoder = null
            } finally {
                if (!transferred) copy.fill(0f)
                decoding.set(false)
            }
        }
    }

    private fun decode(pcm: ShortArray, size: Int): Pair<String, TimedWakeWords?> {
        val local = decoder ?: CommandWindowPcm(context).also { decoder = it }
        return try {
            local.accept(pcm, size)
            val text = local.finish().trim()
            // Timing belongs to this exact decode, even when diagnostics is closed.
            text to local.finalWords(size)
        } finally { local.reset() }
    }

    fun submit(clip: WakeEnhancementWindow.Clip, capturedAt: Long, eligible: () -> Boolean,
               result: (String, VoiceWakeAddress?, TimedWakeWords?, Double?, AcceptedSample?) -> Unit) {
        val lifetime = if (clip.early) 1_500L else 3_000L
        fun current() = !closed.get() && SystemClock.elapsedRealtime() - capturedAt < lifetime && eligible()
        if (!current()) {
            clip.clear()
            return
        }
        // Never overwrite an undelivered wake. An early scan may still be
        // processing when the actual endpoint or a native match arrives.
        if (busy.get() || pending.get() != null) {
            waiting.offer(clip) { submit(clip, capturedAt, eligible, result) }
            return
        }
        busy.set(true)
        executor.execute {
            var sample: AcceptedSample? = null
            try {
                val reports = mutableListOf<String>()
                var accepted: VoiceWakeAddress? = null
                var timing: TimedWakeWords? = null
                var level: Double? = null
                WakeEnhancementPass.runWithSource(clip, ::current, filter = options.beamforming) { audio, lag, original ->
                    var matched: MatchedWords? = null
                    val source = if (lag == null) (if (options.beamforming) "Mono spectral" else "Mono") else
                        String.format(Locale.ROOT, "Beam %+.1f samples", lag)
                    // The live detector already received the unchanged stream.
                    // Use a single gain on a copy only when the clip is genuinely soft.
                    val boosted = SoftWakeSignal.boosted(audio)
                    val (address, detail) = try {
                        match(boosted ?: audio, clip, lag, boosted == null, ::current) { matched = it }
                    } finally { boosted?.fill(0f) }
                    timing = matched?.diagnostic
                    val pass = (if (clip.early) " · early" else "") +
                        (if (boosted != null) " · soft speech" else "")
                    reports.add("$source$pass · $detail")
                    accepted = address
                    // A soft-word gain retry must never raise the measured level.
                    // Carry only the result for this direction through the async callback.
                    if (address != null && sourceMeter != null) level = matched?.measure(sourceMeter, original)
                    if (address != null && logAcceptedWake) {
                        // Snapshot the actual winning mono/beam before this pass
                        // clears it. The next reader frame can be unrelated.
                        val hit = matched
                        val from = hit?.from ?: 0
                        val until = hit?.endExclusive ?: original.size
                        sample = AcceptedSample(original.copyOfRange(from, until), hit?.text, reports.last())
                    }
                    address != null
                }
                if (current() && reports.isNotEmpty()) {
                    val message = reports.joinToString("\n")
                    val captured = sample
                    pending.set(Pending(captured) { if (current()) result(message, accepted, timing, level, captured) })
                    sample = null
                }
            } catch (error: Throwable) {
                releaseModels()
                val reason = error.javaClass.simpleName
                pending.set(Pending(null) {
                    if (current()) result("Enhanced wake unavailable ($reason) · original detector active", null, null, null, null)
                })
            } finally {
                sample?.audio?.fill(0f)
                clip.clear()
                busy.set(false)
            }
        }
    }

    /** Diagnostics reference the full capture. A native match may end earlier,
     * and interrupted wakes can have fewer anchors than the transcript. */
    private class MatchedWords(val diagnostic: TimedWakeWords?, val forLevel: TimedWakeWords? = diagnostic,
                               val from: Int = 0, val endExclusive: Int? = null, val text: String? = null) {
        fun measure(meter: SpeakerWakeLevel.Meter, original: FloatArray): Double? =
            meter.measureOriginal(original, forLevel, from, endExclusive ?: original.size)
    }

    private fun match(audio: FloatArray, clip: WakeEnhancementWindow.Clip, lag: Double?, allowBoost: Boolean,
                      current: () -> Boolean, onWords: (MatchedWords) -> Unit): Pair<VoiceWakeAddress?, String> {
        val endpoint = clip.endpoint && !clip.early
        val detector = if (clip.early) {
            earlySpotter ?: ChitChatWakePcm(context, options.threshold,
                retainMatchAudio = true, earlyWake = true).also { earlySpotter = it }
        } else spotter ?: ChitChatWakePcm(context, options.threshold,
            retainMatchAudio = options.personalVoiceEnabled).also { spotter = it }
        val pcm = ShortArray(audio.size + 4_800) // 300 ms of silence for keyword right context
        for (i in audio.indices) pcm[i] = (audio[i] * 32768f).toInt().coerceIn(-32768, 32767).toShort()
        val phone = VoiceSignatureRoute.PHONE
        try {
            if (!current()) return null to "Expired"
            val check = if (options.personalVoiceEnabled) verifier ?: VoiceSignatureVerifier(
                context, options.personalVoiceThreshold).also { verifier = it } else null
            val profile = check?.profile(phone)
            var rejected: String? = null
            var differentSpeaker = false
            var retryOnly: VoiceWakeAddress? = null
            val detected = mutableSetOf<String>()
            // A native match replaces the stream. Feed 40 ms chunks so an
            // early shortcut or rejected voice cannot discard a later wake.
            val frame = ShortArray(640)
            var streamStart = 0
            try {
                for (offset in pcm.indices step frame.size) {
                    if (!current()) return null to "Expired"
                    val count = minOf(frame.size, pcm.size - offset)
                    pcm.copyInto(frame, 0, offset, offset + count)
                    if (!detector.accept(frame, count, realSamples = (audio.size - offset).coerceIn(0, count))) continue
                    val previousStart = streamStart
                    streamStart = minOf(audio.size, offset + count)
                    val keyword = detector.lastMatchedKeyword
                    if (keyword != null) detected.add(keyword)
                    if (!VoiceWakeAddress.isWakeKeyword(keyword)) {
                        rejected = "Shortcut ignored"
                        continue
                    }
                    val address = VoiceWakeAddress.fromKeyword(keyword) ?: continue
                    // This stream may have replaced an earlier one on a hit.
                    // Align to the original clip end, excluding flush silence.
                    val remaining = audio.size - streamStart
                    val timed = detector.lastTimedWords
                    onWords(MatchedWords(timed?.let { it.copy(samples = it.samples + remaining) },
                        timed, previousStart, streamStart, detector.lastMatchedText))
                    val ids = VoiceSignatureLearnedCommands.savedWakeIds(profile, address.wakeKeyword)
                    if (clip.early && !eligibleEarlyWake(clip, keyword, ids, detector.lastMatchedAudio)) {
                        rejected = "No matching saved wake with usable audio"
                        continue
                    }
                    if (ids.isEmpty() && options.requiresEnrolledWake) {
                        rejected = "Only saved wakes · no phone samples for ${address.displayName}"
                        continue
                    }
                    if (check == null || ids.isEmpty()) return address to "${address.displayName} · default wake"
                    val span = detector.lastMatchedAudio
                    val evidence = check.evidence(phone, span)
                    val detail = check.verifyWake(evidence, address.wakeKeyword, address.displayName, ids, span,
                        requireSpectrum = clip.early, allowQuietRetry = allowBoost)
                    if (evidence.decisionAccepted) return address to detail
                    if (evidence.compared) differentSpeaker = true
                    rejected = detail
                }
            } finally { frame.fill(0) }
            if (rejected != null) {
                // A missing span may use its own complete utterance. Once a
                // speaker comparison failed, only a new localized reconstruction
                // of that same name can be tried, never a broader audio window.
                val address = retryWakeAddress(endpoint, detected) ?: return null to rejected
                if (check == null || !current()) return null to rejected
                val ids = VoiceSignatureLearnedCommands.savedWakeIds(profile, address.wakeKeyword)
                if (ids.isEmpty()) return null to rejected
                retryOnly = address
                if (!differentSpeaker) {
                    val evidence = check.evidence(phone, audio)
                    val detail = check.verifyWake(evidence, address.wakeKeyword, address.displayName, ids, audio,
                        requireSpectrum = false, allowQuietRetry = allowBoost)
                    if (evidence.decisionAccepted) return address to "Full speech retry · $detail"
                    rejected = "Full speech retry · $detail"
                }
            }
            val saved = VoiceSignatureLearnedCommands.hasSavedWake(profile)
            // A rolling clip may propose only a tightly localized interruption.
            // No general spelling search or untrained text wake in conversation.
            if (clip.early || !current() || (!endpoint && !saved)) return null to "No wake phrase"
            val (words, timing) = decode(pcm, audio.size)
            if (!current()) return null to "Expired"
            val literal = VoiceSignatureLearnedCommands.literalWake(words)
            if (retryOnly == null && !options.requiresEnrolledWake && endpoint && literal != null &&
                VoiceSignatureLearnedCommands.savedWakeIds(profile, literal.wakeKeyword).isEmpty()) {
                if (check != null && profile == null) return null to "Phone profile unavailable"
                onWords(MatchedWords(timing, text = words))
                return literal to "Whole phrase · ${literal.displayName} · no saved speaker"
            }
            if (!saved || check == null || profile == null) return null to "No exact wake · no saved speaker"
            // The tiny free decoder may miss the middle word altogether. In
            // sensitive mode allow one alternative based on two voiced regions,
            // only for a saved Hey Notes and only on a complete short endpoint.
            val split = InterruptedWake.recover(clip, audio, words, timing, lag)
                ?: if (endpoint && options.highSensitivity && (literal == null || literal == VoiceWakeAddress.HEY) &&
                    VoiceSignatureLearnedCommands.savedWakeIds(profile, VoiceWakeAddress.HEY.wakeKeyword).isNotEmpty())
                    AcousticWakeGap.recoverCandidate(clip, audio, words, lag) else null
            if (split != null) {
                try {
                    val name = split.address
                    if (retryOnly != null && name != retryOnly) return null to "Conflicting wake names"
                    val ids = VoiceSignatureLearnedCommands.savedWakeIds(profile, name.wakeKeyword)
                    if (ids.isEmpty() || !current()) return null to "No matching saved wake for interruption"
                    onWords(MatchedWords(timing, split.levelTiming, text = words))
                    // Re-run the acoustic grammar from scratch on the two words.
                    // Neither an edit to the transcript nor the delay test can grant a wake.
                    detector.reset()
                    pcm.fill(0)
                    for (i in split.audio.indices)
                        pcm[i] = (split.audio[i] * 32768f).toInt().coerceIn(-32768, 32767).toShort()
                    if (!detector.accept(pcm, split.audio.size + 4_800, split.audio.size) ||
                        detector.lastMatchedKeyword != name.wakeKeyword || !current())
                        return null to "${split.detail} · keyword not confirmed"
                    val evidence = check.evidence(phone, split.audio)
                    val detail = check.verifyWake(evidence, name.wakeKeyword, name.displayName, ids,
                        split.audio, requireSpectrum = true, allowQuietRetry = allowBoost)
                    return name.takeIf { evidence.decisionAccepted } to "${split.detail} · $detail"
                } finally { split.audio.fill(0f) }
            }
            if (rejected != null) return null to rejected
            if (!endpoint) return null to "No isolated wake in overlapping speech"
            val candidate = VoiceSignatureLearnedCommands.fallbackWake(profile, VoiceSignatureTextEngine.LOCAL, words)
                ?: return null to "Decoded words did not match a saved wake"
            onWords(MatchedWords(timing, text = words))
            val learned = VoiceWakeAddress.entries.firstOrNull { it.wakeKeyword == candidate.group }
                ?: return null to "Unknown wake"
            if (!current()) return null to "Expired"
            val evidence = check.evidence(phone, audio)
            val detail = check.verifyWake(evidence, candidate.group, words, candidate.phraseIds, audio,
                requireSpectrum = candidate.novel, allowQuietRetry = allowBoost)
            return learned.takeIf { evidence.decisionAccepted } to detail
        } finally {
            pcm.fill(0)
            detector.reset()
        }
    }

    private fun releaseModels() {
        runCatching { spotter?.close() }
        runCatching { earlySpotter?.close() }
        runCatching { decoder?.close() }
        runCatching { verifier?.close() }
        spotter = null
        earlySpotter = null
        decoder = null
        verifier = null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        discardQueued()
        executor.execute {
            transcript.getAndSet(null)?.audio?.fill(0f)
            pending.getAndSet(null)?.clear()
            releaseModels()
        }
        executor.shutdown()
    }
}

/** Early trials are never an alternate way to admit an untrained phrase,
 * a Back shortcut, unlocalized conversation, or a different native name. */
internal fun eligibleEarlyWake(clip: WakeEnhancementWindow.Clip, keyword: String?,
                               ids: Set<String>, span: FloatArray?): Boolean =
    clip.early && !clip.endpoint && VoiceWakeAddress.isWakeKeyword(keyword) &&
        (clip.expectedGroup == null || clip.expectedGroup == keyword) &&
        ids.isNotEmpty() && span != null && span.size in 3_200..clip.primary.size

/** Reader-owned backpressure. Keep the latest of equal importance. */
internal class WakeClipSlot {
    private var clip: WakeEnhancementWindow.Clip? = null
    private var start: (() -> Unit)? = null

    private fun priority(item: WakeEnhancementWindow.Clip) = when {
        item.expectedGroup != null -> 3
        item.endpoint -> 2
        !item.early -> 1
        else -> 0
    }

    fun offer(next: WakeEnhancementWindow.Clip, action: () -> Unit) {
        val previous = clip
        if (previous != null && priority(previous) > priority(next)) {
            next.clear()
            return
        }
        previous?.clear()
        clip = next
        start = action
    }

    fun runNext() {
        val action = start
        clip = null
        start = null
        action?.invoke()
    }

    fun clear() {
        clip?.clear()
        clip = null
        start = null
    }
}

/** A single unambiguous native wake in this complete clip may reuse its label. */
internal fun retryWakeAddress(endpoint: Boolean, detected: Set<String>): VoiceWakeAddress? {
    if (!endpoint) return null
    val only = detected.singleOrNull() ?: return null
    return VoiceWakeAddress.fromKeyword(only)?.takeIf { VoiceWakeAddress.isWakeKeyword(only) }
}
