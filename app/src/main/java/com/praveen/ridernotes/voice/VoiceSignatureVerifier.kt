package com.praveen.ridernotes.voice

import android.content.Context
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Extract only the matched token span, using timestamps from an idle wake
 * stream that is replaced, not reset in-place. Refuse missing, out-of-order,
 * expired, or impossible timestamps instead of matching unrelated history.
 */
internal fun voiceSignatureKeywordAudio(history: RecentVoiceSamples, timestamps: FloatArray,
                                       tight: Boolean = false): FloatArray? {
    if (timestamps.isEmpty() || timestamps.any { !it.isFinite() || it < 0f }) return null
    if (timestamps.indices.drop(1).any { timestamps[it] < timestamps[it - 1] }) return null
    val first = (timestamps.first() * 16_000.0).roundToLong()
    val last = (timestamps.last() * 16_000.0).roundToLong()
    if (last > history.sampleCount || last - first > 16_000 * 3L) return null
    val from = (first - if (tight) 1_920L else 3_200L).coerceAtLeast(0L)
    val end = (last + if (tight) 1_920L else 4_800L).coerceAtMost(history.sampleCount)
    if (from < history.sampleCount - 16_000L * 4 || end - from < 3200L) return null
    val tail = history.since(from)
    return try { tail.copyOfRange(0, (end - from).toInt().coerceAtMost(tail.size)) }
    finally { tail.fill(0f) }
}

/** Call only at the frame that emitted the keyword. An automatic decoder
 * reset can leave timestamps in range of the ring yet pointing at old speech.
 * A fresh buffered trial must locate the actual phrase again in that case. */
internal fun liveKeywordAudio(history: RecentVoiceSamples, timestamps: FloatArray,
                              tight: Boolean): FloatArray? {
    val end = timestamps.lastOrNull()?.takeIf { it.isFinite() && it >= 0f } ?: return null
    if (history.sampleCount - (end * 16_000.0).roundToLong() > 16_000L) return null
    return voiceSignatureKeywordAudio(history, timestamps, tight)
}

/**
 * Optional experimental verifier for enrolled phrases. The caller separately
 * preserves the ordinary vocabulary for untrained phrases. This is not
 * authentication against replay attacks.
 */
internal class VoiceSignatureVerifier(
    context: Context,
    private val threshold: Int
) : AutoCloseable {
    private val store = VoiceSignatureStore(context)
    private val engine = VoiceSignatureEngine(context.applicationContext)
    private val profiles = mutableMapOf<VoiceSignatureRoute, Result<VoiceSignatureProfile>>()

    class Evidence internal constructor(
        val route: VoiceSignatureRoute?,
        val profile: VoiceSignatureProfile?,
        val embedding: FloatArray?,
        val detail: String
    ) {
        var decisionAccepted = false
            internal set
        var compared = embedding != null
            internal set
        var commandRejected = false
            internal set
    }

    /** Reader-owned lazy cache; never substitute another microphone's profile. */
    fun profile(route: VoiceSignatureRoute?): VoiceSignatureProfile? = route?.let {
        profiles.getOrPut(it) { runCatching { store.read(it) } }.getOrNull()
    }

    /** Called off main only, by the capture reader. One extraction per utterance. */
    fun evidence(route: VoiceSignatureRoute?, pcm: FloatArray?, admittedCommandDbfs: Double? = null): Evidence {
        if (route == null) return Evidence(null, null, null, "Personal voice · microphone route not verified")
        val profile = profile(route)
            ?: return Evidence(route, null, null, "Personal voice · saved profile unreadable")
        if (pcm == null) return Evidence(route, profile, null, "Personal voice · candidate PCM unavailable")
        if (profile.saved.isEmpty()) return Evidence(route, profile, null,
            "Personal voice · no saved enrollment for ${route.displayName}")
        val vector = runCatching { engine.embedding(pcm, admittedCommandDbfs) }.getOrNull()
        return Evidence(route, profile, vector,
            if (vector != null) "Personal voice evidence ready" else "Personal voice · insufficient audio or model unavailable")
    }

    /** Pure matching can run with a returned decoder result, including Scrib. */
    fun verify(evidence: Evidence?, group: String, text: String, candidateIds: Set<String>? = null,
               knownWakeSpectrum: Double? = null): String {
        if (evidence == null) return "Personal voice · candidate evidence missing"
        evidence.decisionAccepted = false
        val profile = evidence.profile ?: return evidence.detail
        val vector = evidence.embedding ?: return evidence.detail
        val result = VoiceSignatureMatch.verify(profile, group, text, vector, threshold, candidateIds, knownWakeSpectrum)
        evidence.decisionAccepted = result.accepted
        return "${result.detail} · ${evidence.route?.displayName.orEmpty()} · ${result.phrase ?: text} · ${result.scores()} / ${threshold / 100.0}"
    }

    /** Wake-only additional spectral evidence. Known native/default words retain
     * the neural gate; newly inferred aliases require both scores. */
    fun verifyWake(evidence: Evidence, group: String, words: String, ids: Set<String>,
                   audio: FloatArray?, requireSpectrum: Boolean, allowQuietRetry: Boolean = true): String {
        // Retry only insufficient audio from this exact enrolled candidate.
        // A computed speaker mismatch never gets another attempt by changing gain.
        if (allowQuietRetry && audio != null && evidence.embedding == null && evidence.route != null &&
            evidence.profile != null && VoiceWakeAddress.isWakeKeyword(group) &&
            ids.any { it in VoiceSignatureLearnedCommands.savedWakeIds(evidence.profile, group) }) {
            val boosted = SoftWakeSignal.boosted(audio)
            if (boosted != null) {
                try {
                    val retry = this.evidence(evidence.route, boosted)
                    val detail = checkWake(retry, group, words, ids, boosted, requireSpectrum)
                    evidence.compared = retry.compared
                    evidence.decisionAccepted = retry.decisionAccepted
                    return "Quiet wake retry · $detail"
                } finally { boosted.fill(0f) }
            }
        }
        return checkWake(evidence, group, words, ids, audio, requireSpectrum)
    }

    private fun checkWake(evidence: Evidence, group: String, words: String, ids: Set<String>,
                          audio: FloatArray?, requireSpectrum: Boolean): String {
        val profile = evidence.profile
        val spectral = if (profile == null || audio == null) null else runCatching {
            val trimmed = VoiceSignatureAudio.trimmed(audio) ?: return@runCatching null
            try {
                VoiceSignatureSpectralMatch.referenceScore(profile, ids,
                    VoiceSignatureAcousticAnalyzer.analyze(trimmed).bandFractions)
            } finally { trimmed.fill(0f) }
        }.getOrNull()
        val neural = verify(evidence, group, words, ids, knownWakeSpectrum = spectral.takeUnless { requireSpectrum })
        val spectrumText = spectral?.let { String.format(Locale.US, "%.2f", it) } ?: "unavailable"
        if (requireSpectrum && (spectral == null || spectral < threshold / 100.0))
            evidence.decisionAccepted = false
        val rule = if (requireSpectrum) " / ${threshold / 100.0}" else ""
        return "$neural · spectral $spectrumText$rule" +
            if (requireSpectrum && !evidence.decisionAccepted) " · novel wake rejected" else ""
    }

    override fun close() {
        profiles.clear()
        engine.close()
    }
}
