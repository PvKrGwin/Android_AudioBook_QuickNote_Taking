package com.praveen.ridernotes.recording

/** Strict recording accepts PCM only from the same identified Bluetooth input. */
internal class VoicePcmPreferredRoutePolicy(
    private val preferred: Device,
    private val startedAtMs: Long,
    private val timeoutMs: Long = ROUTE_TIMEOUT_MS
) {
    data class Device(val id: Int, val type: Int, val address: String, val bluetoothInput: Boolean)
    enum class Action { WAIT, ACCEPT, FAIL }

    private val address = HandsFreeBluetoothRoutePolicy.normalizeAddress(preferred.address)
    private var confirmed = false
    private var lastPcmAtMs: Long? = null

    init {
        require(usablePreferred(preferred)) { "A selected Bluetooth microphone with a known address is required." }
        require(timeoutMs > 0L)
    }

    fun observe(before: Device?, after: Device?, sampleCount: Int, nowMs: Long): Action {
        val lastAudio = lastPcmAtMs ?: startedAtMs
        if (sampleCount < 0 || nowMs < lastAudio || nowMs - lastAudio >= timeoutMs) return Action.FAIL
        if (!matches(before) || !matches(after)) return if (confirmed) Action.FAIL else Action.WAIT
        if (sampleCount <= 0) return Action.WAIT
        confirmed = true
        lastPcmAtMs = nowMs
        return Action.ACCEPT
    }

    private fun matches(actual: Device?): Boolean = actual != null && actual.bluetoothInput &&
        actual.id == preferred.id && actual.type == preferred.type &&
        HandsFreeBluetoothRoutePolicy.normalizeAddress(actual.address) == address

    companion object {
        const val ROUTE_TIMEOUT_MS = 3_000L

        fun usablePreferred(device: Device): Boolean = device.bluetoothInput &&
            HandsFreeBluetoothRoutePolicy.normalizeAddress(device.address) != null
    }
}
