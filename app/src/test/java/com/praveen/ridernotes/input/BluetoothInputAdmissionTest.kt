package com.praveen.ridernotes.input

import com.praveen.ridernotes.recording.ControlOperation
import com.praveen.ridernotes.recording.ControlOwner
import com.praveen.ridernotes.recording.ControlPhase
import com.praveen.ridernotes.recording.ControlStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BluetoothInputAdmissionTest {
    @Test
    fun firstButtonPressReservesTheWholeGestureWindowAgainstVoiceWake() {
        val ownership = ControlStateMachine()
        assertEquals(BluetoothInputAdmission.ACQUIRE_INPUT, bluetoothInputAdmission(ownership.snapshot, null, null))
        val button = checkNotNull(ownership.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.INPUT))

        assertNull(ownership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        assertEquals(BluetoothInputAdmission.CONTINUE_INPUT, bluetoothInputAdmission(ownership.snapshot, button, null))
        // A new service instance cannot inherit another classifier's partial gesture.
        assertEquals(BluetoothInputAdmission.IGNORE, bluetoothInputAdmission(ownership.snapshot, null, null))
    }

    @Test
    fun voiceAndManualOperationsDiscardButtonInputInEveryPhase() {
        for (owner in listOf(ControlOwner.HANDS_FREE, ControlOwner.MANUAL)) {
            for (operation in ControlOperation.values()) {
                val ownership = ControlStateMachine()
                val other = checkNotNull(ownership.tryAcquire(owner, operation))
                for (phase in ControlPhase.values()) {
                    val state = ownership.snapshot.copy(phase = phase)
                    // Even accidentally passing the foreign lease as a recording
                    // identity must never enable button Stop or Extend.
                    assertEquals(BluetoothInputAdmission.IGNORE, bluetoothInputAdmission(state, other, other))
                }
            }
        }
    }

    @Test
    fun extraClickCannotBecomeStopBeforeControllerAcceptsPendingRecordStart() {
        val ownership = ControlStateMachine()
        val button = checkNotNull(ownership.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.INPUT))
        ownership.promote(button, ControlOperation.RECORDING)

        assertEquals(BluetoothInputAdmission.IGNORE, bluetoothInputAdmission(ownership.snapshot, button, null))
        assertEquals(BluetoothInputAdmission.CONTROL_RECORDING, bluetoothInputAdmission(ownership.snapshot, null, button))
        ownership.markPreparing(button)
        assertEquals(BluetoothInputAdmission.CONTROL_RECORDING, bluetoothInputAdmission(ownership.snapshot, null, button))
        ownership.markActive(button)
        assertEquals(BluetoothInputAdmission.CONTROL_RECORDING, bluetoothInputAdmission(ownership.snapshot, null, button))
        ownership.markFinishing(button)
        assertEquals(BluetoothInputAdmission.IGNORE, bluetoothInputAdmission(ownership.snapshot, null, button))
    }

    @Test
    fun previousRecordingIdentityCannotStopNewBluetoothRecording() {
        val ownership = ControlStateMachine()
        val previous = checkNotNull(ownership.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.RECORDING))
        ownership.release(previous)
        val current = checkNotNull(ownership.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.RECORDING))

        assertEquals(BluetoothInputAdmission.IGNORE, bluetoothInputAdmission(ownership.snapshot, null, previous))
        assertEquals(BluetoothInputAdmission.CONTROL_RECORDING, bluetoothInputAdmission(ownership.snapshot, null, current))
    }

    @Test
    fun playbackAcknowledgementDiscardsClicksUntilItsTransactionReleases() {
        val ownership = ControlStateMachine()
        val button = checkNotNull(ownership.tryAcquire(ControlOwner.BLUETOOTH, ControlOperation.INPUT))
        ownership.promote(button, ControlOperation.PLAYBACK)
        assertEquals(BluetoothInputAdmission.IGNORE, bluetoothInputAdmission(ownership.snapshot, button, null))
        ownership.markActive(button)
        assertEquals(BluetoothInputAdmission.IGNORE, bluetoothInputAdmission(ownership.snapshot, button, button))
        assertNull(ownership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT))
        ownership.release(button)
        assertEquals(BluetoothInputAdmission.ACQUIRE_INPUT, bluetoothInputAdmission(ownership.snapshot, null, null))
    }
}
