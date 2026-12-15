package com.praveen.ridernotes.voice

import android.content.Context
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Extract only the matched token span, using timestamps from an idle wake
 * stream that is replaced, not reset in-place. Refuse missing, out-of-order,
 * expired, or impossible timestamps instead of matching unrelated history.
 */
internal fun voiceSignatureKeywordAudio(history: RecentVoiceSamples, timestamps: FloatArray): FloatArray? {
    if (timestamps.isEmpty() || timestamps.any { !it.isFinite() || it < 0f }) return null
    if (timestamps.indices.drop(1).any { timestamps[it] < timestamps[it - 1] }) return null
    val first = (timestamps.first() * 16_000.0).roundToLong()
    val last = (timestamps.last() * 16_000.0).roundToLong()
    if (last > history.sampleCount || last - first > 16_000 * 3L) return null
    val from = (first - 3200L).coerceAtLeast(0L)
    val end = (last + 4800L).coerceAtMost(history.sampleCount)
    if (from < history.sampleCount - 16_000L * 4 || end - from < 3200L) return null
    val tail = history.since(from)
    return try { tail.copyOfRange(0, (end - from).toInt().coerceAtMost(tail.size)) }
    finally { tail.fill(0f) }
}

/**
 * Optional experimental admission gate. Fail closed: unavailable models,
 * missing route profiles or invalid embeddings never revert to generic
 * recognition. This is not authentication against replay attacks.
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
    }

    /** Called off main only, by the capture reader. One extraction per utterance. */
    fun evidence(route: VoiceSignatureRoute?, pcm: FloatArray?): Evidence {
        if (route == null || pcm == null) return Evidence(route, null, null, "Personal voice · microphone or candidate audio not verified")
        val stored = profiles.getOrPut(route) { runCatching { store.read(route) } }
        val profile = stored.getOrNull()
            ?: return Evidence(route, null, null, "Personal voice · saved profile unreadable")
        if (profile.saved.isEmpty()) return Evidence(route, profile, null,
            "Personal voice · no saved enrollment for ${route.displayName}")
        val vector = runCatching { engine.embedding(pcm) }.getOrNull()
        return Evidence(route, profile, vector,
            if (vector != null) "Personal voice evidence ready" else "Personal voice · insufficient audio or model unavailable")
    }

    /** Pure matching can run with a returned decoder result, including Scrib. */
    fun verify(evidence: Evidence?, group: String, text: String, candidateIds: Set<String>? = null): String {
        if (evidence == null) return "Personal voice · candidate evidence missing"
        evidence.decisionAccepted = false
        val profile = evidence.profile ?: return evidence.detail
        val vector = evidence.embedding ?: return evidence.detail
        val result = VoiceSignatureMatch.verify(profile, group, text, vector, threshold, candidateIds)
        evidence.decisionAccepted = result.accepted
        val score = result.score?.let { String.format(Locale.US, "%.2f", it) } ?: "unavailable"
        return "${result.detail} · ${evidence.route?.displayName.orEmpty()} · ${result.phrase ?: text} · similarity $score / ${threshold / 100.0}"
    }

    override fun close() {
        profiles.clear()
        engine.close()
    }
}
