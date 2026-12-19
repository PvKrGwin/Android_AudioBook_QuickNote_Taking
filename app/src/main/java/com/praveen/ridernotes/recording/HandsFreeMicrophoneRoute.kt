package com.praveen.ridernotes.recording

import java.util.Locale

/** Serializes requested inputs and bounds confirmation of the actual routed PCM. */
internal class HandsFreeMicrophoneRoute(
    private val timeoutMs: Long,
    private val preferBluetoothWake: Boolean = false
) {
    enum class Input { PHONE, BLUETOOTH }
    enum class Action { WAIT, READY, FALLBACK_PHONE, FAIL, STALE }
    data class Request internal constructor(
        val id: Long,
        val commandInput: Boolean,
        val bluetoothAllowed: Boolean,
        val allowPhoneFallback: Boolean
    )

    private var nextId = 0L
    private var requested: Request? = newRequest(commandInput = false)
    private var selected: Request? = null
    private var selectedInput = Input.PHONE
    private var deadlineMs = 0L
    private var confirmed = false
    private var usableRead = false
    private val callbacks = mutableListOf<() -> Unit>()

    init { require(timeoutMs > 0L) }

    private fun newRequest(commandInput: Boolean) = Request(
        id = nextId,
        commandInput = commandInput,
        bluetoothAllowed = preferBluetoothWake || commandInput,
        allowPhoneFallback = !preferBluetoothWake
    )

    @Synchronized
    fun current(): Request? = requested

    @Synchronized
    fun isCurrent(request: Request): Boolean = requested === request

    /** Repeated releases share one deadline; a new request invalidates stale completions. */
    @Synchronized
    fun request(commandInput: Boolean, onReady: (() -> Unit)? = null): Request? {
        val current = requested ?: return null
        if (current.commandInput != commandInput) {
            nextId++
            requested = newRequest(commandInput)
            callbacks.clear()
        }
        onReady?.let(callbacks::add)
        return requested
    }

    @Synchronized
    fun selected(request: Request, input: Input, nowMs: Long): Boolean {
        if (!isCurrent(request)) return false
        selected = request
        selectedInput = input
        deadlineMs = nowMs + timeoutMs
        confirmed = false
        usableRead = false
        return input != Input.PHONE || request.allowPhoneFallback
    }

    @Synchronized
    fun observe(request: Request, nowMs: Long, matchesInput: Boolean, sampleCount: Int): Action {
        if (!isCurrent(request) || selected !== request) return Action.STALE
        if (selectedInput == Input.PHONE && !request.allowPhoneFallback) return Action.FAIL
        usableRead = matchesInput && sampleCount > 0
        if (usableRead) {
            confirmed = true
            return Action.READY
        }
        if (confirmed || nowMs < deadlineMs) return Action.WAIT
        if (selectedInput == Input.BLUETOOTH && request.allowPhoneFallback) {
            selectedInput = Input.PHONE
            deadlineMs = nowMs + timeoutMs
            return Action.FALLBACK_PHONE
        }
        return Action.FAIL
    }

    @Synchronized
    fun takeReadyCallbacks(request: Request): List<() -> Unit> {
        if (!isCurrent(request) || selected !== request || !usableRead) return emptyList()
        return callbacks.toList().also { callbacks.clear() }
    }

    /** Called after native input and this capture's communication request are released. */
    @Synchronized
    fun finish(): List<() -> Unit> {
        val released = if (requested?.commandInput == false) callbacks.toList() else emptyList()
        requested = null
        selected = null
        callbacks.clear()
        return released
    }
}

/** Speaker filters apply only to phone capture alongside loudspeaker playback. */
internal fun useHandsFreeSpeakerFilters(
    echoCancelled: Boolean,
    externalOutput: Boolean,
    bluetoothCommand: Boolean = false
): Boolean = echoCancelled && !externalOutput && !bluetoothCommand

/** A connected but unselected headset cannot take a command from a selected
 * phone speaker. Keep an existing communication request protected during handoff. */
internal fun protectBluetoothCommand(
    allowed: Boolean, communicationRequested: Boolean, speakerSelected: Boolean, bluetoothInput: Boolean
): Boolean = allowed && bluetoothInput && (!speakerSelected || communicationRequested)

/** Input/output IDs differ; the Bluetooth address ties their ports to one headset. */
internal object HandsFreeBluetoothCommandRoute {
    data class Device(val id: Int, val type: Int, val address: String)
    data class Selection(val inputId: Int, val outputId: Int)

    fun select(inputs: List<Device>, outputs: List<Device>, mediaOutputs: List<Device>?): Selection? {
        if (inputs.isEmpty() || outputs.isEmpty()) return null
        // Null means the selected route is unknown; an empty filtered list
        // positively identifies non-Bluetooth media and must stay on the phone.
        if (mediaOutputs?.isEmpty() == true) return null
        val selectedAddresses = mediaOutputs.orEmpty().map { address(it.address) }
        val knownSelected = selectedAddresses.filterNotNull().distinct()
        if (knownSelected.size > 1 || (selectedAddresses.size > 1 && selectedAddresses.any { it == null })) return null
        val selectedAddress = knownSelected.singleOrNull()
        val candidates = if (selectedAddress != null) outputs.filter { address(it.address) == selectedAddress } else outputs
        if (candidates.isEmpty()) return null
        val addresses = candidates.map { address(it.address) }
        if (addresses.filterNotNull().distinct().size > 1 || (candidates.size > 1 && addresses.any { it == null })) return null

        // Prefer the same transport for LE media. Multiple ports with one known
        // address still belong to one device, so either matched pair is safe.
        val preferredTypes = mediaOutputs.orEmpty().map { it.type }.toSet()
        for (output in candidates.sortedBy { if (it.type in preferredTypes) 0 else 1 }) {
            val outputAddress = address(output.address)
            val input = inputs.firstOrNull {
                it.type == output.type && outputAddress != null && address(it.address) == outputAddress
            } ?: inputs.singleOrNull()?.takeIf {
                outputs.size == 1 && it.type == output.type &&
                    (outputAddress == null || address(it.address) == null)
            }
            if (input != null) return Selection(input.id, output.id)
        }
        return null
    }

    private fun address(value: String): String? = value.trim().uppercase(Locale.ROOT).takeIf {
        it.isNotBlank() && it != "00:00:00:00:00:00" && it != "02:00:00:00:00:00"
    }
}
