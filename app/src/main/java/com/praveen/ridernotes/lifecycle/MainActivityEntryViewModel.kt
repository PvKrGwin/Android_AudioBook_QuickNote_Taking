package com.praveen.ridernotes.lifecycle

import androidx.lifecycle.ViewModel

/** Retained only across configuration replacement of the same activity. */
internal class MainActivityEntryViewModel : ViewModel() {
    val policy = ForegroundEntryPolicy()
}

/** Distinguishes opening the app from remaining on its already-visible screen. */
internal class ForegroundEntryPolicy {
    private var started = false
    private var nextStartAlreadyHandled = false

    fun onStarted(): Boolean {
        if (started) return false
        started = true
        val shouldHandleEntry = !nextStartAlreadyHandled
        nextStartAlreadyHandled = false
        return shouldHandleEntry
    }

    fun onStopped(changingConfigurations: Boolean) {
        if (!started) return
        started = false
        // A retained ViewModel follows the configuration replacement. A normal
        // stop must instead make the next foreground start a fresh entry.
        nextStartAlreadyHandled = changingConfigurations
    }

    fun onExplicitOpenIntent() {
        // onNewIntent can precede onStart when bringing a stopped activity back.
        // Its caller handles the entry now, so the following start must not do it again.
        if (!started) nextStartAlreadyHandled = true
    }
}
