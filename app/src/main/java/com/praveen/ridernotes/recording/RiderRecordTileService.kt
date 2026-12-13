package com.praveen.ridernotes.recording

import com.praveen.ridernotes.common.DeviceStorage

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.praveen.ridernotes.input.ButtonEvent
import com.praveen.ridernotes.input.ButtonEventStore

/** Portable recording control exposed in Android Quick Settings. */
class RiderRecordTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val now = SystemClock.elapsedRealtime()
        if (RecordingController.currentRecordingLease == null && lastHandledClickElapsedMs != 0L &&
            now - lastHandledClickElapsedMs < DUPLICATE_CLICK_GUARD_MS
        ) {
            ButtonEventStore.record(
                ButtonEvent.recordingResult(
                    "Duplicate Quick Settings tile click ignored",
                    true
                )
            )
            updateTile()
            return
        }
        lastHandledClickElapsedMs = now
        val result = when {
            RecordingController.isRecordingOrStarting &&
                RecordingController.isExtensionWindowOpen &&
                RecordingController.currentRecordingLease?.owner == ControlOwner.MANUAL ->
                RecordingController.extend(this)
            RecordingController.currentRecordingLease != null ->
                RecordingController.stop(this)
            else -> RecordingController.start(this)
        }
        if (result != PhoneBattery.recordingBlocked && result != DeviceStorage.retry) {
            Toast.makeText(this, result, Toast.LENGTH_SHORT).show()
        }
        if (result.contains("cloud", ignoreCase = true) &&
            (result.contains("review", ignoreCase = true) ||
                result.contains("waiting", ignoreCase = true))
        ) {
            val reviewIntent = RecordingController.cloudReviewIntent(this)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(
                        this,
                        CLOUD_REVIEW_REQUEST,
                        reviewIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(reviewIntent)
            }
        }
        ButtonEventStore.record(
            ButtonEvent.recordingResult(
                "Quick Settings tile: $result",
                !result.contains("failed", ignoreCase = true) &&
                    !result.contains("required", ignoreCase = true)
            )
        )
        updateTile()
    }

    private fun updateTile() {
        qsTile?.apply {
            state = when {
                RecordingController.isFinishingRecording -> Tile.STATE_UNAVAILABLE
                RecordingController.isRecordingOrStarting -> Tile.STATE_ACTIVE
                else -> Tile.STATE_INACTIVE
            }
            label = when {
                RecordingController.isFinishingRecording -> "Finishing Rider Note"
                RecordingController.isExtensionWindowOpen &&
                    RecordingController.currentRecordingLease?.owner == ControlOwner.MANUAL -> "Extend Rider Note"
                RecordingController.currentRecordingLease != null -> "Stop Rider Note"
                else -> "Start Rider Note"
            }
            updateTile()
        }
    }

    companion object {
        fun refresh(context: Context) {
            requestListeningState(
                context,
                ComponentName(context, RiderRecordTileService::class.java)
            )
            context.sendBroadcast(
                Intent(ACTION_RECORDING_STATE_CHANGED).setPackage(context.packageName)
            )
        }

        const val ACTION_RECORDING_STATE_CHANGED =
            "com.praveen.ridernotes.action.RECORDING_STATE_CHANGED"

        private const val DUPLICATE_CLICK_GUARD_MS = 1_500L
        private const val CLOUD_REVIEW_REQUEST = 7103

        @Volatile
        private var lastHandledClickElapsedMs = 0L
    }
}

