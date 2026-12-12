package com.praveen.ridernotes.recording

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.praveen.ridernotes.voice.LockScreenVoiceCommandDetector
import com.praveen.ridernotes.voice.VoiceCommand
import java.util.concurrent.atomic.AtomicBoolean

/** Waits for a command without writing microphone samples to a file. */
internal class HandsFreeCommandCapture(
    context: Context,
    private val onCommand: (VoiceCommand) -> Unit,
    private val onReady: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onClosed: () -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val resetRequested = AtomicBoolean(false)
    // The microphone reader also owns the detector, including its release.
    private var detector: LockScreenVoiceCommandDetector? = null
    private val microphone = HandsFreeMicrophone(
        context,
        onPcm = ::accept,
        onReady = {
            detector = LockScreenVoiceCommandDetector(context)
            postIfOpen(onReady)
        },
        onFailure = { message -> postIfOpen { onFailure(message) } },
        onClosed = {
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
        if (resetRequested.getAndSet(false)) active.reset()
        val command = active.accept(samples, count) ?: return
        if (paused.compareAndSet(false, true)) postIfOpen { onCommand(command) }
    }

    private fun postIfOpen(action: () -> Unit) {
        main.post { if (!closed.get()) action() }
    }
}
