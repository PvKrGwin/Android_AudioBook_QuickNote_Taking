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

/**
 * Unlike a single capture window, the whole wake turn expires even while its
 * retry/question cue is playing. A promoted command owns a separate lifetime.
 */
internal fun canExpireHandsFreeTurn(
    control: ControlState,
    turn: HandsFreeCommandTurn.Turn,
    currentTurn: HandsFreeCommandTurn.Turn?,
    nowMs: Long,
    captureClosed: Boolean
): Boolean = !captureClosed && turn === currentTurn && nowMs >= turn.deadlineMs &&
    turn.lease.owner == ControlOwner.HANDS_FREE && control.lease == turn.lease &&
    control.operation == ControlOperation.INPUT && control.phase == ControlPhase.ACCEPTED
