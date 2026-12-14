package com.praveen.ridernotes.transcription

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptionQueuePolicyTest {
    private fun eligible(
        status: String?,
        textOnly: Boolean = false,
        localAudioBytes: Long = 4096L,
        origin: String? = "WINDOWS_PC",
        pcOnly: Boolean = true,
        locked: Boolean = false
    ) = TranscriptionQueuePolicy.canResume(status, textOnly, localAudioBytes, origin, pcOnly, locked)

    @Test
    fun importedPendingQueuedAndInterruptedRecordingsAreRecoverable() {
        listOf("PENDING", "QUEUED", "TRANSCRIBING").forEach {
            assertTrue(it, eligible(it))
        }
    }

    @Test
    fun terminalAndUserPausedJobsAreNotAutomaticallyRestarted() {
        listOf("COMPLETED", "PAUSED", "FAILED", "TIMED_OUT", "MODEL_REQUIRED",
            "SCRIB_NOT_ENABLED", "NO_SPEECH", "NOT_REQUESTED", null).forEach {
            assertFalse(eligible(it))
        }
    }

    @Test
    fun textOnlyMissingAudioAndUnresolvedCloudChangesAreExcluded() {
        assertFalse(eligible("PENDING", textOnly = true))
        assertFalse(eligible("QUEUED", localAudioBytes = 0L))
        assertFalse(eligible("TRANSCRIBING", locked = true))
    }

    @Test
    fun normalRefreshResumesPcNotesAndFullResumeAlsoIncludesMobileNotes() {
        assertFalse(eligible("PENDING", origin = "ANDROID_PHONE", pcOnly = true))
        assertTrue(eligible("PENDING", origin = "ANDROID_PHONE", pcOnly = false))
    }

    @Test
    fun automaticConnectionRecoveryIsBoundedToOneRetry() {
        assertEquals(30_000L, TranscriptionQueuePolicy.CONNECTION_TIMEOUT_MS)
        assertTrue(TranscriptionQueuePolicy.canRetryConnection(0))
        assertFalse(TranscriptionQueuePolicy.canRetryConnection(1))
        assertFalse(TranscriptionQueuePolicy.canRetryConnection(2))
    }

    @Test
    fun batchRetriesFailuresAndApprovedSetupWithoutRestartingPausedOrCompletedNotes() {
        listOf("PENDING", "QUEUED", "TRANSCRIBING", "FAILED", "TIMED_OUT", "SCRIB_NOT_ENABLED").forEach {
            assertTrue(it, TranscriptionQueuePolicy.isBatchCandidate(it, manual = false))
            assertTrue(it, TranscriptionQueuePolicy.isBatchCandidate(it, manual = true))
        }
        listOf("PAUSED", "COMPLETED", "NOT_REQUESTED", "NOT_STARTED", "UNKNOWN", null).forEach {
            assertFalse(TranscriptionQueuePolicy.isBatchCandidate(it, manual = false))
            assertFalse(TranscriptionQueuePolicy.isBatchCandidate(it, manual = true))
        }
    }

    @Test
    fun missingModelAndNoSpeechRequireAnExplicitBatchRequest() {
        listOf("MODEL_REQUIRED", "NO_SPEECH").forEach {
            assertFalse(TranscriptionQueuePolicy.isBatchCandidate(it, manual = false))
            assertTrue(it, TranscriptionQueuePolicy.isBatchCandidate(it, manual = true))
        }
        assertTrue(TranscriptionQueuePolicy.needsSetup("MODEL_REQUIRED"))
        assertTrue(TranscriptionQueuePolicy.needsSetup("SCRIB_NOT_ENABLED"))
        assertFalse(TranscriptionQueuePolicy.isFailed("MODEL_REQUIRED"))
        assertFalse(TranscriptionQueuePolicy.isFailed("NO_SPEECH"))
        assertTrue(TranscriptionQueuePolicy.isFailed("FAILED"))
        assertTrue(TranscriptionQueuePolicy.isFailed("TIMED_OUT"))
    }

    @Test
    fun disablingAutomaticRetriesStillProcessesLocallyAvailablePendingNotes() {
        listOf("PENDING", "QUEUED", "TRANSCRIBING", "SCRIB_NOT_ENABLED").forEach {
            assertTrue(it, TranscriptionQueuePolicy.isAutomaticCandidate(it, false, true))
            assertFalse(TranscriptionQueuePolicy.isAutomaticCandidate(it, false, false))
            assertTrue(it, TranscriptionQueuePolicy.isAutomaticCandidate(it, true, false))
        }
        listOf("FAILED", "TIMED_OUT").forEach {
            assertFalse(TranscriptionQueuePolicy.isAutomaticCandidate(it, false, true))
            assertFalse(TranscriptionQueuePolicy.isAutomaticCandidate(it, false, false))
            assertTrue(it, TranscriptionQueuePolicy.isAutomaticCandidate(it, true, true))
        }
        listOf("PAUSED", "COMPLETED", "MODEL_REQUIRED", "NO_SPEECH", null).forEach {
            assertFalse(TranscriptionQueuePolicy.isAutomaticCandidate(it, true, true))
        }
    }
}
