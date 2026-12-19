package com.praveen.ridernotes.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.praveen.ridernotes.R

/**
 * Required wake cue, not a best-effort notification. Main-thread owned.
 * Every attempt prepares a fresh player on the settled command audio route,
 * observes actual progress/output routing, and requires natural completion.
 * A failed attempt can retry once; exhaustion never opens command capture.
 * No global volume or audio route is changed here.
 */
internal class RequiredWakeAcknowledgement(
    context: Context,
    private val onInternalAudioChanged: (Boolean) -> Unit = {}
) {
    enum class Cue(val resourceId: Int, val durationMs: Long, val label: String) {
        WAKE(R.raw.cue_hands_free_wake_ready, HANDS_FREE_WAKE_CUE_DURATION_MS, "Wake acknowledgement"),
        RETRY(R.raw.cue_hands_free_retry_alert, 600L, "Repeat-command alert")
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val manager = app.getSystemService(AudioManager::class.java)
    private val route = VoiceCueAudioRoute(app)
    private var active: Session? = null

    private class Session(
        val cue: Cue,
        val speakerPlayback: Boolean,
        val isCurrent: () -> Boolean,
        val routeEpoch: () -> Long,
        val onStatus: (String) -> Unit,
        val onResult: (Boolean, String) -> Unit
    ) {
        var attempts = 0
        var attempt: Attempt? = null
    }

    private class Attempt(val player: MediaPlayer, val epoch: Long, val stream: Int) {
        var proof: WakeCuePlaybackProof? = null
        var internalAudio = false
        var output = "output route not reported"
        var headphoneOutput = false
    }

    fun play(
        isCurrent: () -> Boolean,
        routeEpoch: () -> Long = { 0L },
        onStatus: (String) -> Unit = {},
        cue: Cue = Cue.WAKE,
        speakerPlayback: Boolean = false,
        onResult: (Boolean, String) -> Unit
    ) {
        cancel()
        if (!isCurrent()) return
        val session = Session(cue, speakerPlayback, isCurrent, routeEpoch, onStatus, onResult)
        active = session
        session.onStatus("${cue.label} · preparing audio")
        main.postDelayed({ startAttempt(session) }, ROUTE_SETTLE_MS)
    }

    private fun current(s: Session): Boolean {
        if (active !== s) return false
        if (!s.isCurrent()) {
            cancel()
            return false
        }
        return true
    }

    private fun current(s: Session, a: Attempt): Boolean = current(s) && s.attempt === a

    private fun audibleStream(stream: Int): Boolean = runCatching {
        manager.getStreamVolume(stream) > 0 && !manager.isStreamMute(stream)
    }.getOrDefault(false)

    private fun startAttempt(s: Session) {
        if (!current(s)) return
        s.attempts++
        // The music player and the wake cue should use the same speaker path.
        // A retry can still use the original navigation route if media audio fails.
        val useMedia = s.speakerPlayback && s.attempts == 1 && route.selectedSpeaker(requirePlayback = false)
        val usage = if (useMedia) AudioAttributes.USAGE_MEDIA else route.usage()
        val stream = if (usage == AudioAttributes.USAGE_VOICE_COMMUNICATION)
            AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
        if (!audibleStream(stream)) {
            retryOrFail(s, "Wake output stream is muted or its volume is unavailable")
            return
        }
        val expected = if (usage == AudioAttributes.USAGE_VOICE_COMMUNICATION &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { manager.communicationDevice?.id }.getOrNull()
        } else null
        val player = runCatching { MediaPlayer() }.getOrElse {
            retryOrFail(s, "Wake player could not initialize")
            return
        }
        val a = Attempt(player, s.routeEpoch(), stream)
        s.attempt = a
        fun fail(reason: String) {
            if (!current(s, a)) return
            dispose(s, a)
            retryOrFail(s, reason)
        }
        val timeout = Runnable { fail("Wake audio preparation or playback timed out") }
        try {
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            player.setVolume(1f, 1f)
            player.setOnErrorListener { _, what, extra ->
                fail("Wake player error $what/$extra")
                true
            }
            player.setOnPreparedListener {
                if (!current(s, a)) return@setOnPreparedListener
                try {
                    val duration = player.duration.toLong()
                    if (duration !in (s.cue.durationMs - 50L)..(s.cue.durationMs + 50L) || s.routeEpoch() != a.epoch ||
                        !audibleStream(a.stream)) {
                        fail("Wake clip or output route not ready")
                        return@setOnPreparedListener
                    }
                    // Lease the own cue before starting, so pocket mode never
                    // mistakes our communication audio for an external call.
                    a.internalAudio = true
                    onInternalAudioChanged(true)
                    if (!current(s, a)) return@setOnPreparedListener
                    val path = if (useMedia) "phone speaker · " else ""
                    s.onStatus("${s.cue.label} attempt ${s.attempts}/$MAX_ATTEMPTS · $path${route.description()}")
                    if (!current(s, a)) return@setOnPreparedListener
                    a.proof = WakeCuePlaybackProof(duration, SystemClock.elapsedRealtime(),
                        expected, Build.VERSION.SDK_INT >= 28, a.epoch, expectedDurationMs = s.cue.durationMs)
                    player.start()
                    main.removeCallbacks(timeout)
                    main.postDelayed(timeout, PLAY_TIMEOUT_MS)
                    val poll = object : Runnable {
                        override fun run() {
                            if (!current(s, a)) return
                            try {
                                if (s.routeEpoch() != a.epoch || !audibleStream(a.stream)) {
                                    fail("Wake output or command microphone changed")
                                    return
                                }
                                if (player.isPlaying) {
                                    val output = if (Build.VERSION.SDK_INT >= 28) player.routedDevice else null
                                    if (output != null) {
                                        a.output = output.productName.toString()
                                        a.headphoneOutput = when (output.type) {
                                            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                                            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                                            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET -> true
                                            else -> false
                                        }
                                    }
                                    if (a.proof?.observe(player.currentPosition.toLong(), output?.id, s.routeEpoch()) != true) {
                                        fail("Wake audio output route changed")
                                        return
                                    }
                                }
                                main.postDelayed(this, POLL_MS)
                            } catch (_: RuntimeException) {
                                fail("Wake playback progress unavailable")
                            }
                        }
                    }
                    main.postDelayed(poll, POLL_MS)
                } catch (_: RuntimeException) {
                    fail("Wake audio could not start")
                }
            }
            player.setOnCompletionListener {
                if (!current(s, a)) return@setOnCompletionListener
                val proof = a.proof
                val valid = proof?.completed(SystemClock.elapsedRealtime(), s.routeEpoch()) == true &&
                    audibleStream(a.stream)
                val details = "${s.cue.label} completed (${s.cue.durationMs} ms) · attempt ${s.attempts} · ${a.output} · ${route.description()}"
                dispose(s, a)
                if (!current(s)) return@setOnCompletionListener
                if (!valid) {
                    retryOrFail(s, "Wake cue completed without full playback/output evidence")
                } else {
                    // A brief acoustic drain excludes the tail and any buffered
                    // mic samples before opening a fresh command window.
                    main.postDelayed({
                        if (current(s)) {
                            if (proof?.sameRouteEpoch(s.routeEpoch()) == true && audibleStream(a.stream)) {
                                active = null
                                s.onResult(true, details)
                            } else retryOrFail(s, "Wake route changed after playback")
                        }
                    }, wakeOutputTailMs(a.headphoneOutput))
                }
            }
            requireNotNull(app.resources.openRawResourceFd(s.cue.resourceId)).use { source ->
                player.setDataSource(source.fileDescriptor, source.startOffset, source.length)
            }
            main.postDelayed(timeout, PREPARE_TIMEOUT_MS)
            player.prepareAsync()
        } catch (_: Exception) {
            fail("Wake audio preparation failed")
        }
    }

    private fun retryOrFail(s: Session, reason: String) {
        if (!current(s)) return
        if (s.attempts < MAX_ATTEMPTS) {
            s.onStatus("$reason · retrying ${s.cue.label}")
            if (current(s)) main.postDelayed({ startAttempt(s) }, ROUTE_SETTLE_MS)
        } else {
            active = null
            s.onResult(false, "$reason · both ${s.cue.label} attempts failed; no command window")
        }
    }

    private fun dispose(s: Session, a: Attempt) {
        if (s.attempt !== a) return
        s.attempt = null
        main.removeCallbacksAndMessages(null)
        runCatching { a.player.release() }
        if (a.internalAudio) {
            a.internalAudio = false
            runCatching { onInternalAudioChanged(false) }
        }
    }

    fun cancel() {
        val s = active
        active = null
        main.removeCallbacksAndMessages(null)
        s?.attempt?.let { dispose(s, it) }
    }

    private companion object {
        const val MAX_ATTEMPTS = 2
        const val ROUTE_SETTLE_MS = 250L
        const val PREPARE_TIMEOUT_MS = 2_500L
        const val PLAY_TIMEOUT_MS = 4_000L
        const val POLL_MS = 100L
    }
}
