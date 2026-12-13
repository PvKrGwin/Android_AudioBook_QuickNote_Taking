package com.praveen.ridernotes.media

/** A paused session needs an identifiable item; an empty media notification is not a player. */
internal fun volumeMediaAvailable(
    isExternalMedia: Boolean,
    isPlaying: Boolean,
    isPaused: Boolean,
    hasItem: Boolean
): Boolean = isExternalMedia && (isPlaying || (isPaused && hasItem))

internal enum class MediaVolumeOutput { LOCAL, REMOTE }

internal data class MediaVolumeState(
    val output: MediaVolumeOutput,
    val minimum: Int,
    val maximum: Int,
    val current: Int,
    val canSetAbsolute: Boolean,
    val routeId: String? = null
) {
    val valid: Boolean
        get() = minimum >= 0 && maximum > minimum && current in minimum..maximum

    fun sameOutput(other: MediaVolumeState): Boolean =
        output == other.output && routeId == other.routeId &&
            minimum == other.minimum && maximum == other.maximum &&
            canSetAbsolute == other.canSetAbsolute
}

internal enum class MediaVolumeConfirmation { CONFIRMED, WAITING, OUTPUT_CHANGED, NOT_CONFIRMED }

/**
 * One ten-percentage-point request, expressed in the output's actual integer range.
 * Ties round in the requested direction. Very coarse outputs advance at least one
 * hardware step, and feedback uses the resulting percentage rather than assuming ten.
 */
internal class MediaVolumeAdjustment private constructor(
    private val before: MediaVolumeState,
    val target: Int
) {
    val output: MediaVolumeOutput get() = before.output
    val changesVolume: Boolean get() = target != before.current
    val percentage: Int
        get() {
            val span = before.maximum.toLong() - before.minimum
            return (((target.toLong() - before.minimum) * 100L + span / 2L) / span).toInt()
        }

    fun writeIfNeeded(write: (Int) -> Unit) {
        if (changesVolume) write(target)
    }

    fun confirm(current: MediaVolumeState, deadlineReached: Boolean): MediaVolumeConfirmation = when {
        !current.valid || !current.canSetAbsolute || !before.sameOutput(current) ->
            MediaVolumeConfirmation.OUTPUT_CHANGED
        current.current == target -> MediaVolumeConfirmation.CONFIRMED
        deadlineReached -> MediaVolumeConfirmation.NOT_CONFIRMED
        else -> MediaVolumeConfirmation.WAITING
    }

    companion object {
        fun create(state: MediaVolumeState, increase: Boolean): MediaVolumeAdjustment? {
            if (!state.valid || !state.canSetAbsolute) return null
            val span = state.maximum.toLong() - state.minimum
            val step = ((span + 5L) / 10L).coerceAtLeast(1L)
            val requested = state.current.toLong() + if (increase) step else -step
            return MediaVolumeAdjustment(
                state,
                requested.coerceIn(state.minimum.toLong(), state.maximum.toLong()).toInt()
            )
        }
    }
}
