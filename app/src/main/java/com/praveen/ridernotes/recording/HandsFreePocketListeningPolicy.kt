package com.praveen.ridernotes.recording

/** One hands-free session. WAITING has no idle capture and does not reset session expiry. */
internal class HandsFreePocketListeningPolicy {
    enum class WakeMode { PHONE, WAITING, BLUETOOTH }
    enum class ExitReason { MEDIA_STARTED, BLUETOOTH_UNAVAILABLE, POCKET, CALL, PLAY_FROM_POCKET }

    data class State(
        val wakeMode: WakeMode = WakeMode.PHONE,
        val exitReason: ExitReason? = null
    ) {
        val shouldEnd: Boolean get() = exitReason != null
        val waiting: Boolean get() = !shouldEnd && wakeMode == WakeMode.WAITING
    }

    var state = State()
        private set

    /**
     * A null sensor observation neither proves removal nor admits a new microphone.
     * A quiet timestamp proves eligibility to enter. Only positive playback evidence
     * proves a restart. Sleep, a failed query or a new timer cannot prove playback.
     */
    fun observe(
        enabled: Boolean,
        pocket: Boolean?,
        bluetoothAvailable: Boolean?,
        mediaQuietSinceMs: Long?,
        mediaActive: Boolean?,
        callActive: Boolean,
        nowMs: Long,
        sourcesReady: Boolean = true,
        useBluetoothMic: Boolean = true,
        bluetoothListening: Boolean = state.wakeMode == WakeMode.BLUETOOTH
    ): State {
        if (callActive) return commitExit(ExitReason.CALL)
        if (state.shouldEnd) return state
        if (!enabled) return use(WakeMode.PHONE)

        if (state.wakeMode == WakeMode.BLUETOOTH) {
            // A simultaneous removal must not hide a real restart or disconnect.
            if (bluetoothListening && mediaActive == true) return commitExit(ExitReason.MEDIA_STARTED)
            if (bluetoothAvailable == false) return commitExit(ExitReason.BLUETOOTH_UNAVAILABLE)
        }
        if (pocket == false) return use(WakeMode.PHONE)
        if (pocket == null && state.wakeMode == WakeMode.PHONE) return state
        if (!useBluetoothMic) return commitExit(ExitReason.POCKET)
        if (!sourcesReady) return use(WakeMode.WAITING)
        if (bluetoothAvailable == false) return commitExit(ExitReason.BLUETOOTH_UNAVAILABLE)
        if (bluetoothAvailable == null || mediaActive != false) return use(WakeMode.WAITING)
        if (state.wakeMode == WakeMode.BLUETOOTH) return state

        // Require fresh pocket evidence and a full quiet window before opening SCO.
        val quiet = mediaQuietSinceMs != null && mediaQuietSinceMs >= 0L &&
            nowMs >= mediaQuietSinceMs && nowMs - mediaQuietSinceMs > MEDIA_QUIET_MS
        return use(if (pocket == true && quiet) WakeMode.BLUETOOTH else WakeMode.WAITING)
    }

    /** Play may finish asynchronously after the phone has left the pocket. */
    fun requestPlayExit(fromPocketBluetooth: Boolean = state.wakeMode == WakeMode.BLUETOOTH): State =
        if (fromPocketBluetooth) commitExit(ExitReason.PLAY_FROM_POCKET) else state

    fun reset() { state = State() }

    private fun use(mode: WakeMode): State {
        state = State(mode)
        return state
    }

    private fun commitExit(reason: ExitReason): State {
        if (!state.shouldEnd || reason == ExitReason.CALL) state = state.copy(exitReason = reason)
        return state
    }

    companion object {
        const val MEDIA_QUIET_MS = HandsFreeMediaQuietPeriod.QUIET_MS
    }
}
