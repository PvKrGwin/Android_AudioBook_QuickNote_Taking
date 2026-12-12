package com.praveen.ridernotes.recording

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
    private val onDiagnostics: (String) -> Unit = {}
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
    private var microphoneLabel = "Microphone route pending"
    @Volatile private var scribText = "No Scrib result yet"
    private val scribProbe = ScribCommandProbe(context) { scribText = it }
    private var detector: LockScreenVoiceCommandDetector? = null
    private val microphone = HandsFreeMicrophone(
        context,
        onPcm = ::accept,
        onRoute = { label ->
            microphoneLabel = label
            resetRequested.set(true)
            postIfOpen { onDiagnostics(label + " · route changed") }
        },
        onReady = {
            detector = LockScreenVoiceCommandDetector(context, scribProbe::submit)
            postIfOpen(onReady)
        },
        onFailure = { message -> postIfOpen { onFailure(message) } },
        onClosed = {
            scribProbe.close()
            runCatching { detector?.close() }
            main.post(onClosed)
        }
    )

    fun start() = microphone.start()

    fun pauseForAnnouncement(): Boolean = paused.compareAndSet(false, true)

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
            energy = 0.0
            sampleCount = 0L
            peak = 0
        }
        for (i in 0 until count) {
            val value = samples[i].toInt()
            energy += value.toDouble() * value
            peak = maxOf(peak, kotlin.math.abs(value))
        }
        sampleCount += count
        val now = SystemClock.elapsedRealtime()
        if (now - lastDiagnosticAt >= 500L && sampleCount > 0) {
            val rms = sqrt(energy / sampleCount.toDouble()) / 32768.0
            val db = (20 * log10(rms.coerceAtLeast(0.000001))).toInt()
            val info = "$microphoneLabel · RMS $db dBFS · peak $peak · offline detector running\nLast speech: ${active.lastTranscript}\nScrib: $scribText"
            postIfOpen { if (!paused.get()) onDiagnostics(info) }
            lastDiagnosticAt = now
            energy = 0.0
            sampleCount = 0L
            peak = 0
        }
        val result = active.accept(samples, count) ?: return
        if (paused.compareAndSet(false, true)) postIfOpen { onResult(result) }
    }

    private fun postIfOpen(action: () -> Unit) {
        main.post { if (!closed.get()) action() }
    }
}
