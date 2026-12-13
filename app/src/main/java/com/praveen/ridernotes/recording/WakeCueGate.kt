package com.praveen.ridernotes.recording

/** Main-thread one-shot arbitration between player completion, failure and the wake watchdog. */
internal class WakeCueGate {
    private var pendingGeneration: Long? = null

    fun begin(generation: Long) {
        pendingGeneration = generation
    }

    fun complete(generation: Long): Boolean {
        if (pendingGeneration != generation) return false
        pendingGeneration = null
        return true
    }

    fun cancel() {
        pendingGeneration = null
    }
}
