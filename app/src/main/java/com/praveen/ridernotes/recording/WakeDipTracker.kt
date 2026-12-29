package com.praveen.ridernotes.recording

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/** Sample zero is the first sample in the exact live window being compared.
 * Clock-to-sample conversion uses the reader's end timestamp, not worker time.
 * Device output latency is unknown. A volume index is never treated as dB. */
internal data class WakeDip(
    val sample: Int, val verificationMs: Int, val size: Int, val fromLevel: Int, val toLevel: Int
)

/** The existing playback owner publishes a request and its readback. The
 * comparison worker can only observe immutable snapshots. No AudioManager,
 * playback callback, audio samples or route identifiers are retained here. */
internal class WakeDipTracker {
    private data class State(val id: Any, val from: Int, val to: Int, val start: Long,
                             val checked: Long? = null, val confirmed: Boolean = false,
                             val ended: Boolean = false)
    private val current = AtomicReference<State?>()

    // A delayed callback from an old route, reset or previous dip cannot
    // attribute its result to a newer reduction, even at the same clock tick.
    inner class Ticket internal constructor(private val id: Any) {
        fun verify(reduced: Boolean, nowMs: Long) {
            val state = current.get() ?: return
            if (state.id !== id || state.ended || state.checked != null || nowMs < state.start) return
            current.compareAndSet(state, state.copy(checked = nowMs,
                confirmed = reduced && nowMs - state.start < SpeakerWakeVolume.WINDOW_MS))
        }

        fun end() {
            val state = current.get() ?: return
            if (state.id === id) current.compareAndSet(state, state.copy(ended = true))
        }
    }

    fun begin(from: Int, to: Int, nowMs: Long): Ticket {
        val id = Any()
        current.set(if (to in 0 until from && nowMs >= 0L) State(id, from, to, nowMs) else null)
        return Ticket(id)
    }

    fun reset() { current.set(null) }

    fun snapshot(windowEndMs: Long, size: Int): WakeDip? {
        val state = current.get() ?: return null
        val checked = state.checked ?: return null
        val age = windowEndMs - state.start
        if (!state.confirmed || state.ended || checked > windowEndMs ||
            age !in 0L until SpeakerWakeVolume.WINDOW_MS || size !in 3200..80000) return null
        val sample = size - (age * 16).toInt()
        if (sample < 0) return null
        return WakeDip(sample, (checked - state.start).toInt(), size, state.from, state.to)
    }

    /** Informational only. This recent state is never matched to a saved mono
     * event by wall-clock age. Replay may start well after the audio ended. */
    fun summary(nowMs: Long): JSONObject {
        val state = current.get()
        val out = JSONObject()
        if (state == null || nowMs < state.start || nowMs - state.start > 5_000L)
            return out.put("status", "no_dip")
        val age = nowMs - state.start
        val status = when {
            state.ended -> "ended"
            age >= SpeakerWakeVolume.WINDOW_MS -> "expired"
            state.checked == null -> "awaiting_confirmation"
            state.confirmed -> "confirmed"
            else -> "unconfirmed"
        }
        state.checked?.let { out.put("verificationDelayMs", it - state.start) }
        return out.put("status", status).put("ageMs", age).put("fromLevel", state.from)
            .put("toLevel", state.to).put("verified", state.confirmed)
    }
}
