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
    private val onResult: (LockScreenVoiceCommandDetector.Result, ControlLease) -> Unit,
    private val onReady: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onClosed: () -> Unit,
    private val onDiagnostics: (String) -> Unit = {},
    private val onWakeStatus: (String) -> Unit = {}
) {
    private val appContext = context.applicationContext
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
    @Volatile private var directBackWindow = false
    private val windowLock = Any()
    private var windowGeneration = 0L
    private var windowLease: ControlLease? = null
    private var scribProbe: ScribCommandProbe? = null // Main-thread-owned, one per submission.
    private val commandAudio = RecentVoiceSamples(16000 * 4)
    private val inlineBackAudio = InlineBackCommandCapture()
    private var speechStart = -1L
    private var quiet = 0
    private val expiry = Runnable {
        endWindow()
        if (!paused.get() && !closed.get()) onWakeStatus("Waiting for “Chit-Chat Notes” or “Chit-Chat Back”.")
    }

    private fun beginWindow(directBack: Boolean, after: Long, until: Long): Long? =
        synchronized(windowLock) {
            if (closed.get() || paused.get() || commandUntil != 0L) return@synchronized null
            val lease = ControlOwnership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT)
                ?: return@synchronized null
            windowGeneration++
            windowLease = lease
            directBackWindow = directBack
            commandAfter = after
            commandUntil = until
            submitted = false
            windowGeneration
        }

    private fun isCurrentWindow(generation: Long): Boolean = synchronized(windowLock) {
        windowGeneration == generation && commandUntil != 0L &&
            windowLease?.let(ControlOwnership::isCurrent) == true &&
            !closed.get() && !paused.get() && SystemClock.elapsedRealtime() <= commandUntil
    }

    private fun finishCommand(generation: Long, command: VoiceCommand?) {
        if (!isCurrentWindow(generation) || !paused.compareAndSet(false, true)) return
        val lease = synchronized(windowLock) { windowLease } ?: return
        // The service keeps this exact input lease through command acknowledgement
        // or promotes it into a recording. Closing this window must not release it.
        endWindow(releaseLease = false)
        if (command != null) onResult(LockScreenVoiceCommandDetector.Result.Command(command), lease)
        else onResult(LockScreenVoiceCommandDetector.Result.Unclear, lease)
    }

    private fun submitAudio(samples: FloatArray, directBack: Boolean) {
        val generation = synchronized(windowLock) {
            if (closed.get() || paused.get() || submitted || commandUntil == 0L ||
                directBackWindow != directBack) return
            submitted = true
            windowGeneration
        }
        postIfOpen {
            if (!isCurrentWindow(generation) || !submitted) return@postIfOpen
            // A callback belongs to exactly this window. Closing/recreating the probe also
            // prevents its old 12-second lease from silently swallowing a later request.
            scribProbe?.close()
            val probe = ScribCommandProbe(appContext) { text ->
                if (!isCurrentWindow(generation) || !submitted) return@ScribCommandProbe
                scribText = text
                if (text == "Scrib: decoding…") return@ScribCommandProbe
                val command = if (directBack) VoiceCommand.parseShortBack(text)
                    else VoiceCommand.parseAfterWake(text)
                finishCommand(generation, command)
            }
            scribProbe = probe
            probe.submit(samples)
        }
    }

    private fun rejectIncompleteCommand(directBack: Boolean) {
        val generation = synchronized(windowLock) {
            if (closed.get() || paused.get() || submitted || commandUntil == 0L ||
                directBackWindow != directBack) return
            // Claim completion before posting to the main thread, just as a PCM
            // submission does. Later chunks cannot queue duplicate failures.
            submitted = true
            windowGeneration
        }
        postIfOpen { finishCommand(generation, null) }
    }

    private fun wake() {
        postIfOpen {
            // Do not feed the acknowledgement sound into command recognition.
            val generation = beginWindow(false, Long.MAX_VALUE, SystemClock.elapsedRealtime() + 20000L)
                ?: return@postIfOpen
            resetRequested.set(true)
            focusHeld = runCatching { manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }.getOrDefault(false)
            wakeCueStatus = "Playing wake cue"
            onWakeStatus("Wake detected · playing acknowledgement")
            wakePrompt.playResource(
                R.raw.cue_hands_free_wake_beep,
                onFinished = { openCommandWindow(generation, "Wake cue playback completed", 80L) },
                onFailure = {
                    val started = runCatching {
                        tone = ToneGenerator(AudioManager.STREAM_MUSIC, 100)
                        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 300) == true
                    }.getOrDefault(false)
                    openCommandWindow(
                        generation,
                        if (started) "Fallback tone started" else "Wake cue unavailable",
                        if (started) 350L else 0L
                    )
                }
            )
        }
    }

    /** Called on the PCM thread: retain the spoken prefix before posting any UI work. */
    private fun beginInlineBack() {
        val now = SystemClock.elapsedRealtime()
        val generation = beginWindow(true, now, now + 18000L) ?: return
        if (!inlineBackAudio.begin()) {
            postIfOpen { finishCommand(generation, null) }
            return
        }
        // No acknowledgement beep or reset here: Back 20 may still be being spoken.
        wakeCueStatus = "Inline Back shortcut · retaining complete phrase"
        scribText = "Finishing Chit-Chat Back phrase"
        postIfOpen {
            if (!isCurrentWindow(generation)) return@postIfOpen
            focusHeld = runCatching { manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }.getOrDefault(false)
            onWakeStatus("Chit-Chat Back detected · finishing the command.")
            main.removeCallbacks(expiry)
            main.postDelayed(expiry, (commandUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        }
    }

    private fun openCommandWindow(generation: Long, cue: String, delayMs: Long) {
        if (!isCurrentWindow(generation)) return
        wakeCueStatus = cue
        commandAfter = SystemClock.elapsedRealtime() + delayMs
        commandUntil = commandAfter + 15000L
        resetRequested.set(true)
        scribText = "Wake detected · say command"
        onWakeStatus("Wake detected · say “Record” or another command.")
        main.removeCallbacks(expiry)
        main.postDelayed(expiry, delayMs + 15000L)
    }

    private fun endWindow(releaseLease: Boolean = true) {
        val lease = synchronized(windowLock) {
            val previous = windowLease
            windowGeneration++
            windowLease = null
            commandUntil = 0L
            commandAfter = 0L
            submitted = false
            directBackWindow = false
            previous
        }
        wakePrompt.cancel()
        scribProbe?.close()
        scribProbe = null
        resetRequested.set(true)
        main.removeCallbacks(expiry)
        runCatching { tone?.release() }
        tone = null
        if (focusHeld) runCatching { manager.abandonAudioFocusRequest(focus) }
        focusHeld = false
        if (releaseLease && lease != null) ControlOwnership.release(lease)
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
        if (speechStart >= 0) {
            when (commandUtteranceDecision(commandAudio.sampleCount - speechStart, quiet)) {
                CommandUtteranceDecision.Complete -> submitAudio(commandAudio.since(speechStart), directBack = false)
                CommandUtteranceDecision.TooLong -> rejectIncompleteCommand(directBack = false)
                CommandUtteranceDecision.KeepListening -> Unit
            }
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
            postIfOpen {
                if (directBackWindow) endWindow()
                onDiagnostics(label + " · route changed")
            }
        },
        onReady = {
            detector = ChitChatWakePcm(context, wakeOptions.threshold)
            postIfOpen(onReady)
        },
        onFailure = { message -> postIfOpen { onFailure(message) } },
        onClosed = {
            main.post { endWindow() }
            inlineBackAudio.close()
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
        if (closed.get() || ControlOwnership.snapshot.lease != null) return
        resetRequested.set(true)
        paused.set(false)
    }

    fun ownsLease(lease: ControlLease): Boolean = synchronized(windowLock) {
        windowLease == lease && ControlOwnership.isCurrent(lease)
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
            inlineBackAudio.reset()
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
        when {
            directBackWindow -> {
                if (!submitted) when (val result = inlineBackAudio.accept(samples, count)) {
                    is InlineBackCommandCapture.Result.Audio -> submitAudio(result.samples, directBack = true)
                    InlineBackCommandCapture.Result.TooLong -> rejectIncompleteCommand(directBack = true)
                    null -> Unit
                }
            }
            commandUntil != 0L -> captureCommand(samples, count)
            else -> {
                inlineBackAudio.accept(samples, count)
                if (active.accept(samples, count)) {
                    if (active.lastMatchedKeyword == ChitChatWakePcm.BACK_SHORTCUT_KEYWORD) beginInlineBack()
                    else wake()
                }
            }
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastDiagnosticAt >= 500L && sampleCount > 0) {
            val rms = sqrt(energy / sampleCount.toDouble()) / 32768.0
            val db = (20 * log10(rms.coerceAtLeast(0.000001))).toInt()
            val info = "$microphoneLabel\nRMS $db dBFS · PCM peak $peak / 32768 · session peak $sessionPeak\n" +
                "Chit-Chat keyword spotter · decoded frames: ${active.decodedFrames} · threshold: ${active.threshold}\n" +
                "Mode: ${if (directBackWindow) "Inline Back phrase" else if (commandUntil == 0L) "Waiting for Chit-Chat Notes / Chit-Chat Back" else "Command window"}\nWake cue: $wakeCueStatus\nScrib: $scribText"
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

internal enum class CommandUtteranceDecision { KeepListening, Complete, TooLong }

/** A time cap is a refusal, never an endpoint that can cut Back 20 into default Back. */
internal fun commandUtteranceDecision(utteranceSamples: Long, quietSamples: Int): CommandUtteranceDecision = when {
    quietSamples >= 8_000 -> CommandUtteranceDecision.Complete
    utteranceSamples >= 48_000 -> CommandUtteranceDecision.TooLong
    else -> CommandUtteranceDecision.KeepListening
}

