package com.praveen.ridernotes.recording

import android.content.Context
import com.praveen.ridernotes.voice.VOICE_SIGNATURE_MODEL_ID
import com.praveen.ridernotes.voice.VOICE_SIGNATURE_SAMPLES
import com.praveen.ridernotes.voice.VoiceSignatureAcoustics
import com.praveen.ridernotes.voice.VoiceSignatureCatalog
import com.praveen.ridernotes.voice.VoiceSignatureMatch
import com.praveen.ridernotes.voice.VoiceSignatureProfile
import com.praveen.ridernotes.voice.VoiceSignatureRoute
import com.praveen.ridernotes.voice.VoiceSignatureSpectralMatch
import com.praveen.ridernotes.voice.VoiceSignatureStore
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.round

/** Snapshot on the log worker, once per listening session. Enrollment stores
 * no original audio. Read only saved observations and aggregate agreement
 * between takes. Neither draft data nor speaker vectors enter the log. */
internal object WakeReference {
    fun snapshot(context: Context): JSONObject {
        val store = VoiceSignatureStore(context)
        return summarize(store::read)
    }

    internal fun summarize(read: (VoiceSignatureRoute) -> VoiceSignatureProfile): JSONObject {
        val routes = JSONObject()
        for (route in VoiceSignatureRoute.entries) {
            val summary = runCatching { summarizeRoute(read(route)) }
                .getOrElse { JSONObject().put("status", "unavailable") }
            routes.put(route.name, summary)
        }
        val result = JSONObject().put("model", VOICE_SIGNATURE_MODEL_ID).put("routes", routes)
        // Content key for deduplicating the exported summary only. No account,
        // device address, private model file or biometric vector enters the key.
        val key = MessageDigest.getInstance("SHA-256")
            .digest(result.toString().toByteArray(Charsets.UTF_8))
            .take(12).joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 255) }
        return result.put("referenceId", key)
    }

    /** Descriptive differences from the exact enrolled phrase on the actual
     * input. Overlap is a spectrum comparison, never a speaker probability.
     * No partial label, other mic, nearest phrase or decoder alias is eligible. */
    fun compare(baseline: JSONObject, phrase: String, input: String, signal: JSONObject): JSONObject {
        val result = JSONObject().put("referenceId", baseline.opt("referenceId"))
        fun status(value: String) = result.put("status", value)
        val route = VoiceSignatureRoute.entries.firstOrNull { it.name == input }
            ?: return status("unknown_input")
        result.put("input", route.name)
        val phraseId = VoiceSignatureCatalog.find(phrase)?.id ?: return status("unknown_phrase")
        result.put("phraseId", phraseId)
        val training = baseline.optJSONObject("routes")?.optJSONObject(route.name)
        val phrases = training?.optJSONArray("phrases") ?: return status("profile_unavailable")
        val reference = (0 until phrases.length()).mapNotNull { phrases.optJSONObject(it) }
            .singleOrNull { it.optString("id") == phraseId } ?: return status("no_saved_phrase")
        val count = reference.optInt("acousticSamples", 0)
        result.put("acousticSamples", count)
        val enrolled = reference.optJSONObject("acoustics") ?: return status("no_saved_acoustics")
        val observed = signal.optJSONObject("acoustics") ?: return status("no_event_acoustics")
        val limitations = JSONArray()
        if (count < VOICE_SIGNATURE_SAMPLES) limitations.put("partial_reference")
        if (signal.optString("acousticsSource") != "trimmed") limitations.put("untrimmed_audio")
        if (signal.optDouble("clippedFraction") > .01) limitations.put("clipping")
        if (!signal.optDouble("snrEstimateDb").isFinite()) limitations.put("snr_unknown")
        fun delta(name: String, key: String) {
            val diff = observed.optDouble(name) - enrolled.optDouble(name)
            if (diff.isFinite()) result.put(key, rounded(diff))
        }
        delta("rmsDbfs", "rmsDeltaDb")
        delta("durationMs", "durationDeltaMs")
        delta("voicedFraction", "voicedFractionDelta")
        delta("centroidHz", "centroidDeltaHz")
        delta("rolloffHz", "rolloffDeltaHz")
        val pitch = observed.optJSONArray("pitchHz")?.optDouble(1)
        val referencePitch = enrolled.optJSONArray("pitchHz")?.optDouble(1)
        if (pitch != null && referencePitch != null && pitch.isFinite() && referencePitch.isFinite()) {
            result.put("pitchMedianDeltaHz", rounded(pitch - referencePitch))
        } else limitations.put("pitch_unavailable")
        fun bands(data: JSONObject): List<Double> {
            val values = data.optJSONArray("bandFractions") ?: return emptyList()
            return List(values.length()) { values.optDouble(it) }
        }
        VoiceSignatureSpectralMatch.similarity(bands(enrolled), bands(observed))?.let {
            result.put("spectrumOverlap", rounded(it))
        } ?: limitations.put("spectrum_unavailable")
        return status("available").put("limitations", limitations)
    }

    private fun summarizeRoute(profile: VoiceSignatureProfile): JSONObject {
        val phrases = JSONArray()
        for (phrase in VoiceSignatureCatalog.phrases) {
            val vectors = profile.saved[phrase.id] ?: continue
            if (vectors.size != VOICE_SIGNATURE_SAMPLES) continue
            val observations = profile.savedObservations[phrase.id].orEmpty()
            val features = observations.mapNotNull { it.acoustics }
            val takes = JSONArray()
            val scores = mutableListOf<Double>()
            for (index in vectors.indices) {
                val take = JSONObject().put("take", index + 1)
                // Same leave-one-out comparison used by the enrollment quality gate.
                val others = vectors.filterIndexed { i, _ -> i != index }
                VoiceSignatureMatch.medianScore(vectors[index], others)?.let {
                    scores.add(it)
                    take.put("voiceConsistency", rounded(it))
                }
                val row = observations.getOrNull(index)
                take.put("local", text(row?.local)).put("scrib", text(row?.scrib))
                row?.acoustics?.let {
                    take.put("durationMs", rounded(it.durationMs)).put("rmsDbfs", rounded(it.rmsDbfs))
                }
                takes.put(take)
            }
            val entry = JSONObject().put("id", phrase.id).put("group", phrase.group)
                .put("samples", vectors.size).put("acousticSamples", features.size)
                .put("takes", takes)
            if (scores.size == vectors.size) {
                entry.put("medianVoiceConsistency", median(scores))
                    .put("minVoiceConsistency", rounded(scores.minOrNull()!!))
            }
            if (features.isNotEmpty()) entry.put("acoustics", acoustics(features))
            phrases.put(entry)
        }
        return JSONObject().put("status", if (phrases.length() == 0) "empty" else "saved")
            .put("phraseCount", phrases.length()).put("phrases", phrases)
    }

    /** Null denotes missing decoder evidence. An empty string records no words. */
    private fun text(value: String?): Any {
        if (value == null) return JSONObject.NULL
        val cut = value.take(128)
        return if (cut.lastOrNull()?.isHighSurrogate() == true) cut.dropLast(1) else cut
    }

    private fun rounded(value: Double): Double = round(value * 100_000.0) / 100_000.0
    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        return rounded((sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2)
    }

    /** Same schema for an event and its references. Medians across available
     * takes except for the six spectral powers, averaged to preserve unit sum. */
    internal fun acoustics(rows: List<VoiceSignatureAcoustics>): JSONObject {
        val pitches = rows.mapNotNull { it.pitchHz }
        val result = JSONObject()
            .put("durationMs", median(rows.map { it.durationMs }))
            .put("rmsDbfs", median(rows.map { it.rmsDbfs }))
            .put("peakDbfs", median(rows.map { it.peakDbfs }))
            .put("voicedFraction", median(rows.map { it.voicedFraction }))
            .put("centroidHz", median(rows.map { it.centroidHz }))
            .put("rolloffHz", median(rows.map { it.rolloffHz }))
            .put("bandFractions", JSONArray(List(6) { band -> rounded(rows.map { it.bandFractions[band] }.average()) }))
            .put("pitchSamples", pitches.size)
        if (pitches.isNotEmpty()) {
            result.put("pitchHz", JSONArray(List(3) { q -> median(pitches.map { it[q] }) }))
        }
        return result
    }
}
