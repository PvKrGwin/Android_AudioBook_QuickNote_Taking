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
}
