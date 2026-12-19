package com.praveen.ridernotes.recording

/** Each trial gets its own enhanced audio. Never combine evidence across directions. */
internal object WakeEnhancementPass {
    fun run(clip: WakeEnhancementWindow.Clip, current: () -> Boolean, filter: Boolean = true,
            check: (FloatArray, Double?) -> Boolean): Boolean {
        val beams = mutableListOf<WakeBeamformer.Beam>()
        try {
            if (!current()) return false
            clip.other?.let { beams.addAll(WakeBeamformer.beams(clip.primary, it, clip.maxLag)) }
            fun tryOne(samples: FloatArray, lag: Double?): Boolean {
                if (!current()) return false
                val filtered = if (filter) WakeSpectralFilter.enhance(samples) else samples.copyOf()
                return try { current() && check(filtered, lag) } finally { filtered.fill(0f) }
            }
            if (beams.isEmpty()) {
                val mono = if (clip.preferOther) clip.other ?: clip.primary else clip.primary
                return tryOne(mono, null)
            }
            return beams.any { tryOne(it.samples, it.lagSamples) }
        } finally {
            beams.forEach { it.samples.fill(0f) }
            clip.clear()
        }
    }
}
