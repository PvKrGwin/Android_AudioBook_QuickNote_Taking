package com.praveen.ridernotes.recording

/**
 * Chooses idle wake input without owning the microphone, media, or session clock.
 * The service supplies elapsed-time observations fenced to its current session,
 * finishes accepted work before ordinary exits, and handles calls immediately.
 */
internal class HandsFreePocketListeningPolicy {
    enum class WakeMode { PHONE, BLUETOOTH }

    enum class ExitReason {
        MEDIA_NOT_QUIET,
        BLUETOOTH_UNAVAILABLE,
        CALL,
        PLAY_FROM_POCKET
    }

    data class State(
        val wakeMode: WakeMode = WakeMode.PHONE,
        val exitReason: ExitReason? = null
    ) {
        val shouldEnd: Boolean get() = exitReason != null
    }

    var state = State()
        private set

    private var sourcesInitialized = false
    private var bluetoothQuietSinceMs: Long? = null

    /**
     * null pocket means no confirmed sensor result; it cannot start Bluetooth
     * listening or prove that a previously pocketed phone has been taken out.
     * null Bluetooth/media evidence cannot authorize pocket Bluetooth listening.
     *
     * sourcesReady=false permits the service's bounded initial observation grace.
     * It cannot grant a second grace after initialized sources become unavailable.
     * mediaQuietSinceMs must stay unchanged throughout one confirmed quiet interval.
     */
    fun observe(
        enabled: Boolean,
        pocket: Boolean?,
        bluetoothAvailable: Boolean?,
        mediaQuietSinceMs: Long?,
        mediaActive: Boolean?,
        callActive: Boolean,
        nowMs: Long,
        sourcesReady: Boolean = true
    ): State {
        // A call ends every hands-free mode, even during startup or with the
        // optional pocket setting off. It also supersedes an ordinary queued exit.
        if (callActive) return commitExit(ExitReason.CALL)
        if (state.shouldEnd) return state
        if (sourcesReady) sourcesInitialized = true
        if (!enabled) return usePhone()
        if (!sourcesInitialized) return state

        val bluetoothReady = sourcesReady && bluetoothAvailable == true
        val quiet = sourcesReady && mediaActive == false && mediaQuietSinceMs != null &&
            mediaQuietSinceMs >= 0L && nowMs >= mediaQuietSinceMs &&
            nowMs - mediaQuietSinceMs > MEDIA_QUIET_MS

        // Check the previous mode before accepting removal from a pocket. A
        // simultaneous media/route loss must not escape through a phone switch.
        if (state.wakeMode == WakeMode.BLUETOOTH) {
            if (!bluetoothReady) return commitExit(ExitReason.BLUETOOTH_UNAVAILABLE)
            if (!quiet || mediaQuietSinceMs != bluetoothQuietSinceMs) {
                // A new quiet interval means activity or unknown evidence occurred
                // between observations, even if it is already quiet again now.
                return commitExit(ExitReason.MEDIA_NOT_QUIET)
            }
        }

        if (pocket == false) return usePhone()
        if (pocket == null) return state
        if (!bluetoothReady) return commitExit(ExitReason.BLUETOOTH_UNAVAILABLE)
        if (!quiet) return commitExit(ExitReason.MEDIA_NOT_QUIET)

        bluetoothQuietSinceMs = mediaQuietSinceMs
        state = State(WakeMode.BLUETOOTH)
        return state
    }

    /**
     * Call only after Play/Resume/Continue succeeds. For asynchronous commands,
     * pass the mode captured at command admission: removal from the pocket while
     * Play completes cannot cancel that command's required hands-free exit.
     */
    fun requestPlayExit(fromPocketBluetooth: Boolean = state.wakeMode == WakeMode.BLUETOOTH): State =
        if (fromPocketBluetooth) commitExit(ExitReason.PLAY_FROM_POCKET) else state

    /** Only session start/cleanup resets a committed exit or its source history. */
    fun reset() {
        state = State()
        sourcesInitialized = false
        bluetoothQuietSinceMs = null
    }

    private fun usePhone(): State {
        bluetoothQuietSinceMs = null
        state = State(WakeMode.PHONE)
        return state
    }

    private fun commitExit(reason: ExitReason): State {
        if (!state.shouldEnd || reason == ExitReason.CALL) {
            // The last mode is diagnostic only after shouldEnd. The service must
            // handle the terminal reason before applying any requested wake mode.
            state = state.copy(exitReason = reason)
        }
        return state
    }

    companion object {
        const val MEDIA_QUIET_MS = 3_000L
    }
}
