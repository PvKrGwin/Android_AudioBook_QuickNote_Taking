package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceCommand

/** Preserve an admitted recording Exit across PCM-to-main stop/save callbacks. */
internal class RecordingExitRequest {
    private var boundLease: ControlLease? = null
    private var exitRequested = false

    @Synchronized
    fun bind(lease: ControlLease) {
        if (boundLease == lease) return
        boundLease = lease
        exitRequested = false
    }

    @Synchronized
    fun request(lease: ControlLease): Boolean {
        if (boundLease != lease || lease.owner != ControlOwner.HANDS_FREE) return false
        exitRequested = true
        return true
    }

    @Synchronized
    fun commandFor(lease: ControlLease, fallback: VoiceCommand?): VoiceCommand? =
        if (boundLease == lease && exitRequested) VoiceCommand.ExitHandsFree else fallback

    @Synchronized
    fun clear(lease: ControlLease): Boolean {
        if (boundLease != lease) return false
        boundLease = null
        exitRequested = false
        return true
    }
}
