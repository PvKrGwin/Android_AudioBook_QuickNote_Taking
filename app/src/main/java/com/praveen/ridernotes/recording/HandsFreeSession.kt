package com.praveen.ridernotes.recording

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object HandsFreeSession {
    data class State(
        val startedAtElapsedMs: Long = 0L,
        val message: String? = null,
        val diagnostics: String? = null,
        val lastCommand: String? = null,
        val lastWakePhrase: String? = null,
        val lastCommandEngine: String? = null,
        val lastCommandDecodeMs: Long? = null,
        val lastCommandDecision: String? = null,
        val lastMediaCommandDiagnostic: String? = null,
        val lastVoiceStopSource: String? = null,
        val controlOwner: ControlOwner? = null,
        val controlPhase: ControlPhase? = null,
        val suspendedForOwner: Boolean = false,
        val suspendedForEnvironment: Boolean = false,
        val suspensionReasons: Set<HandsFreeSuspensionReason> = emptySet(),
        val availabilityDetails: String? = null,
        val lastAvailabilityDetails: String? = null,
        val missedWakeToken: String? = null
    ) {
        val isActive: Boolean get() = startedAtElapsedMs != 0L
        val reminderAtElapsedMs: Long get() = if (isActive) startedAtElapsedMs + REMINDER_INTERVAL_MS else 0L
        val expiresAtElapsedMs: Long get() = HandsFreeSessionLifetime.deadline(startedAtElapsedMs)

        fun newWake(words: String): State = copy(
            lastWakePhrase = words.trim(), lastCommand = null, lastCommandEngine = null,
            lastCommandDecodeMs = null, lastCommandDecision = null, lastMediaCommandDiagnostic = null
        )

        fun ended(message: String?): State = copy(
            startedAtElapsedMs = 0L,
            missedWakeToken = null,
            message = message,
            controlOwner = null,
            controlPhase = null,
            suspendedForOwner = false,
            suspendedForEnvironment = false,
            suspensionReasons = emptySet(),
            availabilityDetails = null,
            // Opening the app ends listening; keep its last signal/status evidence
            // separately from the active state so it can still be inspected.
            lastAvailabilityDetails = availabilityDetails?.takeIf { it.isNotBlank() }
                ?: lastAvailabilityDetails
        )
    }

    private const val REMINDER_INTERVAL_MS = 30 * 60 * 1_000L
    private const val LOW_BATTERY_PERCENT = 15
    private val current = MutableStateFlow(State())
    val state: StateFlow<State> = current.asStateFlow()

    fun batteryTooLow(context: Context): Boolean =
        batteryTooLow(PhoneBattery.percent(context, onlyWhenUnplugged = true))

    internal fun batteryTooLow(percent: Int?): Boolean = percent != null && percent < LOW_BATTERY_PERCENT

    @MainThread
    fun start(context: Context): String? {
        if (state.value.isActive) return "Hands-free listening is already active."
        if (RecordingController.isRecordingOrStarting || RecordingController.isFinishingRecording) {
            return "Finish the current recording before starting hands-free listening."
        }
        if (RecordingController.hasDeferredStart()) {
            return "Resolve the pending cloud review before starting hands-free listening."
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return "Allow microphone access to start hands-free listening."
        }
        if (batteryTooLow(context)) return "Connect a charger or charge your phone to at least 15% to start hands-free listening."

        val startedAt = SystemClock.elapsedRealtime().coerceAtLeast(1L)
        current.value = State(startedAt, "Starting hands-free listening…")
        val intent = Intent(context, VoiceRecordingService::class.java)
            .setAction(VoiceRecordingService.ACTION_ARM_HANDS_FREE)
            .putExtra(VoiceRecordingService.EXTRA_HANDS_FREE_STARTED_AT, startedAt)
        val launched = try {
            ContextCompat.startForegroundService(context, intent)
        } catch (_: RuntimeException) {
            null
        }
        if (launched != null) return null

        val message = "Hands-free listening couldn't start. Try again with Rider Notes open."
        finish(message, startedAt)
        return message
    }

    @MainThread
    fun end(context: Context) = requestEnd(context, HandsFreeEndReason.USER, invalidateImmediately = false)

    @MainThread
    fun endFromBanner(context: Context) =
        requestEnd(context, HandsFreeEndReason.BANNER, invalidateImmediately = false)

    @MainThread
    fun endOnAppOpen(context: Context) =
        requestEnd(context, HandsFreeEndReason.APP_OPEN, invalidateImmediately = true)

    private fun requestEnd(context: Context, reason: HandsFreeEndReason, invalidateImmediately: Boolean) {
        val session = state.value
        if (!session.isActive) return
        // ARM may still be queued. Invalidate the accepted session before sending
        // END, so neither that ARM nor an in-flight command can re-enable it.
        if (invalidateImmediately) finish(reason.message, session.startedAtElapsedMs)
        val intent = Intent(context, VoiceRecordingService::class.java)
            .setAction(VoiceRecordingService.ACTION_END_HANDS_FREE)
            .putExtra(VoiceRecordingService.EXTRA_HANDS_FREE_STARTED_AT, session.startedAtElapsedMs)
            .putExtra(VoiceRecordingService.EXTRA_HANDS_FREE_END_REASON, reason.name)
        val launched = try {
            context.startService(intent)
        } catch (_: RuntimeException) {
            null
        }
        if (launched == null && !invalidateImmediately) {
            updateMessage("Couldn't end hands-free listening. Tap End listening again.")
        }
    }

    @MainThread
    fun setMissedWakeToken(token: String?) {
        val session = state.value
        if (session.isActive) current.value = session.copy(missedWakeToken = token)
    }

    @MainThread
    fun updateMessage(message: String?) {
        val session = state.value
        if (session.isActive) current.value = session.copy(message = message)
    }

    @MainThread
    fun updateDiagnostics(details: String, command: String? = null) {
        val session = state.value
        if (session.isActive) current.value = session.copy(
            diagnostics = details, lastCommand = command ?: session.lastCommand,
            lastCommandDecision = if (command == null) session.lastCommandDecision else null
        )
    }

    @MainThread
    fun recordVoiceStopSource(source: String) {
        val session = state.value
        current.value = session.copy(lastVoiceStopSource = source)
    }

    @MainThread
    fun recordWakePhrase(words: String) {
        if (words.isNotBlank()) current.value = state.value.newWake(words)
    }

    @MainThread
    fun recordCommandWords(words: String, engine: String, decodeMs: Long? = null, decision: String? = null) {
        if (words.isBlank()) return
        current.value = state.value.copy(
            lastCommand = words.trim(),
            lastCommandEngine = engine,
            lastCommandDecision = decision,
            lastCommandDecodeMs = decodeMs?.coerceAtLeast(0L)
        )
    }

    /** Retain the completed media action when wake capture resumes or the app opens. */
    @MainThread
    fun recordMediaCommandDiagnostic(details: String) {
        if (details.isNotBlank()) current.value = state.value.copy(lastMediaCommandDiagnostic = details.trim())
    }

    @MainThread
    fun updateOwnership(control: ControlState, suspended: Boolean) {
        val session = state.value
        if (session.isActive) current.value = session.copy(
            controlOwner = control.lease?.owner,
            controlPhase = control.phase,
            suspendedForOwner = suspended
        )
    }

    @MainThread
    fun updateAvailability(reasons: Set<HandsFreeSuspensionReason>, details: String?, suspended: Boolean) {
        val session = state.value
        if (session.isActive) current.value = session.copy(
            suspensionReasons = reasons.toSet(),
            availabilityDetails = details,
            suspendedForEnvironment = suspended
        )
    }

    @MainThread
    fun finish(message: String? = null, expectedStartedAt: Long = state.value.startedAtElapsedMs) {
        val session = state.value
        if (session.startedAtElapsedMs == expectedStartedAt) current.value = session.ended(message)
    }
}

/** Enabling listening is persistent session intent; another owner's operation only suspends it. */
internal fun shouldResumeHandsFreeListening(
    sessionActive: Boolean,
    currentLease: ControlLease?,
    recordingFlowActive: Boolean,
    captureClosing: Boolean,
    environmentSuspended: Boolean = false
): Boolean = sessionActive && currentLease == null && !recordingFlowActive && !captureClosing && !environmentSuspended

