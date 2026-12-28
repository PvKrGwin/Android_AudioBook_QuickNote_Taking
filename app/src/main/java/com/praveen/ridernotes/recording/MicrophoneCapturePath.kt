package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceSignatureRoute
import kotlin.math.log10

/** Snapshot from a confirmed read. Only format, route class and a fixed set of
 * processing flags may be exported. Device, session and microphone IDs stay local. */
internal data class MicrophoneCapturePath(
    val route: VoiceSignatureRoute?,
    val clientSource: String,
    val activeSource: String?,
    val channels: Int,
    val rateHz: Int,
    val deviceChannels: Int?,
    val deviceRateHz: Int?,
    val filters: String
) {
    fun fields(prefix: String): Array<Pair<String, Any?>> = arrayOf(
        "${prefix}AudioSource" to (activeSource ?: clientSource),
        "${prefix}SourceConfirmed" to (activeSource != null),
        "${prefix}ClientSource" to clientSource,
        "${prefix}Channels" to channels,
        "${prefix}RateHz" to rateHz,
        "${prefix}DeviceChannels" to deviceChannels,
        "${prefix}DeviceRateHz" to deviceRateHz,
        "${prefix}Filters" to filters
    )
}

/** Same 20 ms RMS convention for both original clips. Reject partial windows
 * and subtract the DC level before comparing wake and command capture. */
internal fun clipPeak20Dbfs(pcm: FloatArray): Double? {
    if (pcm.size < 320) return null
    var strongest = 0.0
    for (offset in 0..pcm.size - 320 step 320) {
        var sum = 0.0
        var energy = 0.0
        for (i in offset until offset + 320) {
            val value = pcm[i].toDouble()
            if (!value.isFinite()) return null
            sum += value
            energy += value * value
        }
        val mean = sum / 320
        strongest = maxOf(strongest, energy / 320 - mean * mean)
    }
    return 10 * log10(strongest.coerceAtLeast(1e-12))
}
