package com.praveen.ridernotes.media

import com.praveen.ridernotes.media.MediaControlGateway.IndividualPlayback
import com.praveen.ridernotes.media.MediaControlGateway.VoiceMediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IndividualPlaybackTest {
    @Test fun chimeFocusCannotEraseOriginalPlayingState() {
        assertEquals(IndividualPlayback.HOLD, MediaControlGateway.individualPlaybackPlan(
            wasPlaying = true, pendingSameItem = false, identified = true))
    }

    @Test fun leavePausedMediaPausedUnlessPreviousNoteStillOwesThisItemAResume() {
        assertEquals(IndividualPlayback.LEAVE_ALONE, MediaControlGateway.individualPlaybackPlan(
            wasPlaying = false, pendingSameItem = false, identified = true))
        assertEquals(IndividualPlayback.HOLD, MediaControlGateway.individualPlaybackPlan(
            wasPlaying = false, pendingSameItem = true, identified = true))
    }

    @Test fun doNotToggleOrRestoreUnknownPlayingItem() {
        assertEquals(IndividualPlayback.UNSAFE, MediaControlGateway.individualPlaybackPlan(
            wasPlaying = true, pendingSameItem = false, identified = false))
        assertEquals(IndividualPlayback.LEAVE_ALONE, MediaControlGateway.individualPlaybackPlan(
            wasPlaying = false, pendingSameItem = false, identified = false))
    }

    @Test fun samePlayerCannotSubstituteAnotherChapterOrQueueEntry() {
        val chapter = VoiceMediaItem("book/chapter-4", 51L, "Chapter", "Reader")
        assertTrue(chapter.matches(chapter.copy()))
        assertFalse(chapter.matches(chapter.copy(itemId = "book/chapter-5")))
        assertFalse(chapter.matches(chapter.copy(queueId = 52L)))
    }
}
