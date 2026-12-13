package com.praveen.ridernotes.media

import android.media.session.PlaybackState
import com.praveen.ridernotes.media.MediaControlGateway.VoiceRewindAction
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceRewindTest {
    private val seek = PlaybackState.ACTION_SEEK_TO
    private val rewind = PlaybackState.ACTION_REWIND

    @Test
    fun knownPositionAndSeekCapabilityTakePrecedence() {
        assertEquals(VoiceRewindAction.SEEK, MediaControlGateway.voiceRewindAction(82_000L, seek or rewind))
    }

    @Test
    fun explicitSecondsNeverFallBackToAPlayerDefaultRewind() {
        assertEquals(VoiceRewindAction.UNSUPPORTED, MediaControlGateway.voiceRewindAction(-1L, seek or rewind))
        assertEquals(VoiceRewindAction.UNSUPPORTED, MediaControlGateway.voiceRewindAction(72_000L, rewind))
        assertEquals(VoiceRewindAction.UNSUPPORTED, MediaControlGateway.voiceRewindAction(-1L, seek))
        assertEquals(
            VoiceRewindAction.UNSUPPORTED,
            MediaControlGateway.voiceRewindAction(72_000L, PlaybackState.ACTION_SKIP_TO_PREVIOUS)
        )
    }
}
