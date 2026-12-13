package com.praveen.ridernotes.media

import com.praveen.ridernotes.recording.ControlOperation
import com.praveen.ridernotes.recording.ControlOwner
import com.praveen.ridernotes.recording.ControlStateMachine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeferredNotePlaybackRequestTest {
    @Test
    fun unchangedRequestCanAcquirePlaybackAfterDownloadWithoutHoldingNetworkLease() {
        val ownership = ControlStateMachine()
        val request = DeferredNotePlaybackRequest(generation = 1L, ownerRevision = ownership.snapshot.revision)
        assertTrue(request.canRequestPlayback(1L, ownership.snapshot))

        val playback = checkNotNull(ownership.tryAcquire(ControlOwner.MANUAL, ControlOperation.PLAYBACK))
        assertTrue(request.matchesAdmission(1L, ownership.snapshot, playback))
    }

    @Test
    fun aCompletedInterveningOperationStillInvalidatesOldAutoPlay() {
        for (owner in ControlOwner.values()) {
            val ownership = ControlStateMachine()
            val request = DeferredNotePlaybackRequest(1L, ownership.snapshot.revision)
            val other = checkNotNull(ownership.tryAcquire(owner, ControlOperation.RECORDING))
            assertFalse(request.canRequestPlayback(1L, ownership.snapshot))
            ownership.release(other)
            assertFalse(request.canRequestPlayback(1L, ownership.snapshot))
        }
    }

    @Test
    fun anOperationBetweenReadinessCheckAndAdmissionCannotBeMissed() {
        val ownership = ControlStateMachine()
        val request = DeferredNotePlaybackRequest(1L, ownership.snapshot.revision)
        assertTrue(request.canRequestPlayback(1L, ownership.snapshot))
        val voice = checkNotNull(ownership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        ownership.release(voice)

        val playback = checkNotNull(ownership.tryAcquire(ControlOwner.MANUAL, ControlOperation.PLAYBACK))
        assertFalse(request.matchesAdmission(1L, ownership.snapshot, playback))
    }

    @Test
    fun supersededOrCancelledRequestCannotAutoPlayEvenIfOwnershipStayedIdle() {
        val ownership = ControlStateMachine()
        val request = DeferredNotePlaybackRequest(1L, ownership.snapshot.revision)
        assertFalse(request.canRequestPlayback(2L, ownership.snapshot))
        val playback = checkNotNull(ownership.tryAcquire(ControlOwner.MANUAL, ControlOperation.PLAYBACK))
        assertFalse(request.matchesAdmission(2L, ownership.snapshot, playback))
    }

    @Test
    fun admissionMustBeForManualPlaybackAndTheExactLease() {
        val ownership = ControlStateMachine()
        val request = DeferredNotePlaybackRequest(1L, ownership.snapshot.revision)
        val recording = checkNotNull(ownership.tryAcquire(ControlOwner.MANUAL, ControlOperation.RECORDING))
        assertFalse(request.matchesAdmission(1L, ownership.snapshot, recording))
        ownership.release(recording)
        val nextRequest = DeferredNotePlaybackRequest(1L, ownership.snapshot.revision)
        val voice = checkNotNull(ownership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.PLAYBACK))
        assertFalse(nextRequest.matchesAdmission(1L, ownership.snapshot, voice))
        assertFalse(nextRequest.matchesAdmission(1L, ownership.snapshot, recording))
    }
}
