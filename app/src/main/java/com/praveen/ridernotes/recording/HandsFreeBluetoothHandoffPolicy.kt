package com.praveen.ridernotes.recording

/**
 * Permits a short selected-route gap while one known headset is handed between
 * native captures. This does not excuse media/call activity or a missing headset.
 * The service clears it after verified PCM or terminal cleanup.
 */
internal class HandsFreeBluetoothHandoffPolicy {
    private data class Handoff(
        val address: String,
        val deadlineMs: Long,
        var lastObservedAtMs: Long
    )

    private var active: Handoff? = null

    /** Armed values; call allowsRouteGap with current evidence before using them. */
    val address: String? get() = active?.address
    val deadlineMs: Long? get() = active?.deadlineMs

    fun begin(address: String?, nowMs: Long, timeoutMs: Long = MAX_TIMEOUT_MS) {
        val normalized = address?.let(HandsFreeBluetoothRoutePolicy::normalizeAddress)
        if (normalized == null || timeoutMs !in 1L..MAX_TIMEOUT_MS || nowMs < 0L ||
            nowMs > Long.MAX_VALUE - timeoutMs) {
            clear()
            return
        }
        val previous = active
        if (previous != null) {
            // A repeated callback cannot buy another window or change headsets.
            // A genuinely new handoff must follow verified PCM/terminal clear().
            if (normalized != previous.address || nowMs < previous.lastObservedAtMs ||
                nowMs >= previous.deadlineMs) {
                clear()
            } else previous.lastObservedAtMs = nowMs
            return
        }
        active = Handoff(normalized, nowMs + timeoutMs, nowMs)
    }

    fun clear() { active = null }

    /**
     * availableBluetoothAddresses must contain only known addresses with a present,
     * Bluetooth communication output. Input discovery can lag during a switch.
     * This grace never confers microphone readiness, which requires routed audio.
     * null selectedBluetoothRouteAddress means a route gap; a non-null unknown or
     * different Bluetooth address cannot stand in for the nominated headset.
     */
    fun allowsRouteGap(
        availableBluetoothAddresses: Set<String>,
        selectedBluetoothRouteAddress: String?,
        nowMs: Long
    ): Boolean {
        val handoff = active ?: return false
        val selected = selectedBluetoothRouteAddress?.let(HandsFreeBluetoothRoutePolicy::normalizeAddress)
        val present = availableBluetoothAddresses.any {
            HandsFreeBluetoothRoutePolicy.normalizeAddress(it) == handoff.address
        }
        if (nowMs < handoff.lastObservedAtMs || nowMs >= handoff.deadlineMs || !present ||
            (selectedBluetoothRouteAddress != null && selected != handoff.address)) {
            clear()
            return false
        }
        handoff.lastObservedAtMs = nowMs
        return true
    }

    companion object {
        const val MAX_TIMEOUT_MS = 15_000L
    }
}
