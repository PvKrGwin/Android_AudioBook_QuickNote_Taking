package com.praveen.ridernotes.media

internal enum class TimedSeekState { PLAYING, PAUSED, BUFFERING, CONNECTING, REWINDING, OTHER }

internal data class TimedSeekSnapshot(
    val positionMs: Long,
    val updatedAtMs: Long,
    val speed: Float,
    val state: TimedSeekState
) {
    fun estimatedPosition(nowMs: Long): Long? {
        if (positionMs < 0L || nowMs < 0L || updatedAtMs !in 0L..nowMs ||
            !speed.isFinite() || speed < 0f) return null
        return when (state) {
            TimedSeekState.PAUSED -> positionMs
            TimedSeekState.PLAYING -> {
                if (updatedAtMs == 0L) return null
                val estimated = positionMs.toDouble() + (nowMs - updatedAtMs).toDouble() * speed
                estimated.takeIf { it.isFinite() && it >= 0.0 && it < Long.MAX_VALUE.toDouble() }?.toLong()
            }
            else -> null
        }
    }
}

internal enum class TimedSeekOutcome { CONFIRMED, WAITING, NOT_CONFIRMED }

internal data class TimedSeekAssessment(val outcome: TimedSeekOutcome, val reason: String)

/** An absolute destination captured once, before an acknowledgement can move the anchor. */
internal class TimedSeekPlan private constructor(
    val seconds: Int,
    val startingSnapshot: TimedSeekSnapshot,
    val startingEstimatedPositionMs: Long,
    val targetPositionMs: Long,
    val preparedAtMs: Long
) {
    val startingReportedPositionMs: Long get() = startingSnapshot.positionMs
    val clampedToStart: Boolean get() = startingEstimatedPositionMs < seconds * 1_000L
    private var attempted = false

    /** A replay of this request cannot issue another seek, even after dispatch failed. */
    @Synchronized
    fun beginAttempt(beforeDispatch: TimedSeekSnapshot, nowMs: Long): TimedSeekAttempt? {
        if (attempted) return null
        attempted = true
        if (nowMs < preparedAtMs || beforeDispatch.estimatedPosition(nowMs) == null) return null
        return TimedSeekAttempt(this, beforeDispatch, nowMs)
    }

    companion object {
        fun create(seconds: Int, starting: TimedSeekSnapshot, nowMs: Long): TimedSeekPlan? {
            if (seconds !in 10..60 || seconds % 10 != 0) return null
            val position = starting.estimatedPosition(nowMs) ?: return null
            return TimedSeekPlan(seconds, starting, position, (position - seconds * 1_000L).coerceAtLeast(0L), nowMs)
        }
    }
}

internal class TimedSeekAttempt internal constructor(
    val plan: TimedSeekPlan,
    val beforeDispatch: TimedSeekSnapshot,
    val dispatchedAtMs: Long
) {
    private var dispatched = false

    @Synchronized
    fun dispatchOnce(send: (Long) -> Unit): Boolean {
        if (dispatched) return false
        dispatched = true
        send(plan.targetPositionMs)
        return true
    }

    fun confirm(observed: TimedSeekSnapshot, nowMs: Long): TimedSeekAssessment {
        val elapsed = nowMs - dispatchedAtMs
        fun unconfirmed(reason: String) = TimedSeekAssessment(
            if (elapsed >= CONFIRMATION_TIMEOUT_MS || elapsed < 0L) TimedSeekOutcome.NOT_CONFIRMED
            else TimedSeekOutcome.WAITING,
            reason
        )
        if (!dispatched) return unconfirmed("seek not dispatched")
        if (elapsed < 0L || elapsed > CONFIRMATION_TIMEOUT_MS) return unconfirmed("confirmation deadline passed")
        if (observed.estimatedPosition(nowMs) == null) return unconfirmed("position is unknown or not stable")

        // A paused or unchanged pre-seek snapshot must not confirm a new command.
        // A changed position in the same millisecond is still a new report.
        val fresh = observed.updatedAtMs > 0L && observed.updatedAtMs >= dispatchedAtMs &&
            (observed.updatedAtMs > beforeDispatch.updatedAtMs ||
                (observed.updatedAtMs == beforeDispatch.updatedAtMs && observed.positionMs != beforeDispatch.positionMs))
        if (!fresh) return unconfirmed("waiting for a post-seek position report")
        if (observed.positionMs == beforeDispatch.positionMs && observed.positionMs != plan.targetPositionMs) {
            return unconfirmed("the player refreshed its timestamp without moving to the target")
        }

        val speedBefore = if (beforeDispatch.state == TimedSeekState.PLAYING) beforeDispatch.speed else 0f
        val speedAfter = if (observed.state == TimedSeekState.PLAYING) observed.speed else 0f
        // The player may have advanced between processing seekTo and publishing its
        // first report. Cap that allowance so a wrong default jump cannot pass as a
        // long seek merely because a provider publishes an unusual playback speed.
        val progression = ((observed.updatedAtMs - dispatchedAtMs).toDouble() * maxOf(speedBefore, speedAfter))
            .coerceIn(0.0, MAX_CONFIRMATION_PROGRESS_MS.toDouble())
        val error = observed.positionMs.toDouble() - plan.targetPositionMs.toDouble()
        return if (error >= -POSITION_TOLERANCE_MS && error <= POSITION_TOLERANCE_MS + progression) {
            TimedSeekAssessment(TimedSeekOutcome.CONFIRMED, "fresh position matches the absolute target")
        } else unconfirmed("reported position does not match the absolute target")
    }

    companion object {
        const val CONFIRMATION_TIMEOUT_MS = 2_000L
        const val POSITION_TOLERANCE_MS = 1_000.0
        const val MAX_CONFIRMATION_PROGRESS_MS = 4_000L
    }
}
