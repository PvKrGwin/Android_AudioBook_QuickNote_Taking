package com.praveen.ridernotes.recording

import android.content.Context
import android.os.SystemClock
import com.praveen.ridernotes.voice.ChitChatWakePcm
import com.praveen.ridernotes.voice.CommandWindowPcm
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

/** submit, drain and close run on the mic reader. Only the worker touches its
 * native models. A pending decision carries no audio and must still be current
 * on the reader before entering the ordinary wake acknowledgement flow. */
internal class WakeEnhancementWorker(
    private val context: Context,
    private val options: WakeListeningPreferences.Options
) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "RiderWakeEnhancement") }
    private val busy = AtomicBoolean()
    private val closed = AtomicBoolean()
    private val pending = AtomicReference<(() -> Unit)?>(null)
    private var spotter: ChitChatWakePcm? = null
    private var verifier: VoiceSignatureVerifier? = null
    private var decoder: CommandWindowPcm? = null

    fun drain() { pending.getAndSet(null)?.invoke() }

    fun submit(clip: WakeEnhancementWindow.Clip, capturedAt: Long, eligible: () -> Boolean,
               result: (String, VoiceWakeAddress?) -> Unit) {
        fun current() = !closed.get() && SystemClock.elapsedRealtime() - capturedAt < 3_000L && eligible()
        if (!current() || !busy.compareAndSet(false, true)) {
            clip.clear()
            return
        }
        executor.execute {
            try {
                val reports = mutableListOf<String>()
                var accepted: VoiceWakeAddress? = null
                WakeEnhancementPass.run(clip, ::current) { audio, lag ->
                    val source = if (lag == null) "Mono spectral" else
                        String.format(Locale.ROOT, "Beam %+.1f samples", lag)
                    val (address, detail) = match(audio, clip.endpoint, ::current)
                    reports.add("$source · $detail")
                    accepted = address
                    address != null
                }
                if (current() && reports.isNotEmpty()) {
                    val message = reports.joinToString("\n")
                    pending.set { if (current()) result(message, accepted) }
                }
            } catch (error: Throwable) {
                releaseModels()
                val reason = error.javaClass.simpleName
                pending.set { if (current()) result("Enhanced wake unavailable ($reason) · original detector active", null) }
            } finally {
                clip.clear()
                busy.set(false)
            }
        }
    }

    private fun match(audio: FloatArray, endpoint: Boolean, current: () -> Boolean): Pair<VoiceWakeAddress?, String> {
        val detector = spotter ?: ChitChatWakePcm(context, options.threshold,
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
            val detected = mutableSetOf<String>()
            // A native match replaces the stream. Feed 40 ms chunks so an
            // early shortcut or rejected voice cannot discard a later wake.
            val frame = ShortArray(640)
            try {
                for (offset in pcm.indices step frame.size) {
                    if (!current()) return null to "Expired"
                    val count = minOf(frame.size, pcm.size - offset)
                    pcm.copyInto(frame, 0, offset, offset + count)
                    if (!detector.accept(frame, count)) continue
                    val keyword = detector.lastMatchedKeyword
                    if (keyword != null) detected.add(keyword)
                    if (!VoiceWakeAddress.isWakeKeyword(keyword)) {
                        rejected = "Shortcut ignored"
                        continue
                    }
                    val address = VoiceWakeAddress.fromKeyword(keyword) ?: continue
                    val ids = VoiceSignatureLearnedCommands.savedWakeIds(profile, address.wakeKeyword)
                    if (check == null || ids.isEmpty()) return address to "${address.displayName} · default wake"
                    val span = detector.lastMatchedAudio
                    val evidence = check.evidence(phone, span)
                    val detail = check.verifyWake(evidence, address.wakeKeyword, address.displayName, ids, span,
                        requireSpectrum = false)
                    if (evidence.decisionAccepted) return address to detail
                    rejected = detail
                }
            } finally { frame.fill(0) }
            if (rejected != null) {
                // A failed token slice must not veto the same complete utterance.
                // No other direction, rolling window or inline shortcut can supply it.
                val address = retryWakeAddress(endpoint, detected) ?: return null to rejected
                if (check == null || !current()) return null to rejected
                val ids = VoiceSignatureLearnedCommands.savedWakeIds(profile, address.wakeKeyword)
                if (ids.isEmpty()) return null to rejected
                val evidence = check.evidence(phone, audio)
                val detail = check.verifyWake(evidence, address.wakeKeyword, address.displayName, ids, audio,
                    requireSpectrum = false)
                return address.takeIf { evidence.decisionAccepted } to "Full speech retry · $detail"
            }
            // Only complete short utterances are eligible for learned or close
            // spellings. An overlapping slice of conversation never qualifies.
            if (!endpoint || check == null || profile == null || !current() ||
                !VoiceSignatureLearnedCommands.hasSavedWake(profile)) return null to "No wake phrase"
            val local = decoder ?: CommandWindowPcm(context).also { decoder = it }
            val words = try {
                local.accept(pcm, audio.size)
                local.finish().trim()
            } finally { local.reset() }
            val candidate = VoiceSignatureLearnedCommands.fallbackWake(profile, VoiceSignatureTextEngine.LOCAL, words)
                ?: return null to "No enrolled wake phrase"
            val learned = VoiceWakeAddress.entries.firstOrNull { it.wakeKeyword == candidate.group }
                ?: return null to "Unknown wake"
            if (!current()) return null to "Expired"
            val evidence = check.evidence(phone, audio)
            val detail = check.verifyWake(evidence, candidate.group, words, candidate.phraseIds, audio,
                requireSpectrum = candidate.novel)
            return learned.takeIf { evidence.decisionAccepted } to detail
        } finally {
            pcm.fill(0)
            detector.reset()
        }
    }

    private fun releaseModels() {
        runCatching { spotter?.close() }
        runCatching { decoder?.close() }
        runCatching { verifier?.close() }
        spotter = null
        decoder = null
        verifier = null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        pending.set(null)
        executor.execute {
            pending.set(null)
            releaseModels()
        }
        executor.shutdown()
    }
}

/** A single unambiguous native wake in this complete clip may reuse its label. */
internal fun retryWakeAddress(endpoint: Boolean, detected: Set<String>): VoiceWakeAddress? {
    if (!endpoint) return null
    val only = detected.singleOrNull() ?: return null
    return VoiceWakeAddress.fromKeyword(only)?.takeIf { VoiceWakeAddress.isWakeKeyword(only) }
}
