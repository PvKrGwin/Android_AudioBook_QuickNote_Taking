package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class HandsFreeRecordingLimitTest {
    private val lease = ControlLease("first-recording", ControlOwner.HANDS_FREE)

    @Test fun startsAtActualMicrophoneTimeAndExpiresAtExactlySixMinutes() {
        val limit = HandsFreeRecordingLimit()
        val deadline = checkNotNull(limit.onMicrophoneStarted(lease, true, 12_500L))
        assertEquals(12_500L, deadline.microphoneStartedAtElapsedMs)
        assertEquals(372_500L, deadline.expiresAtElapsedMs)
        assertEquals(360_000L, limit.remaining(deadline, lease, true, false, 12_500L))
        assertEquals(1L, limit.remaining(deadline, lease, true, false, 372_499L))
        assertEquals(0L, limit.remaining(deadline, lease, true, false, 372_500L))
        assertEquals(0L, limit.remaining(deadline, lease, true, false, 373_000L))
    }

    @Test fun repeatedCallbacksCannotMoveTheOriginalDeadline() {
        val limit = HandsFreeRecordingLimit()
        val first = checkNotNull(limit.onMicrophoneStarted(lease, true, 1_000L))
        assertSame(first, limit.onMicrophoneStarted(lease, true, 100_000L))
        assertEquals(1L, limit.remaining(first, lease, true, false, 360_999L))
        assertEquals(0L, limit.remaining(first, lease, true, false, 361_000L))
        // A look-alike deadline is not the callback that owns this recording.
        assertNull(limit.remaining(first.copy(), lease, true, false, 361_000L))
    }

    @Test fun wakeSessionEndingDoesNotEraseAnAlreadyRunningNoteDeadline() {
        val limit = HandsFreeRecordingLimit()
        val microphoneStart = HandsFreeSessionLifetime.DURATION_MS - 60_000L
        val deadline = checkNotNull(limit.onMicrophoneStarted(lease, true, microphoneStart))
        // The separate wake session reaches its two-hour limit one minute into
        // this note. Its recording still has five minutes before automatic save.
        assertEquals(300_000L, limit.remaining(deadline, lease, true, false, HandsFreeSessionLifetime.DURATION_MS))
        assertEquals(0L, limit.remaining(deadline, lease, true, false, microphoneStart + 360_000L))
    }

    @Test fun stopFailureOrCleanupMakesAllOldCallbacksHarmless() {
        val limit = HandsFreeRecordingLimit()
        val deadline = checkNotNull(limit.onMicrophoneStarted(lease, true, 1_000L))
        assertNull(limit.remaining(deadline, lease, false, false, 361_000L))
        assertNull(limit.remaining(deadline, lease, true, true, 361_000L))
        limit.cancel()
        assertNull(limit.activeDeadline)
        assertNull(limit.remaining(deadline, lease, true, false, 361_000L))
    }

    @Test fun oldTimerCannotStopANewerNoteEvenAfterItsOwnDeadline() {
        val limit = HandsFreeRecordingLimit()
        val old = checkNotNull(limit.onMicrophoneStarted(lease, true, 1_000L))
        limit.cancel()
        val nextLease = ControlLease("second-recording", ControlOwner.HANDS_FREE)
        val next = checkNotNull(limit.onMicrophoneStarted(nextLease, true, 200_000L))
        assertNull(limit.remaining(old, nextLease, true, false, 361_000L))
        assertNull(limit.remaining(old, lease, true, false, 361_000L))
        assertNull(limit.remaining(next, lease, true, false, 560_000L))
        assertEquals(199_000L, limit.remaining(next, nextLease, true, false, 361_000L))
        assertEquals(0L, limit.remaining(next, nextLease, true, false, 560_000L))
    }

    @Test fun standardButtonManualTopicAndNonHandsFreeVoiceModesKeepTheirExistingLimits() {
        val limit = HandsFreeRecordingLimit()
        for (owner in ControlOwner.entries) {
            val anotherLease = ControlLease("recording-$owner", owner)
            assertNull(limit.onMicrophoneStarted(anotherLease, false, 1_000L))
            assertNull(limit.activeDeadline)
            if (owner != ControlOwner.HANDS_FREE) {
                assertNull(limit.onMicrophoneStarted(anotherLease, true, 1_000L))
                assertNull(limit.activeDeadline)
            }
        }
        val old = checkNotNull(limit.onMicrophoneStarted(lease, true, 1_000L))
        assertNull(limit.onMicrophoneStarted(ControlLease("manual", ControlOwner.MANUAL), false, 2_000L))
        assertNull(limit.remaining(old, lease, true, false, 361_000L))
        assertNull(limit.onMicrophoneStarted(lease, true, -1L))
    }
}
