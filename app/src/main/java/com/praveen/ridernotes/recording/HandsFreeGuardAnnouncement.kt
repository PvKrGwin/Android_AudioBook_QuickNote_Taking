package com.praveen.ridernotes.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.praveen.ridernotes.call.CallControlGateway
import com.praveen.ridernotes.media.MediaControlGateway
import java.util.Locale

/** Local, bounded spoken status. It never requests a Bluetooth communication route. */
internal class HandsFreeGuardAnnouncement(
    context: Context,
    private val onInternalAudioChanged: (Boolean) -> Unit = {}
) : AutoCloseable {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val manager = app.getSystemService(AudioManager::class.java)
    private var engine: TextToSpeech? = null
    private var ready = false
    private var failed = false
    private var closed = false
    private var sequence = 0L
    private var active: Speech? = null
    private var focus: AudioFocusRequest? = null

    init {
        try {
            engine = TextToSpeech(app) { status ->
                main.post {
                    if (closed) return@post
                    val tts = engine
                    val voice = if (status == TextToSpeech.SUCCESS) runCatching {
                        tts?.voices?.filter { it.locale.language == Locale.ENGLISH.language && !it.isNetworkConnectionRequired }
                            ?.sortedBy { it.name }?.firstOrNull()
                    }.getOrNull() else null
                    ready = voice != null && runCatching {
                        tts?.setVoice(voice) == TextToSpeech.SUCCESS
                    }.getOrDefault(false)
                    failed = !ready
                    if (ready) {
                        tts?.setAudioAttributes(attributes())
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit
                            override fun onDone(utteranceId: String?) = completeUtterance(utteranceId, true)
                            @Deprecated("Legacy TTS callback")
                            override fun onError(utteranceId: String?) = completeUtterance(utteranceId, false)
                            override fun onError(utteranceId: String?, errorCode: Int) = completeUtterance(utteranceId, false)
                        })
                    }
                    active?.let { if (ready) begin(it) else finish(it, false) }
                }
            }
        } catch (_: RuntimeException) {
            failed = true
        }
    }

    fun play(text: String, lease: ControlLease, done: (Boolean) -> Unit) {
        cancel()
        if (closed || failed || !ControlOwnership.isCurrent(lease) || CallControlGateway.hasOngoingCall(app)) {
            done(false)
            return
        }
        val speech = Speech("rider-availability-${++sequence}", text, lease, done)
        active = speech
        main.postDelayed(speech.timeout, MAX_ANNOUNCEMENT_MS)
        if (ready) begin(speech)
    }

    private fun begin(speech: Speech) {
        if (!owns(speech) || speech.started) return
        if (CallControlGateway.hasOngoingCall(app)) {
            finish(speech, false)
            return
        }
        speech.started = true
        speech.hold = runCatching { MediaControlGateway.holdHandsFreeMedia(app) }.getOrNull()
        val targetWasPlaying = (speech.hold?.target as? MediaControlGateway.VoicePlaybackTarget.Available)?.wasPlaying
        if (targetWasPlaying == true && speech.hold?.pauseFailure != null) {
            // Do not speak over a known playing item that cannot be safely paused/restored.
            finish(speech, false)
            return
        }
        val pauseDeadline = SystemClock.elapsedRealtime() + 800L
        val checkPause = object : Runnable {
            override fun run() {
                if (!owns(speech)) return
                if (CallControlGateway.hasOngoingCall(app)) {
                    finish(speech, false)
                    return
                }
                val hold = speech.hold
                if (hold?.pauseRequested == true && MediaControlGateway.handsFreeMediaIsStillPlaying(app, hold)) {
                    if (SystemClock.elapsedRealtime() < pauseDeadline) main.postDelayed(this, 100L)
                    else finish(speech, false)
                    return
                }
                // Avoid a focus-induced pause if the media app cannot be safely restored.
                val wasPlaying = (hold?.target as? MediaControlGateway.VoicePlaybackTarget.Available)?.wasPlaying
                if (hold?.pauseRequested == true || wasPlaying == false) acquireFocus()
                val result = runCatching {
                    speech.internalAudioActive = true
                    runCatching { onInternalAudioChanged(true) }
                    if (!owns(speech) || CallControlGateway.hasOngoingCall(app)) return@runCatching null
                    engine?.speak(speech.text, TextToSpeech.QUEUE_FLUSH, Bundle().apply {
                        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f)
                    }, speech.id)
                }.getOrNull()
                if (result != TextToSpeech.SUCCESS) finish(speech, false)
            }
        }
        checkPause.run()
    }

    private fun completeUtterance(id: String?, success: Boolean) {
        main.post { active?.takeIf { it.id == id }?.let { finish(it, success) } }
    }

    private fun attributes() = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private fun acquireFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes()).setOnAudioFocusChangeListener { }.build()
        if (runCatching { manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
                .getOrDefault(false)) focus = request
    }

    private fun owns(speech: Speech) = !closed && active === speech && ControlOwnership.isCurrent(speech.lease)

    private fun finish(speech: Speech, success: Boolean, notify: Boolean = true) {
        if (active !== speech) return
        active = null
        main.removeCallbacks(speech.timeout)
        runCatching { engine?.stop() }
        focus?.let { runCatching { manager.abandonAudioFocusRequest(it) } }
        focus = null
        if (speech.internalAudioActive) {
            speech.internalAudioActive = false
            runCatching { onInternalAudioChanged(false) }
        }
        if (ControlOwnership.isCurrent(speech.lease)) {
            speech.hold?.let { runCatching { MediaControlGateway.restoreHandsFreeMedia(app, it) } }
        }
        if (notify) speech.done(success)
    }

    fun cancel() {
        active?.let { finish(it, false, notify = false) }
    }

    override fun close() {
        cancel()
        closed = true
        main.removeCallbacksAndMessages(null)
        runCatching { engine?.shutdown() }
        engine = null
    }

    private inner class Speech(val id: String, val text: String, val lease: ControlLease, val done: (Boolean) -> Unit) {
        var started = false
        var internalAudioActive = false
        var hold: MediaControlGateway.HandsFreeMediaHold? = null
        val timeout = Runnable { finish(this, false) }
    }

    private companion object {
        const val MAX_ANNOUNCEMENT_MS = 12_000L
    }
}
