package com.praveen.ridernotes.recording

import android.os.Build
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.praveen.ridernotes.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal enum class MissedWakeTileStatus(val subtitle: String, val hint: String) {
    DISABLED("Set up wake log", "In Wake log, enable Log hands-free wake events and Save missed wakes (FN)."),
    IDLE("Listening off", "Start hands-free listening before marking a missed wake."),
    PAUSED("Listening paused", "Wait until hands-free listening resumes."),
    WAITING("Waiting for mic", "Wait for the microphone or restart hands-free listening."),
    READY("Save missed wake", "Tap to save the last few seconds of wake audio.")
}

internal fun HandsFreeSession.State.missedWakeTileStatus(
    optedIn: Boolean,
    nowMs: Long
): MissedWakeTileStatus = when {
    !optedIn -> MissedWakeTileStatus.DISABLED
    !isActive || nowMs >= expiresAtElapsedMs -> MissedWakeTileStatus.IDLE
    suspendedForOwner || suspendedForEnvironment || controlOwner != null -> MissedWakeTileStatus.PAUSED
    missedWakeToken.isNullOrBlank() -> MissedWakeTileStatus.WAITING
    else -> MissedWakeTileStatus.READY
}

/** Like the notification action, this can mark an existing buffer from the lock screen.
 * It never opens the app (which ends listening), starts capture or displays clip contents. */
class RiderMissedWakeTileService : TileService() {
    private val scope = MainScope()
    private var observation: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        observation?.cancel()
        observation = scope.launch {
            val optedIn = WakeLogSettings.read(this@RiderMissedWakeTileService).allowMissed
            HandsFreeSession.state
                .map { it.missedWakeTileStatus(optedIn, SystemClock.elapsedRealtime()) }
                .distinctUntilChanged()
                .collect { render(it) }
        }
    }

    override fun onStopListening() {
        observation?.cancel()
        observation = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        // Never reuse a token from a previous shade opening, route or session.
        val session = HandsFreeSession.state.value
        val token = session.missedWakeToken
        val status = session.missedWakeTileStatus(WakeLogSettings.read(this).allowMissed, SystemClock.elapsedRealtime())
        render(status)
        if (status != MissedWakeTileStatus.READY || token == null) {
            Toast.makeText(this, status.hint, Toast.LENGTH_LONG).show()
            return
        }
        val intent = VoiceRecordingService.missedWakeIntent(this, session.startedAtElapsedMs, token)
        if (runCatching { startService(intent) }.getOrNull() == null) {
            Toast.makeText(this, "Could not mark missed wake.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun render(status: MissedWakeTileStatus) {
        qsTile?.apply {
            label = getString(R.string.rider_fn_tile)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) subtitle = status.subtitle
            contentDescription = "$label. ${status.hint}"
            // Inactive still accepts taps so setup instructions remain reachable.
            state = if (status == MissedWakeTileStatus.READY) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }
}
