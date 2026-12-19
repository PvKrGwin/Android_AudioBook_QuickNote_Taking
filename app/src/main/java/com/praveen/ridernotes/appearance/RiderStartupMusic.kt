package com.praveen.ridernotes.appearance

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import com.praveen.ridernotes.R
import com.praveen.ridernotes.call.CallControlGateway
import com.praveen.ridernotes.recording.ControlOwnership
import com.praveen.ridernotes.recording.HandsFreeSession
import com.praveen.ridernotes.recording.RecordingController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun canStartOpeningMusic(enabled: Boolean, busy: Boolean, otherMedia: Boolean, audible: Boolean) =
    enabled && !busy && !otherMedia && audible

private const val SAMPLE_RATE = 48_000
private const val FRAME_BYTES = 4 // stereo 16-bit
internal const val STARTUP_LEAD_FRAMES = SAMPLE_RATE * 300 / 1_000
internal const val STARTUP_MUSIC_FRAMES = SAMPLE_RATE * 5_150 / 1_000

/** The approved, bundled cue has a fixed PCM format. Only its playback copy
 * gets a silent lead so a cold output can open before the first note. */
internal fun startupPcm(stream: InputStream): ByteArray {
    val input = DataInputStream(stream)
    val header = ByteArray(44).also { input.readFully(it) }
    val wav = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
    val size = FRAME_BYTES * STARTUP_MUSIC_FRAMES
    require(String(header, 0, 4, Charsets.US_ASCII) == "RIFF" && wav.getInt(4) == size + 36 &&
        String(header, 8, 8, Charsets.US_ASCII) == "WAVEfmt " && wav.getInt(16) == 16 &&
        wav.getShort(20).toInt() == 1 && wav.getShort(22).toInt() == 2 &&
        wav.getInt(24) == SAMPLE_RATE && wav.getInt(28) == SAMPLE_RATE * FRAME_BYTES &&
        wav.getShort(32).toInt() == FRAME_BYTES && wav.getShort(34).toInt() == 16 &&
        String(header, 36, 4, Charsets.US_ASCII) == "data" && wav.getInt(40) == size)
    val lead = FRAME_BYTES * STARTUP_LEAD_FRAMES
    val output = ByteArray(lead + size)
    input.readFully(output, lead, size)
    require(input.read() == -1)
    return output
}

/**
 * One optional, finite decorative cue alongside the header entrance.
 * Never takes a microphone/control lease, changes the volume or route, or
 * interrupts existing media. Lifecycle cancellation releases the player.
 */
internal suspend fun playRiderStartupMusic(context: Context, enabled: () -> Boolean, onFirstNote: () -> Unit) {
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
    var focusLost = false
    var focusHeld = false
    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change ->
            if (change < 0) focusLost = true
        }, Handler(Looper.getMainLooper())).build()
    var player: AudioTrack? = null
    try {
        val track = withTimeoutOrNull(1_500L) {
            withContext(Dispatchers.IO) {
                val pcm = app.resources.openRawResource(R.raw.cue_rider_startup_kadanakutuhalam).use(::startupPcm)
                val output = AudioTrack.Builder().setAudioAttributes(attributes)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size).build()
                player = output
                check(output.write(pcm, 0, pcm.size) == pcm.size)
                check(output.state == AudioTrack.STATE_INITIALIZED)
                output.setVolume(.85f)
                output
            }
        } ?: return
        if (!safeToStart()) return
        focusHeld = manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!focusHeld || focusLost || !safeToStart()) return
        track.play()
        fun active() = !focusLost && enabled() && !busy() && audible() &&
            track.playState == AudioTrack.PLAYSTATE_PLAYING
        // Use the output clock, never an offset from activity creation. A stalled or
        // interrupted track releases the visual entrance to run without music.
        val started = withTimeoutOrNull(1_500L) {
            while (active() && track.playbackHeadPosition < STARTUP_LEAD_FRAMES) delay(16)
            active() && track.playbackHeadPosition >= STARTUP_LEAD_FRAMES
        } == true
        if (!started) return
        onFirstNote()
        withTimeoutOrNull(5_800L) {
            while (active() && track.playbackHeadPosition < STARTUP_LEAD_FRAMES + STARTUP_MUSIC_FRAMES) delay(50)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Decorative audio is never allowed to block the application entrance.
    } finally {
        runCatching { player?.pause() }
        runCatching { player?.release() }
        if (focusHeld) runCatching { manager.abandonAudioFocusRequest(focus) }
    }
}
