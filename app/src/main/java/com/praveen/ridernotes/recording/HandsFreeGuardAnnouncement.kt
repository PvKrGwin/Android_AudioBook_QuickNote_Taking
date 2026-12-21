package com.praveen.ridernotes.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.praveen.ridernotes.call.CallControlGateway
import com.praveen.ridernotes.media.MediaControlGateway
import java.util.Locale

/** Local, bounded spoken status. It never requests a Bluetooth communication route. */
internal class HandsFreeGuardAnnouncement(
    context: Context,
    private val onInternalAudioChanged: (Boolean) -> Unit = {},
    private val onPocketNotice: (Boolean) -> Unit = {}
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
                    ready = status == TextToSpeech.SUCCESS && tts != null && runCatching {
                        configureVoice(tts)
                    }.getOrDefault(false)
                    failed = !ready
                    if (ready) {
                        tts?.setAudioAttributes(attributes())
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit
                            override fun onDone(utteranceId: String?) = completeUtterance(utteranceId, true)
                            override fun onStop(utteranceId: String?, interrupted: Boolean) =
                                completeUtterance(utteranceId, false)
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

    private fun configureVoice(tts: TextToSpeech): Boolean {
        val defaultName = runCatching { tts.defaultVoice?.name }.getOrNull()
        val preferredLocale = Locale.getDefault().takeIf {
            it.language == Locale.ENGLISH.language
        } ?: Locale.US
        val voices = tts.voices.orEmpty().filter {
            it.locale.language == Locale.ENGLISH.language && !it.isNetworkConnectionRequired &&
                it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
        }.sortedWith(
            compareByDescending<Voice> { it.quality }
                .thenByDescending { it.name == defaultName }
                .thenByDescending { it.locale.country == preferredLocale.country }
                .thenBy { it.latency }
                .thenBy { it.name }
        )
        // A rejected voice should not hide another installed offline candidate.
        if (voices.none { runCatching { tts.setVoice(it) == TextToSpeech.SUCCESS }.getOrDefault(false) }) {
            return false
        }
        // Keep delivery close to natural speech, with slightly brisker articulation.
        runCatching { tts.setSpeechRate(SPEECH_RATE) }
        runCatching { tts.setPitch(SPEECH_PITCH) }
        return true
    }

    fun play(text: String, lease: ControlLease, done: (Boolean) -> Unit, overMedia: Boolean = false) {
        cancel()
        if (closed || failed || !ControlOwnership.isCurrent(lease) || CallControlGateway.hasOngoingCall(app)) {
            done(false)
            return
        }
        val speech = Speech("rider-availability-${++sequence}", text, lease, done, overMedia)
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
        // Give pocket speech a brief turn on the existing media route. Never
        // send transport commands or change the volume of the headset.
        if (!speech.overMedia) {
            speech.hold = runCatching { MediaControlGateway.holdHandsFreeMedia(app) }.getOrNull()
        }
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
                if (speech.overMedia) {
                    speech.noticeActive = true
                    onPocketNotice(true)
                    if (!owns(speech)) return
                    acquireFocus(overMedia = true)
                } else if (hold?.pauseRequested == true || wasPlaying == false) acquireFocus()
                val result = runCatching {
                    speech.internalAudioActive = true
                    runCatching { onInternalAudioChanged(true) }
                    if (!owns(speech) || CallControlGateway.hasOngoingCall(app)) return@runCatching null
                    prepareSpeechLoudness(speech)
                    // Effect setup can cross a service callback; recheck just before speech.
                    if (!owns(speech) || CallControlGateway.hasOngoingCall(app)) return@runCatching null
                    engine?.setAudioAttributes(attributes(speech.overMedia))
                    engine?.speak(speech.text, TextToSpeech.QUEUE_FLUSH, Bundle().apply {
                        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f)
                        speech.audioSessionId?.let { putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, it) }
                    }, speech.id)
                }.getOrNull()
                if (result != TextToSpeech.SUCCESS) finish(speech, false)
            }
        }
        checkPause.run()
    }

    private fun prepareSpeechLoudness(speech: Speech) {
        if (speech.audioSessionId != null) return
        val session = runCatching { manager.generateAudioSessionId() }.getOrNull()
            ?.takeIf { it > 0 } ?: return
        speech.audioSessionId = session
        // The gain belongs only to this utterance. Never change a shared stream,
        // unmute the device, or restore over a user's volume-button adjustment.
        val effect = runCatching { LoudnessEnhancer(session) }.getOrNull() ?: return
        val enabled = runCatching {
            effect.setTargetGain(SPEECH_GAIN_MB)
            effect.setEnabled(true) == AudioEffect.SUCCESS
        }.getOrDefault(false)
        if (enabled) speech.loudnessEnhancer = effect
        else runCatching { effect.release() }
        // Unsupported effects fall back to ordinary full-volume TTS.
    }

    private fun completeUtterance(id: String?, success: Boolean) {
        main.post { active?.takeIf { it.id == id }?.let { finish(it, success) } }
    }

    private fun attributes(overMedia: Boolean = false) = AudioAttributes.Builder()
        .setUsage(if (overMedia) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private fun acquireFocus(overMedia: Boolean = false) {
        val gain = if (overMedia) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        val request = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(attributes(overMedia)).setOnAudioFocusChangeListener { }.build()
        if (runCatching { manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
                .getOrDefault(false)) focus = request
    }

    private fun owns(speech: Speech) = !closed && active === speech && ControlOwnership.isCurrent(speech.lease)

    private fun finish(speech: Speech, success: Boolean, notify: Boolean = true) {
        if (active !== speech) return
        active = null
        main.removeCallbacks(speech.timeout)
        runCatching { engine?.stop() }
        speech.loudnessEnhancer?.let { runCatching { it.release() } }
        speech.loudnessEnhancer = null
        speech.audioSessionId = null
        focus?.let { runCatching { manager.abandonAudioFocusRequest(it) } }
        focus = null
        if (speech.internalAudioActive) {
            speech.internalAudioActive = false
            runCatching { onInternalAudioChanged(false) }
        }
        if (speech.noticeActive) {
            speech.noticeActive = false
            onPocketNotice(false)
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

    private inner class Speech(
        val id: String, val text: String, val lease: ControlLease,
        val done: (Boolean) -> Unit, val overMedia: Boolean
    ) {
        var started = false
        var internalAudioActive = false
        var noticeActive = false
        var hold: MediaControlGateway.HandsFreeMediaHold? = null
        var audioSessionId: Int? = null
        var loudnessEnhancer: LoudnessEnhancer? = null
        val timeout = Runnable { finish(this, false) }
    }

    private companion object {
        const val MAX_ANNOUNCEMENT_MS = 12_000L
        const val SPEECH_RATE = 1.05f
        const val SPEECH_PITCH = 1.02f
        const val SPEECH_GAIN_MB = 200 // At most +2 dB, with the platform effect's limiter.
    }
}
