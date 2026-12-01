package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.CloudStorageFailure
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CloudStorageFailureTest {
    @Test
    fun `provider storage quota survives a wrapped upload error`() {
        val drive = IOException("Upload failed", IOException("403 storageQuotaExceeded"))
        val oneDrive = IOException("Upload failed", IOException("507 quotaLimitReached"))
        assertTrue(CloudStorageFailure.isQuotaExceeded(drive))
        assertTrue(CloudStorageFailure.isQuotaExceeded(oneDrive))
        assertEquals(CloudStorageFailure.resolution, CloudStorageFailure.message(oneDrive))
    }

    @Test
    fun `local disk space and API rate limits do not look like cloud storage quota`() {
        assertFalse(CloudStorageFailure.isQuotaExceeded(IOException("ENOSPC: No space left on device")))
        assertFalse(CloudStorageFailure.isQuotaExceeded(IOException("403 userRateLimitExceeded")))
    }
}
