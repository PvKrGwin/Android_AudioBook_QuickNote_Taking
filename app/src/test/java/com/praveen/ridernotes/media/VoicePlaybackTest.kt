package com.praveen.ridernotes.media

import android.media.session.PlaybackState
import com.praveen.ridernotes.media.MediaControlGateway.HandsFreeNoteRoute
import com.praveen.ridernotes.media.MediaControlGateway.VoiceMediaItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePlaybackTest {
    @Test
    fun neitherNoteRouteRestartsAStoppedPlayerOrInterruptsAnotherOne() {
        for (route in HandsFreeNoteRoute.entries) {
            assertTrue(route.shouldRestore(PlaybackState.STATE_PAUSED, local = true, anotherPlaying = false))
            assertFalse(route.shouldRestore(PlaybackState.STATE_PAUSED, local = true, anotherPlaying = true))
            for (state in listOf(null, PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING,
                    PlaybackState.STATE_CONNECTING, PlaybackState.STATE_STOPPED, PlaybackState.STATE_ERROR)) {
                assertFalse(route.shouldRestore(state, local = true, anotherPlaying = false))
            }
        }
    }

    @Test
    fun onlyAConfirmedSpeakerTurnRequiresLocalSpeakerPlayback() {
        assertFalse(HandsFreeNoteRoute.PHONE_SPEAKER.acceptsOutput(local = false))
        assertTrue(HandsFreeNoteRoute.OTHER.acceptsOutput(local = false))
        assertFalse(HandsFreeNoteRoute.PHONE_SPEAKER.shouldRestore(PlaybackState.STATE_PAUSED, false, false))
        assertTrue(HandsFreeNoteRoute.OTHER.shouldRestore(PlaybackState.STATE_PAUSED, false, false))
    }

    @Test
    fun stableIdentitySurvivesADisplayLabelChange() {
        val item = VoiceMediaItem("book-1", 12L, "Book", "Chapter title")
        assertTrue(item.matches(item.copy(subtitle = "Paused")))
        assertFalse(item.matches(item.copy(itemId = "book-2")))
        assertFalse(item.matches(item.copy(queueId = 13L)))
    }

    @Test
    fun labelsCanIdentifyMediaWithoutStableIds() {
        val item = VoiceMediaItem(null, null, "Episode", "Season 1")
        assertTrue(item.matches(item.copy()))
        assertFalse(item.matches(item.copy(title = "Next episode")))
    }

    @Test
    fun toggleOnlyPlayersNeedAnUnambiguousState() {
        val toggle = PlaybackState.ACTION_PLAY_PAUSE
        assertTrue(MediaControlGateway.canToggleVoicePlayback(PlaybackState.STATE_PAUSED, toggle, playing = true))
        assertTrue(MediaControlGateway.canToggleVoicePlayback(PlaybackState.STATE_PLAYING, toggle, playing = false))
        assertFalse(MediaControlGateway.canToggleVoicePlayback(PlaybackState.STATE_PAUSED, toggle, playing = false))
        assertFalse(MediaControlGateway.canToggleVoicePlayback(PlaybackState.STATE_BUFFERING, toggle, playing = false))
        assertFalse(MediaControlGateway.canToggleVoicePlayback(PlaybackState.STATE_CONNECTING, toggle, playing = false))
        assertFalse(MediaControlGateway.canToggleVoicePlayback(PlaybackState.STATE_PAUSED, 0L, playing = true))
    }

    @Test
    fun temporaryPauseRequiresAnIdentifiableItemAndAResumeAction() {
        val item = VoiceMediaItem("episode", 7L, "Episode", null)
        assertTrue(MediaControlGateway.canRestoreHandsFreeMedia(item, PlaybackState.ACTION_PLAY))
        assertTrue(MediaControlGateway.canRestoreHandsFreeMedia(item, PlaybackState.ACTION_PLAY_PAUSE))
        assertFalse(MediaControlGateway.canRestoreHandsFreeMedia(item, PlaybackState.ACTION_PAUSE))
        assertFalse(MediaControlGateway.canRestoreHandsFreeMedia(null, PlaybackState.ACTION_PLAY))
    }
}
