package com.praveen.ridernotes.recording

import java.util.ArrayDeque
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class ControlOwner { BLUETOOTH, HANDS_FREE, MANUAL }
internal enum class ControlOperation { INPUT, RECORDING, PLAYBACK }
internal enum class ControlPhase { ACCEPTED, PREPARING, ACTIVE, FINISHING }
internal enum class ControlAction { START, STOP, EXTEND, PLAYBACK }
internal enum class ControlLoopState { OFF, READY, OWNED, SUSPENDED }

/** An operation identity, independent of the microphone's physical audio route. */
internal data class ControlLease(val id: String, val owner: ControlOwner)

internal data class ControlState(
    val lease: ControlLease? = null,
    val operation: ControlOperation? = null,
    val phase: ControlPhase? = null,
    val revision: Long = 0L
) {
    fun loopState(owner: ControlOwner, enabled: Boolean): ControlLoopState = when {
        !enabled -> ControlLoopState.OFF
        lease == null -> ControlLoopState.READY
        lease.owner == owner -> ControlLoopState.OWNED
        else -> ControlLoopState.SUSPENDED
    }
}

/**
 * Exclusive operation admission. All events must carry the lease that admitted
 * their operation, so a delayed callback cannot control a later operation.
 * ACCEPTED reserves ownership without implying that microphone preparation began.
 * Safety and emergency overrides deliberately belong to the runtime, not this gate.
 */
internal class ControlStateMachine {
    private var current = ControlState()

    val snapshot: ControlState
        @Synchronized get() = current

    @Synchronized
    fun tryAcquire(owner: ControlOwner, operation: ControlOperation): ControlLease? {
        if (current.lease != null) return null
        // A UUID also excludes intents left over from a previous app process.
        val lease = ControlLease(UUID.randomUUID().toString(), owner)
        current = ControlState(lease, operation, ControlPhase.ACCEPTED, current.revision + 1L)
        return lease
    }

    @Synchronized
    fun promote(lease: ControlLease, operation: ControlOperation): Boolean {
        if (!isCurrent(lease) || current.operation != ControlOperation.INPUT ||
            current.phase != ControlPhase.ACCEPTED || operation == ControlOperation.INPUT) return false
        current = current.copy(operation = operation, revision = current.revision + 1L)
        return true
    }

    /** Finish a saved voice note and reserve its media command without an idle gap. */
    @Synchronized
    fun completeRecordingForPlayback(lease: ControlLease): ControlLease? {
        if (lease.owner != ControlOwner.HANDS_FREE || !isCurrent(lease) ||
            current.operation != ControlOperation.RECORDING || current.phase != ControlPhase.FINISHING) return null
        // Rotate the operation identity: late recorder callbacks must not release
        // or modify the media command that follows the completed note.
        val playback = ControlLease(UUID.randomUUID().toString(), lease.owner)
        current = ControlState(playback, ControlOperation.PLAYBACK, ControlPhase.ACCEPTED, current.revision + 1L)
        return playback
    }

    @Synchronized
    fun markPreparing(lease: ControlLease): Boolean {
        if (!isCurrent(lease) || current.operation != ControlOperation.RECORDING ||
            current.phase != ControlPhase.ACCEPTED) return false
        return changePhase(ControlPhase.PREPARING)
    }

    @Synchronized
    fun markActive(lease: ControlLease): Boolean {
        if (!isCurrent(lease)) return false
        val permitted = when (current.operation) {
            ControlOperation.RECORDING -> current.phase == ControlPhase.PREPARING
            ControlOperation.PLAYBACK -> current.phase == ControlPhase.ACCEPTED
            else -> false
        }
        return permitted && changePhase(ControlPhase.ACTIVE)
    }

    @Synchronized
    fun markFinishing(lease: ControlLease): Boolean {
        if (!isCurrent(lease) || current.phase == ControlPhase.FINISHING) return false
        return changePhase(ControlPhase.FINISHING)
    }

    @Synchronized
    fun isCurrent(lease: ControlLease): Boolean = current.lease == lease

    @Synchronized
    fun allows(actor: ControlOwner, action: ControlAction, lease: ControlLease): Boolean {
        if (actor != lease.owner || !isCurrent(lease)) return false
        return when (action) {
            ControlAction.START -> current.operation == ControlOperation.RECORDING &&
                current.phase == ControlPhase.ACCEPTED
            ControlAction.STOP -> current.operation == ControlOperation.RECORDING &&
                current.phase in setOf(ControlPhase.ACCEPTED, ControlPhase.PREPARING, ControlPhase.ACTIVE)
            ControlAction.EXTEND -> current.operation == ControlOperation.RECORDING &&
                current.phase == ControlPhase.ACTIVE
            ControlAction.PLAYBACK -> current.operation == ControlOperation.PLAYBACK &&
                current.phase in setOf(ControlPhase.ACCEPTED, ControlPhase.ACTIVE)
        }
    }

    @Synchronized
    fun release(lease: ControlLease): Boolean {
        if (!isCurrent(lease)) return false
        current = ControlState(revision = current.revision + 1L)
        return true
    }

    private fun changePhase(phase: ControlPhase): Boolean {
        current = current.copy(phase = phase, revision = current.revision + 1L)
        return true
    }
}

/**
 * Process coordinator for the independent input loops. Mutations, StateFlow
 * publication and listener delivery are serialized. Notifications caused by a
 * reentrant listener are queued until every listener has seen the earlier change.
 * Callbacks run on the caller's thread; UI consumers must marshal to their thread.
 */
internal object ControlOwnership {
    private val lock = Any()
    private val machine = ControlStateMachine()
    private val current = MutableStateFlow(machine.snapshot)
    val state: StateFlow<ControlState> = current.asStateFlow()

    private class Listener(val callback: (ControlState) -> Unit) {
        var active = true
        var lastRevision = -1L
    }

    private data class Notification(val state: ControlState, val listeners: List<Listener>)
    private val listeners = linkedSetOf<Listener>()
    private val notifications = ArrayDeque<Notification>()
    private var dispatching = false

    val snapshot: ControlState
        get() = synchronized(lock) { machine.snapshot }

    fun tryAcquire(owner: ControlOwner, operation: ControlOperation): ControlLease? =
        mutate { tryAcquire(owner, operation) }

    fun promote(lease: ControlLease, operation: ControlOperation): Boolean = mutate { promote(lease, operation) }
    fun completeRecordingForPlayback(lease: ControlLease): ControlLease? = mutate { completeRecordingForPlayback(lease) }
    fun markPreparing(lease: ControlLease): Boolean = mutate { markPreparing(lease) }
    fun markActive(lease: ControlLease): Boolean = mutate { markActive(lease) }
    fun markFinishing(lease: ControlLease): Boolean = mutate { markFinishing(lease) }
    fun release(lease: ControlLease): Boolean = mutate { release(lease) }

    fun isCurrent(lease: ControlLease): Boolean = synchronized(lock) { machine.isCurrent(lease) }

    fun allows(actor: ControlOwner, action: ControlAction, lease: ControlLease): Boolean =
        synchronized(lock) { machine.allows(actor, action, lease) }

    fun addListener(listener: (ControlState) -> Unit): () -> Unit {
        val entry = Listener(listener)
        synchronized(lock) {
            listeners.add(entry)
            // Deliver the initial snapshot synchronously. A listener added from an
            // existing callback must not receive older notifications already queued.
            val wasDispatching = dispatching
            dispatching = true
            try {
                deliver(entry, machine.snapshot)
            } finally {
                dispatching = wasDispatching
                if (!dispatching) drainNotifications()
            }
        }
        return {
            synchronized(lock) {
                entry.active = false
                listeners.remove(entry)
            }
            Unit
        }
    }

    private fun <T> mutate(change: ControlStateMachine.() -> T): T = synchronized(lock) {
        val result = machine.change()
        val next = machine.snapshot
        if (next.revision != current.value.revision) {
            notifications.addLast(Notification(next, listeners.toList()))
            // An unconfined StateFlow consumer may reenter while value is set.
            // Queue this revision first so its listeners still precede later ones.
            current.value = next
        }
        drainNotifications()
        result
    }

    /** Called only while holding lock; the monitor allows same-thread reentrancy. */
    private fun drainNotifications() {
        if (dispatching) return
        dispatching = true
        try {
            while (notifications.isNotEmpty()) {
                val next = notifications.removeFirst()
                next.listeners.forEach { deliver(it, next.state) }
            }
        } finally {
            dispatching = false
        }
    }

    private fun deliver(listener: Listener, snapshot: ControlState) {
        if (!listener.active || snapshot.revision <= listener.lastRevision) return
        listener.lastRevision = snapshot.revision
        try {
            listener.callback(snapshot)
        } catch (_: Exception) {
            // An observer cannot undo admission or prevent other loops seeing it.
        }
    }
}
