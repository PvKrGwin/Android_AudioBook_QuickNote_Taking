package com.praveen.ridernotes.recording

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.ToneGenerator
import com.praveen.ridernotes.R
import com.praveen.ridernotes.voice.VoiceCommand
import com.praveen.ridernotes.voice.ChitChatWakePcm
import com.praveen.ridernotes.voice.WakeListeningPreferences
import com.praveen.ridernotes.voice.RecentVoiceSamples
import kotlin.math.sqrt
import kotlin.math.log10
import com.praveen.ridernotes.voice.LockScreenVoiceCommandDetector
import com.praveen.ridernotes.voice.ScribCommandProbe
import java.util.concurrent.atomic.AtomicBoolean

/** Waits for a command without writing microphone samples to a file. */
internal class HandsFreeCommandCapture(
    context: Context,
    private val onResult: (LockScreenVoiceCommandDetector.Result) -> Unit,
    private val onReady: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onClosed: () -> Unit,
    private val onDiagnostics: (String) -> Unit = {},
    private val onWakeStatus: (String) -> Unit = {}
) {
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val resetRequested = AtomicBoolean(false)
    // The microphone reader also owns the detector, including its release.
    private var lastDiagnosticAt = 0L
    private var energy = 0.0
    private var sampleCount = 0L
    private var peak = 0
    private var sessionPeak = 0
    private val wakeOptions = WakeListeningPreferences.read(context)
    private var microphoneLabel = "Microphone route pending"
    @Volatile private var scribText = "No Scrib result yet"
    private val manager = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).build())
        .setOnAudioFocusChangeListener { }.build()
    private var focusHeld = false
    private var tone: ToneGenerator? = null
    private val wakePrompt = RecordingAnnouncement(context, commandCue = true)
    @Volatile private var wakeCueStatus = "Not triggered yet"
    @Volatile private var commandUntil = 0L
    @Volatile private var commandAfter = 0L
    @Volatile private var submitted = false
    private val commandAudio = RecentVoiceSamples(16000 * 4)
    private var speechStart = -1L
    private var quiet = 0
    private val expiry = Runnable {
        endWindow()
        if (!paused.get() && !closed.get()) onWakeStatus("Waiting for “Chit-Chat Notes”.")
    }
    private val scribProbe = ScribCommandProbe(context) { text ->
        scribText = text
        if (!closed.get() && !paused.get() && submitted && SystemClock.elapsedRealtime() <= commandUntil) {
            if (text == "Scrib: decoding…") return@ScribCommandProbe
            val command = VoiceCommand.parseAfterWake(text)
            endWindow()
            if (paused.compareAndSet(false, true)) {
                if (command != null) onResult(LockScreenVoiceCommandDetector.Result.Command(command))
                else onResult(LockScreenVoiceCommandDetector.Result.Unclear)
            }
        }
    }

    private fun wake() {
        postIfOpen {
            if (paused.get() || commandUntil != 0L) return@postIfOpen
            // Do not feed the acknowledgement sound into command recognition.
            commandAfter = Long.MAX_VALUE
            commandUntil = SystemClock.elapsedRealtime() + 20000L
            submitted = false
            resetRequested.set(true)
            focusHeld = runCatching { manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }.getOrDefault(false)
            wakeCueStatus = "Playing wake cue"
            onWakeStatus("Wake detected · playing acknowledgement")
            wakePrompt.playResource(
                R.raw.cue_hands_free_wake_beep,
                onFinished = { openCommandWindow("Wake cue playback completed", 80L) },
                onFailure = {
                    val started = runCatching {
                        tone = ToneGenerator(AudioManager.STREAM_MUSIC, 100)
                        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 300) == true
                    }.getOrDefault(false)
                    openCommandWindow(
                        if (started) "Fallback tone started" else "Wake cue unavailable",
                        if (started) 350L else 0L
                    )
                }
            )
        }
    }

    private fun openCommandWindow(cue: String, delayMs: Long) {
        if (closed.get() || paused.get() || commandUntil == 0L) return
        wakeCueStatus = cue
        commandAfter = SystemClock.elapsedRealtime() + delayMs
        commandUntil = commandAfter + 15000L
        resetRequested.set(true)
        scribText = "Wake detected · say command"
        onWakeStatus("Wake detected · say “Record” or another command.")
        main.removeCallbacks(expiry)
        main.postDelayed(expiry, delayMs + 15000L)
    }

    private fun endWindow() {
        commandUntil = 0L
        commandAfter = 0L
        wakePrompt.cancel()
        submitted = false
        resetRequested.set(true)
        main.removeCallbacks(expiry)
        runCatching { tone?.release() }
        tone = null
        if (focusHeld) runCatching { manager.abandonAudioFocusRequest(focus) }
        focusHeld = false
    }

    private fun captureCommand(samples: ShortArray, count: Int) {
        if (submitted || SystemClock.elapsedRealtime() < commandAfter) return
        val wave = FloatArray(count) { samples[it] / 32768f }
        commandAudio.append(wave)
        val rms = sqrt(wave.sumOf { (it * it).toDouble() } / count)
        if (rms >= 0.006) {
            if (speechStart < 0) speechStart = (commandAudio.sampleCount - count - 3200).coerceAtLeast(0)
            quiet = 0
        } else if (speechStart >= 0) quiet += count
        if (speechStart >= 0 && (quiet >= 8000 || commandAudio.sampleCount - speechStart >= 48000)) {
            submitted = true
            scribProbe.submit(commandAudio.since(speechStart))
        }
    }
    private var detector: ChitChatWakePcm? = null
    private val microphone = HandsFreeMicrophone(
        context,
        onPcm = ::accept,
        echoCancelled = wakeOptions.echoCancelled,
        onRoute = { label ->
            microphoneLabel = label
            resetRequested.set(true)
            postIfOpen { onDiagnostics(label + " · route changed") }
        },
        onReady = {
            detector = ChitChatWakePcm(context, wakeOptions.threshold)
            postIfOpen(onReady)
        },
        onFailure = { message -> postIfOpen { onFailure(message) } },
        onClosed = {
            main.post { endWindow() }
            scribProbe.close()
            runCatching { detector?.close() }
            main.post(onClosed)
        }
    )

    fun start() = microphone.start()

    fun pauseForAnnouncement(): Boolean {
        val changed = paused.compareAndSet(false, true)
        if (changed) main.post { endWindow() }
        return changed
    }

    fun continueListening() {
        resetRequested.set(true)
        paused.set(false)
    }

    fun close() {
        if (closed.compareAndSet(false, true)) microphone.close()
    }

    private fun accept(samples: ShortArray, count: Int) {
        if (closed.get() || paused.get()) return
        val active = detector ?: return
        if (resetRequested.getAndSet(false)) {
            active.reset()
            commandAudio.clear()
            speechStart = -1L
            quiet = 0
            energy = 0.0
            sampleCount = 0L
            peak = 0
            sessionPeak = 0
        }
        for (i in 0 until count) {
            val value = samples[i].toInt()
            energy += value.toDouble() * value
            peak = maxOf(peak, kotlin.math.abs(value))
        }
        sampleCount += count
        sessionPeak = maxOf(sessionPeak, peak)
        // Report the scores after inference, not before the latest audio chunk.
        if (commandUntil != 0L) captureCommand(samples, count)
        else if (active.accept(samples, count)) wake()
        val now = SystemClock.elapsedRealtime()
        if (now - lastDiagnosticAt >= 500L && sampleCount > 0) {
            val rms = sqrt(energy / sampleCount.toDouble()) / 32768.0
            val db = (20 * log10(rms.coerceAtLeast(0.000001))).toInt()
            val info = "$microphoneLabel\nRMS $db dBFS · PCM peak $peak / 32768 · session peak $sessionPeak\n" +
                "Chit-Chat keyword spotter · decoded frames: ${active.decodedFrames} · threshold: ${active.threshold}\n" +
                "Mode: ${if (commandUntil == 0L) "Waiting for Chit-Chat Notes" else "Command window"}\nWake cue: $wakeCueStatus\nScrib: $scribText"
            postIfOpen { if (!paused.get()) onDiagnostics(info) }
            lastDiagnosticAt = now
            energy = 0.0
            sampleCount = 0L
            peak = 0
        }
    }

    private fun postIfOpen(action: () -> Unit) {
        main.post { if (!closed.get()) action() }
    }
}

