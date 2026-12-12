package com.praveen.ridernotes.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualUploadPolicyTest {
    @Test
    fun uploadAuthorizationExpiresEvenIfThePhoneReconnects() {
        val queuedAt = 1_000L
        assertFalse(ManualUploadPolicy.queueExpired(queuedAt, 60_999L))
        assertTrue(ManualUploadPolicy.queueExpired(queuedAt, 61_000L))
        assertEquals(ManualUploadPolicy.QUEUE_TIMEOUT, ManualUploadPolicy.startProblem(0, queuedAt, 61_000L, null))
    }

    @Test
    fun aStoppedJobDoesNotRetryWithoutAnotherTap() {
        assertNull(ManualUploadPolicy.startProblem(0, 1_000L, 2_000L, null))
        assertEquals(ManualUploadPolicy.INTERRUPTED, ManualUploadPolicy.startProblem(1, 1_000L, 2_000L, null))
        assertEquals("Offline", ManualUploadPolicy.startProblem(1, 1_000L, 62_000L, "Offline"))
        assertTrue(ManualUploadPolicy.queueExpired(1_000L, 500L))
    }

    @Test
    fun uploadLeftRunningByAnEarlierProcessExpiresImmediately() {
        assertNull(ManualUploadPolicy.expirationProblem(1_000L, 2_000L, orphanedUpload = false))
        assertEquals(
            ManualUploadPolicy.INTERRUPTED,
            ManualUploadPolicy.expirationProblem(1_000L, 2_000L, orphanedUpload = true)
        )
    }

    @Test
    fun quotaRetriesBackOffAndRequireARecordedDeadline() {
        val minutes = 60_000L
        assertEquals(30 * minutes, ManualUploadPolicy.quotaRetryDelayMs(0))
        assertEquals(60 * minutes, ManualUploadPolicy.quotaRetryDelayMs(1))
        assertEquals(120 * minutes, ManualUploadPolicy.quotaRetryDelayMs(2))
        assertEquals(240 * minutes, ManualUploadPolicy.quotaRetryDelayMs(99))
        assertFalse(ManualUploadPolicy.quotaRetryDue(0, 60_000))
        assertFalse(ManualUploadPolicy.quotaRetryDue(60_000, 59_999))
        assertTrue(ManualUploadPolicy.quotaRetryDue(60_000, 60_000))
    }
}
