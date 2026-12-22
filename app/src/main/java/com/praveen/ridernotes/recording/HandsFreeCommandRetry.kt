package com.praveen.ridernotes.recording

/** A late rewind question must never reopen input after promotion or a different owner. */
internal fun canRetryHandsFreeCommand(
    control: ControlState,
    lease: ControlLease,
    capturePaused: Boolean,
    captureClosed: Boolean,
    windowActive: Boolean
): Boolean = !captureClosed && capturePaused && !windowActive &&
    lease.owner == ControlOwner.HANDS_FREE && control.lease == lease &&
    control.operation == ControlOperation.INPUT && control.phase == ControlPhase.ACCEPTED
