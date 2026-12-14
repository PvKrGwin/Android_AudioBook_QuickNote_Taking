package com.praveen.ridernotes.recording

/**
 * One session's exit intent. Sensor recovery cannot cancel a confirmed pocket
 * exit while a command, recording, microphone handoff, or announcement finishes.
 * The service fences observations by session identity and resets only at session
 * start/cleanup; this policy never starts or extends a listening session.
 */
internal class HandsFreePocketExitPolicy {
    var pending = false
        private set

    fun observe(pocketDetected: Boolean) {
        if (pocketDetected) pending = true
    }

    fun reset() {
        pending = false
    }
}
