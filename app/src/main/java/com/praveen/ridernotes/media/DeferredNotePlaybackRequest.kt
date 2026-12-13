package com.praveen.ridernotes.media

import com.praveen.ridernotes.recording.ControlLease
import com.praveen.ridernotes.recording.ControlOperation
import com.praveen.ridernotes.recording.ControlOwner
import com.praveen.ridernotes.recording.ControlPhase
import com.praveen.ridernotes.recording.ControlState

/** A download may finish later, but its original Play request cannot cross another operation. */
internal data class DeferredNotePlaybackRequest(val generation: Long, val ownerRevision: Long) {
    fun canRequestPlayback(currentGeneration: Long, state: ControlState): Boolean =
        generation == currentGeneration && state.lease == null && state.revision == ownerRevision

    fun matchesAdmission(currentGeneration: Long, state: ControlState, lease: ControlLease): Boolean =
        generation == currentGeneration && lease.owner == ControlOwner.MANUAL &&
            state.lease == lease && state.operation == ControlOperation.PLAYBACK &&
            state.phase == ControlPhase.ACCEPTED && state.revision == ownerRevision + 1L
}
