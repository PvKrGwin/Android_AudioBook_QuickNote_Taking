package com.praveen.ridernotes.voice

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/** Serialized on the main thread. A negative result waits for the other
 * engine, while one complete verified result closes the whole turn. */
internal class CommandFallbacks(google: Boolean) {
    private val pending = mutableSetOf(VoiceSignatureTextEngine.SCRIB).apply {
        if (google) add(VoiceSignatureTextEngine.GOOGLE)
    }

    fun shouldFinish(engine: VoiceSignatureTextEngine, verified: VoiceCommand?): Boolean {
        if (!pending.remove(engine)) return false
        if (verified == null && pending.isNotEmpty()) return false
        pending.clear()
        return true
    }
}

/** Recovery is restricted to a completed command after its cue. It never
 * changes live microphone levels or the audio used for speaker comparison. */
internal object CommandRecovery {
    private const val FRAME = 320

    fun normalizedPcm(samples: FloatArray, floorDbfs: Double?): ShortArray? {
        if (floorDbfs == null || floorDbfs !in -60.0..-20.0 || samples.size !in 3_200..64_000) return null
        val minimum = 10.0.pow((floorDbfs + 6) / 10.0)
        var frames = 0
        var peak = 0f
        var strongest = 0.0
        var power = 0.0
        for (i in samples.indices) {
            val v = samples[i]
            if (v !in -1f..1f) return null
            peak = maxOf(peak, abs(v))
            power += v.toDouble() * v
            if ((i + 1) % FRAME == 0) {
                val mean = power / FRAME
                if (mean >= minimum) frames++
                strongest = maxOf(strongest, mean)
                power = 0.0
            }
        }
        if (frames < 5 || peak == 0f) return null
        // Aim for -20 dBFS frame RMS, at most +24 dB. Avoid noise clipping.
        val gain = minOf(.10 / sqrt(strongest), 10.0.pow(24.0 / 20), .9 / peak)
        if (gain < 1.5) return null
        return ShortArray(samples.size) { (samples[it] * gain * 32768).toInt().toShort() }
    }

    /** Extra decodes get the literal command grammar, never learned aliases
     * from a different engine or common isolated words such as "way". */
    fun literal(text: String, amountOnly: Boolean): VoiceCommand? {
        val command = if (amountOnly) VoiceCommand.parseRewindDuration(text)
            else VoiceCommand.parseAfterWake(text)
        if (command == null) return null
        val phrase = VoiceSignatureCatalog.find(text) ?: return null
        val group = VoiceSignatureCatalog.commandGroup(command, amountOnly)
        if (phrase.group != group && !(amountOnly && command is VoiceCommand.Rewind &&
                phrase.group == "rewind_${command.seconds}")) return null
        return command
    }
}
