package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class HandsFreeRecordingInactivityTest {
    private val lease = ControlLease("dictation-one", ControlOwner.HANDS_FREE)
    private val quiet = RecordingSpeechActivity.NO_SPEECH

    @Test fun noSpeechStopsOnceAtFifteenSecondsFromMicrophoneStart() {
        val gate = HandsFreeRecordingInactivity()
        assertFalse(gate.accept(lease, 100_000L, quiet, true))
        gate.onMicrophoneStarted(lease, 5_000L)
        assertFalse(gate.accept(lease, 19_999L, quiet, true))
        assertTrue(gate.accept(lease, 20_000L, quiet, true))
        assertFalse(gate.accept(lease, 25_000L, quiet, true))
    }

    @Test fun onlyConfirmedSpeechRefreshesTheClock() {
        val gate = HandsFreeRecordingInactivity()
        gate.onMicrophoneStarted(lease, 0L)
        assertFalse(gate.accept(lease, 10_000L, RecordingSpeechActivity.SPEECH, true))
        assertFalse(gate.accept(lease, 24_999L, quiet, true))
        assertTrue(gate.accept(lease, 25_000L, quiet, true))
    }

    @Test fun tentativeOnsetProtectsANewWordButRejectedNoiseDoesNotBuyAnotherInterval() {
        val rejected = HandsFreeRecordingInactivity()
        rejected.onMicrophoneStarted(lease, 0L)
        assertFalse(rejected.accept(lease, 15_000L, RecordingSpeechActivity.POSSIBLE_SPEECH, true))
        assertTrue(rejected.accept(lease, 15_032L, quiet, true))

        val spoken = HandsFreeRecordingInactivity()
        spoken.onMicrophoneStarted(lease, 0L)
        assertFalse(spoken.accept(lease, 15_000L, RecordingSpeechActivity.POSSIBLE_SPEECH, true))
        assertFalse(spoken.accept(lease, 15_256L, RecordingSpeechActivity.SPEECH, true))
        assertFalse(spoken.accept(lease, 30_255L, quiet, true))
        assertTrue(spoken.accept(lease, 30_256L, quiet, true))
    }

    @Test fun repeatedTentativeNoiseCannotKeepRecordingOpenPastOneBoundedGrace() {
        val gate = HandsFreeRecordingInactivity()
        gate.onMicrophoneStarted(lease, 0L)
        val possible = RecordingSpeechActivity.POSSIBLE_SPEECH
        assertFalse(gate.accept(lease, 14_900L, possible, true))
        assertFalse(gate.accept(lease, 15_000L, possible, true))
        assertFalse(gate.accept(lease, 15_250L, possible, true))
        assertFalse(gate.accept(lease, 15_499L, possible, true))
        assertTrue(gate.accept(lease, 15_500L, possible, true))
        assertFalse(gate.accept(lease, 30_000L, possible, true))
    }

    @Test fun confirmedSpeechOrResumingDictationStartsANewTentativeGrace() {
        val gate = HandsFreeRecordingInactivity()
        gate.onMicrophoneStarted(lease, 0L)
        val possible = RecordingSpeechActivity.POSSIBLE_SPEECH
        assertFalse(gate.accept(lease, 15_000L, possible, true))
        assertFalse(gate.accept(lease, 15_400L, RecordingSpeechActivity.SPEECH, true))
        assertFalse(gate.accept(lease, 30_400L, possible, true))
        assertFalse(gate.accept(lease, 30_899L, possible, true))
        assertFalse(gate.accept(lease, 30_900L, quiet, false))
        assertFalse(gate.accept(lease, 40_000L, quiet, true))
        assertFalse(gate.accept(lease, 55_000L, possible, true))
        assertFalse(gate.accept(lease, 55_499L, possible, true))
        assertTrue(gate.accept(lease, 55_500L, possible, true))
    }

    @Test fun commandOrCueSuspendsAndDictationResumesWithAFreshInterval() {
        val gate = HandsFreeRecordingInactivity()
        gate.onMicrophoneStarted(lease, 0L)
        assertFalse(gate.accept(lease, 14_900L, quiet, false))
        assertFalse(gate.accept(lease, 40_000L, RecordingSpeechActivity.SPEECH, false))
        assertFalse(gate.accept(lease, 50_000L, quiet, true))
        assertFalse(gate.accept(lease, 64_999L, quiet, true))
        assertTrue(gate.accept(lease, 65_000L, quiet, true))
    }

    @Test fun failedVadNeverStopsThisNoteEvenIfLaterFramesLookQuiet() {
        val gate = HandsFreeRecordingInactivity()
        gate.onMicrophoneStarted(lease, 0L)
        assertFalse(gate.accept(lease, 14_999L, RecordingSpeechActivity.UNAVAILABLE, true))
        assertFalse(gate.accept(lease, 100_000L, quiet, true))
        gate.onMicrophoneStarted(lease, 100_000L)
        assertFalse(gate.accept(lease, 200_000L, quiet, true))
        val next = ControlLease("dictation-two", ControlOwner.HANDS_FREE)
        gate.onMicrophoneStarted(next, 200_000L)
        assertTrue(gate.accept(next, 215_000L, quiet, true))
    }

    @Test fun oldLeaseCanceledRecorderAndNonHandsFreeOwnersCannotStopANote() {
        val gate = HandsFreeRecordingInactivity()
        gate.onMicrophoneStarted(lease, 0L)
        gate.cancel()
        assertFalse(gate.accept(lease, 15_000L, quiet, true))
        val next = ControlLease("dictation-two", ControlOwner.HANDS_FREE)
        gate.onMicrophoneStarted(next, 20_000L)
        assertFalse(gate.accept(lease, 90_000L, quiet, true))
        assertFalse(gate.accept(next, 34_999L, quiet, true))
        assertTrue(gate.accept(next, 35_000L, quiet, true))
        for (owner in listOf(ControlOwner.MANUAL, ControlOwner.BLUETOOTH)) {
            val manual = ControlLease("manual-$owner", owner)
            gate.onMicrophoneStarted(manual, 0L)
            assertFalse(gate.accept(manual, 30_000L, quiet, true))
        }
    }

    @Test fun duplicateStartOrBackdatedFramesCannotExtendTheInterval() {
        val gate = HandsFreeRecordingInactivity()
        gate.onMicrophoneStarted(lease, 0L)
        assertFalse(gate.accept(lease, 14_000L, quiet, true))
        gate.onMicrophoneStarted(lease, 14_000L)
        assertFalse(gate.accept(lease, 10_000L, RecordingSpeechActivity.SPEECH, true))
        assertTrue(gate.accept(lease, 15_000L, quiet, true))
    }

    @Test fun anInterveningCommandCanWithdrawOnlyItsOwnPendingStop() {
        val gate = HandsFreeRecordingInactivity()
        val other = ControlLease("other-note", ControlOwner.HANDS_FREE)
        gate.onMicrophoneStarted(lease, 0L)
        assertFalse(gate.withdrawPendingStop(lease))
        assertTrue(gate.accept(lease, 15_000L, quiet, true))
        assertFalse(gate.withdrawPendingStop(other))
        assertTrue(gate.withdrawPendingStop(lease))
        assertFalse(gate.withdrawPendingStop(lease))
        assertFalse(gate.accept(lease, 30_000L, quiet, false))
        assertFalse(gate.accept(lease, 40_000L, quiet, true))
        assertFalse(gate.accept(lease, 54_999L, quiet, true))
        assertTrue(gate.accept(lease, 55_000L, quiet, true))
    }

    @Test fun withdrawalCannotRestartCanceledOrFailedMonitoring() {
        val canceled = HandsFreeRecordingInactivity()
        canceled.onMicrophoneStarted(lease, 0L)
        assertTrue(canceled.accept(lease, 15_000L, quiet, true))
        canceled.cancel()
        assertFalse(canceled.withdrawPendingStop(lease))
        assertFalse(canceled.accept(lease, 100_000L, quiet, true))

        val failed = HandsFreeRecordingInactivity()
        failed.onMicrophoneStarted(lease, 0L)
        assertFalse(failed.accept(lease, 1_000L, RecordingSpeechActivity.UNAVAILABLE, true))
        assertFalse(failed.withdrawPendingStop(lease))
        assertFalse(failed.accept(lease, 100_000L, quiet, true))
    }
}
