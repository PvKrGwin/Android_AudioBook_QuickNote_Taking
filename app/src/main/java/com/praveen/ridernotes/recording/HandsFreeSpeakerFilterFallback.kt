package com.praveen.ridernotes.recording

/** One unfiltered retry per capture; route changes must reuse the same instance. */
internal class HandsFreeSpeakerFilterFallback {
    var disabled: Boolean = false
        private set

    /** Call only when native recording fails to start after effect attachment. */
    fun onStartFailure(filtersAttached: Boolean): Boolean {
        if (disabled || !filtersAttached) return false
        disabled = true
        return true
    }
}
