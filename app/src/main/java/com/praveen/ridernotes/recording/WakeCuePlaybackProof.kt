package com.praveen.ridernotes.recording

/** Must match the packaged PCM wake acknowledgement. Retry has its own duration. */
internal const val HANDS_FREE_WAKE_CUE_DURATION_MS = 1_600L

// Only after confirmed natural completion. Public/unknown routes need the
// longer acoustic drain. A headset should not cost the first syllable.
internal fun wakeOutputTailMs(confirmedHeadphones: Boolean): Long =
    if (confirmedHeadphones) 20L else 120L

/**
 * Evidence from one started wake player. A timer alone, start() returning, or
 * an old completion is not sufficient to admit a command.
 */
internal class WakeCuePlaybackProof(
    private val durationMs: Long,
    private val startedAtMs: Long,
    private val expectedRouteId: Int?,
    private val requireRoute: Boolean,
    private val routeEpoch: Long,
    private val expectedDurationMs: Long = HANDS_FREE_WAKE_CUE_DURATION_MS
) {
    private var outputId: Int? = null
    private var progressed = false
    private var invalid = false

    fun observe(positionMs: Long, routedId: Int?, epoch: Long): Boolean {
        if (epoch != routeEpoch) invalid = true
        if (routedId != null) {
            if (expectedRouteId != null && expectedRouteId != routedId) invalid = true
            if (outputId != null && outputId != routedId) invalid = true
            outputId = routedId
        }
        if (positionMs >= 250L) progressed = true
        return !invalid
    }

    fun completed(nowMs: Long, epoch: Long): Boolean =
        !invalid && epoch == routeEpoch && durationMs in (expectedDurationMs - 50L)..(expectedDurationMs + 50L) &&
            nowMs >= startedAtMs && nowMs - startedAtMs >= durationMs - 80L &&
            progressed && (!requireRoute || outputId != null)

    fun sameRouteEpoch(epoch: Long): Boolean = !invalid && epoch == routeEpoch
}
