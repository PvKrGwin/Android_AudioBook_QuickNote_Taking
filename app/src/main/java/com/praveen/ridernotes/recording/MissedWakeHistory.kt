package com.praveen.ridernotes.recording

internal data class MissedWakeRejection(val atMs: Long, val phrase: String, val level: Double?, val reason: String)

internal data class MissedWakeReport(
    val samples: ShortArray, val markedMs: Long, val lastSampleAgeMs: Long,
    val input: String, val speakerPlaying: Boolean, val probePending: Boolean,
    val rejection: MissedWakeRejection?
)

/** One instance per opted-in capture. The caller serializes access with
 * window admission. Never concatenate reads across an ownership or route change. */
internal class MissedWakeHistory {
    data class Scope(val window: Long, val route: Long, val ownerRevision: Long)
    private val buffer = MissedWakeBuffer()
    private var current: Scope? = null
    private var input = ""
    private var speakerPlaying = false
    private var lastRead = 0L
    private var lastMark: Long? = null
    private var rejection: MissedWakeRejection? = null

    fun reset() {
        if (current != null) buffer.reset()
        current = null
        rejection = null
    }

    fun observe(scope: Scope?, samples: ShortArray, count: Int, now: Long, mic: String, speaker: Boolean) {
        if (current != scope || mic != input) reset()
        if (scope == null || count <= 0 || samples.isEmpty()) return
        current = scope
        input = mic
        speakerPlaying = speaker
        lastRead = now
        buffer.observe(samples, count, now)
    }

    fun rejected(scope: Scope, evidence: MissedWakeRejection) {
        if (scope == current) rejection = evidence
    }

    fun take(scope: Scope?, now: Long, probePending: Boolean): MissedWakeReport? {
        if (scope == null || scope != current) {
            reset()
            return null
        }
        if (lastMark?.let { now - it < 1_000L } == true) return null
        val samples = buffer.take(now)
        val evidence = rejection
        current = null
        rejection = null
        if (samples == null) return null
        lastMark = now
        return MissedWakeReport(samples, now, now - lastRead, input, speakerPlaying, probePending,
            evidence?.takeIf { it.atMs in (lastRead - samples.size / 16)..now })
    }
}
