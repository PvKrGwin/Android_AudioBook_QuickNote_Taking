package com.praveen.ridernotes.recording

/**
 * Only the real command deadline owns the suspension announcement. Cancellation,
 * cue setup, a completed command, or another input owner must stay silent.
 */
internal fun canAnnounceHandsFreeTimeout(
    control: ControlState,
    lease: ControlLease,
    expectedGeneration: Long,
    currentGeneration: Long,
    deadlineMs: Long,
    nowMs: Long,
    capturePaused: Boolean,
    captureClosed: Boolean,
    commandWindowOpen: Boolean
): Boolean = !captureClosed && !capturePaused && commandWindowOpen &&
    expectedGeneration == currentGeneration && deadlineMs > 0L && nowMs >= deadlineMs &&
    lease.owner == ControlOwner.HANDS_FREE && control.lease == lease &&
    control.operation == ControlOperation.INPUT && control.phase == ControlPhase.ACCEPTED
