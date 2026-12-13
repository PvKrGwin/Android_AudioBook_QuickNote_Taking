package com.praveen.ridernotes.input

import com.praveen.ridernotes.recording.ControlLease
import com.praveen.ridernotes.recording.ControlOperation
import com.praveen.ridernotes.recording.ControlOwner
import com.praveen.ridernotes.recording.ControlPhase
import com.praveen.ridernotes.recording.ControlState

internal enum class BluetoothInputAdmission {
    ACQUIRE_INPUT, CONTINUE_INPUT, CONTROL_RECORDING, IGNORE
}

/** Ordinary button input never joins another operation, even from the same source. */
internal fun bluetoothInputAdmission(
    state: ControlState,
    pendingInputLease: ControlLease?,
    acceptedRecordingLease: ControlLease?
): BluetoothInputAdmission {
    val lease = state.lease ?: return BluetoothInputAdmission.ACQUIRE_INPUT
    if (lease.owner != ControlOwner.BLUETOOTH || state.phase == ControlPhase.FINISHING) {
        return BluetoothInputAdmission.IGNORE
    }
    return when {
        state.operation == ControlOperation.RECORDING && lease == acceptedRecordingLease ->
            BluetoothInputAdmission.CONTROL_RECORDING
        state.operation == ControlOperation.INPUT && state.phase == ControlPhase.ACCEPTED &&
            lease == pendingInputLease -> BluetoothInputAdmission.CONTINUE_INPUT
        else -> BluetoothInputAdmission.IGNORE
    }
}
