package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VOICE_SIGNATURE_SAMPLES
import com.praveen.ridernotes.voice.VoiceSignatureMatch
import com.praveen.ridernotes.voice.VoiceSignatureProfile
import com.praveen.ridernotes.voice.VoiceSignatureRoute
import java.util.Locale

/** For the visible diagnostics only. A speaker comparison must not depend
 * on how well ASR guessed the words, or on the easiest saved phrase to match. */
internal class PhoneVoiceComparison private constructor(
    private val references: List<FloatArray>, val unavailable: String?
) : AutoCloseable {
    private var closed = false

    fun score(vector: FloatArray?): Double? {
        if (closed || vector == null || references.isEmpty()) return null
        return VoiceSignatureMatch.medianScore(vector, references)
    }

    fun describe(vector: FloatArray?, sampleCount: Int): String {
        if (closed) return "Unavailable"
        unavailable?.let { return it }
        if (sampleCount < MIN_SAMPLES) return "Too short"
        val similarity = score(vector) ?: return "Unclear · no usable voice sample"
        val label = when {
            similarity >= .70 -> "Strong match"
            similarity <= .20 && sampleCount >= 6_400 -> "Weak match"
            else -> "Unclear"
        }
        return String.format(Locale.ROOT, "%s (%.2f)", label, similarity)
    }

    override fun close() {
        closed = true
        references.forEach { it.fill(0f) }
    }

    companion object {
        const val MIN_SAMPLES = 4_800 // 300 ms of original phone audio

        /** Only the monitor's worker reads this encrypted profile. Never use
         * a draft, the headset profile, or any of the current test words. */
        fun load(read: (VoiceSignatureRoute) -> VoiceSignatureProfile): PhoneVoiceComparison {
            val profile = runCatching { read(VoiceSignatureRoute.PHONE) }.getOrNull()
                ?: return PhoneVoiceComparison(emptyList(), "Phone voice profile unavailable")
            if (profile.saved.isEmpty()) return PhoneVoiceComparison(emptyList(),
                "Save a phrase with the phone mic to compare your voice")
            val references = profile.saved.values.mapNotNull(::centroid)
            if (references.isEmpty() || references.any { it.size != references.first().size }) {
                references.forEach { it.fill(0f) }
                return PhoneVoiceComparison(emptyList(), "No compatible phone voice samples")
            }
            return PhoneVoiceComparison(references, null)
        }

        // Every complete phrase contributes one normalized mean of five
        // samples. Keep only the derived means and never alter the profile.
        private fun centroid(samples: List<FloatArray>): FloatArray? {
            if (samples.size != VOICE_SIGNATURE_SAMPLES) return null
            val size = samples.first().size
            if (size !in 1..1024 || samples.any { it.size != size }) return null
            val sum = FloatArray(size)
            try {
                for (sample in samples) {
                    val unit = VoiceSignatureMatch.normalized(sample) ?: return null
                    for (i in sum.indices) sum[i] += unit[i]
                    unit.fill(0f)
                }
                return VoiceSignatureMatch.normalized(sum)
            } finally { sum.fill(0f) }
        }
    }
}
