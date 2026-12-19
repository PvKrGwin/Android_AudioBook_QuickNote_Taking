package com.praveen.ridernotes.recording

import kotlin.math.ceil
import kotlin.math.sqrt

/** Validate the actual mapping. A stereo stream can still be a processed mix. */
internal object WakeArrayInput {
    data class Position(val x: Double, val y: Double, val z: Double)
    data class Mapping(val mic: String, val channel: Int, val direct: Boolean,
                       val builtIn: Boolean, val position: Position? = null,
                       val group: Int? = null, val index: Int? = null, val deviceId: Int? = null) {
        fun element(): String? = if (group != null && group >= 0 && index != null && index >= 0)
            "group:$group/index:$index" else null
    }
    data class PairInfo(val left: String, val right: String, val maxLagSamples: Int, val knownSpacing: Boolean)

    fun checkPair(channels: Int, mappings: List<Mapping>): PairInfo {
        require(channels == 2) { "Recorder did not supply two channels" }
        require(mappings.size == 2 && mappings.all { it.builtIn && it.direct }) {
            "Two direct built-in microphone channels unavailable"
        }
        val a = mappings.singleOrNull { it.channel == 0 }
        val b = mappings.singleOrNull { it.channel == 1 }
        require(a != null && b != null) { "Missing or duplicate channel index" }
        // A single audio device can expose two physical elements under the same
        // description. Only compare matching kinds of hardware identifiers.
        // Channel 0/1 alone never proves that the microphones are different.
        val first = a.element()
        val second = b.element()
        val (left, right) = when {
            first != null && second != null -> {
                require(first != second) { "Duplicate microphone group and index" }
                first to second
            }
            a.mic.isNotBlank() && b.mic.isNotBlank() && a.mic != b.mic -> a.mic to b.mic
            a.deviceId != null && b.deviceId != null && a.deviceId > 0 && b.deviceId > 0 &&
                a.deviceId != b.deviceId -> "port:${a.deviceId}" to "port:${b.deviceId}"
            else -> throw IllegalArgumentException("No distinct microphone IDs or array indices")
        }
        val p = a.position
        val q = b.position
        val distance = if (p != null && q != null) {
            val x = p.x - q.x
            val y = p.y - q.y
            val z = p.z - q.z
            sqrt(x*x + y*y + z*z).takeIf { it.isFinite() && it > 0 && it <= 1.0 }
        } else null
        val lag = distance?.let { ceil(it * 16000 / 343.0).toInt().coerceIn(1, 16) } ?: 10
        return PairInfo(left, right, lag, distance != null)
    }

    /** Fail over only after sustained evidence. Quiet PCM on both channels
     * cannot establish whether a vendor duplicates one microphone. */
    class SignalCheck {
        private var identical = 0
        private var missing = 0

        fun observe(left: ShortArray, right: ShortArray, count: Int): String? {
            for (i in 0 until count) {
                val a = left[i].toInt()
                val b = right[i].toInt()
                if (a == 0 && b == 0) continue
                identical = if (a == b || a == -b) identical + 1 else 0
                missing = if (a == 0 || b == 0) missing + 1 else 0
                if (identical >= 4_000) return "Duplicated microphone channels"
                if (missing >= 4_000) return "One microphone channel is silent"
            }
            return null
        }
    }
}
