package com.praveen.ridernotes.appearance

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.praveen.ridernotes.R
import com.praveen.ridernotes.call.CallControlGateway
import com.praveen.ridernotes.recording.ControlOwnership
import com.praveen.ridernotes.recording.HandsFreeSession
import com.praveen.ridernotes.recording.RecordingController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

internal fun canStartOpeningMusic(enabled: Boolean, busy: Boolean, otherMedia: Boolean, audible: Boolean) =
    enabled && !busy && !otherMedia && audible

/**
 * One optional, finite decorative cue alongside the header entrance.
 * Never takes a microphone/control lease, changes the volume or route, or
 * interrupts existing media. Lifecycle cancellation releases the player.
 */
internal suspend fun playRiderStartupMusic(context: Context, enabled: () -> Boolean) {
    val app = context.applicationContext
    val manager = app.getSystemService(AudioManager::class.java) ?: return
    fun busy(): Boolean = RecordingController.isRecordingOrStarting ||
        RecordingController.isFinishingRecording || HandsFreeSession.state.value.isActive ||
        ControlOwnership.snapshot.lease != null || CallControlGateway.hasOngoingCall(app)
    fun audible(): Boolean = manager.getStreamVolume(AudioManager.STREAM_MUSIC) > 0 &&
        !manager.isStreamMute(AudioManager.STREAM_MUSIC)
    fun safeToStart(): Boolean = runCatching {
        canStartOpeningMusic(enabled(), busy(), manager.isMusicActive, audible())
    }.getOrDefault(false)
    if (!safeToStart()) return

    val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    var finished = false
    var prepared = false
    var focusHeld = false
    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change ->
            if (change < 0) finished = true
        }, Handler(Looper.getMainLooper())).build()
    val player = runCatching { MediaPlayer() }.getOrNull() ?: return
    try {
        player.setAudioAttributes(attributes)
        player.setVolume(.85f, .85f)
        player.setOnPreparedListener { prepared = true }
        player.setOnCompletionListener { finished = true }
        player.setOnErrorListener { _, _, _ -> finished = true; true }
        requireNotNull(app.resources.openRawResourceFd(R.raw.cue_rider_startup_kadanakutuhalam)).use {
            player.setDataSource(it.fileDescriptor, it.startOffset, it.length)
        }
        player.prepareAsync()
        val ready = withTimeoutOrNull(1_500L) {
            while (!prepared && !finished && enabled() && !busy()) delay(25)
            prepared && !finished
        } == true
        if (!ready || !safeToStart() || player.duration !in 4_800..4_900) return
        focusHeld = manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!focusHeld || finished || !safeToStart()) return
        player.start()
        withTimeoutOrNull(5_500L) {
            while (!finished && enabled() && !busy() && audible()) delay(50)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Decorative audio is never allowed to block the application entrance.
    } finally {
        runCatching { player.release() }
        if (focusHeld) runCatching { manager.abandonAudioFocusRequest(focus) }
    }
}
