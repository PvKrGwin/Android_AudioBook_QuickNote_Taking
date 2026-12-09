package com.praveen.ridernotes.cloud

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadCompletionSignalTest {
    @Test
    fun completionReachesOneActiveListenerWithoutReplayingEarlierUploads() = runBlocking {
        CloudSyncManager.reportUploadCompletion()
        val first = async(start = CoroutineStart.UNDISPATCHED) { CloudSyncManager.completedUploads.first() }
        val second = async(start = CoroutineStart.UNDISPATCHED) { CloudSyncManager.completedUploads.first() }
        try {
            assertFalse(first.isCompleted || second.isCompleted)
            CloudSyncManager.reportUploadCompletion()
            withTimeout(1_000L) {
                select<Unit> {
                    first.onAwait { }
                    second.onAwait { }
                }
            }
            assertTrue(first.isCompleted.xor(second.isCompleted))
        } finally {
            first.cancel()
            second.cancel()
        }
    }
}
