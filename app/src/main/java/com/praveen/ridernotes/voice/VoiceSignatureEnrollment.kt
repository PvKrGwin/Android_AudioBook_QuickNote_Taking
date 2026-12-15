package com.praveen.ridernotes.voice

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.praveen.ridernotes.call.CallControlGateway
import com.praveen.ridernotes.recording.ControlLease
import com.praveen.ridernotes.recording.ControlOperation
import com.praveen.ridernotes.recording.ControlOwner
import com.praveen.ridernotes.recording.ControlOwnership
import com.praveen.ridernotes.recording.HandsFreeMicrophone
import com.praveen.ridernotes.recording.HandsFreeSession
import java.util.concurrent.Executors
import java.util.Locale

/**
 * Foreground, explicitly requested sample capture. Reuses the verified
 * hands-free microphone routing and owns an exclusive manual input lease.
 * No recording file, cloud operation, or permanent microphone loop is created.
 */
internal class VoiceSignatureEnrollment(
    context: Context,
    private val onState: (State) -> Unit
) : AutoCloseable {
    data class State(
        val route: VoiceSignatureRoute = VoiceSignatureRoute.PHONE,
        val profile: VoiceSignatureProfile? = null,
        val busy: Boolean = true,
        val recording: Boolean = false,
        val message: String = "Loading private voice profile…"
    )

    private class Capture(
        val route: VoiceSignatureRoute,
        val phrase: VoiceSignaturePhrase,
        val lease: ControlLease,
        val profile: VoiceSignatureProfile,
        val testing: Boolean,
        val threshold: Int
    ) {
        lateinit var microphone: HandsFreeMicrophone
        val audio = FloatArray(16_000 * 4)
        @Volatile var ready = false
        @Volatile var cancelled = false
        @Volatile var complete = false
        @Volatile var failure: String? = null
        var used = 0 // microphone thread
    }

    private val app = context.applicationContext
    private val manager = app.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val store = VoiceSignatureStore(app)
    private val engine = VoiceSignatureEngine(app)
    private var recognizer: CommandWindowPcm? = null // worker owned
    private var state = State()
    private var active: Capture? = null // main owned
    private var timeout: Runnable? = null
    @Volatile private var disposed = false

    init { load(VoiceSignatureRoute.PHONE) }

    private fun publish(next: State) {
        state = next
        if (!disposed) onState(next)
    }

    fun select(route: VoiceSignatureRoute) {
        if (!state.busy && route != state.route) load(route)
    }

    private fun load(route: VoiceSignatureRoute) {
        publish(State(route = route))
        worker.execute {
            val result = runCatching { store.read(route) }
            main.post {
                if (!disposed) publish(State(route, result.getOrNull(), false, false,
                    result.fold({ "Select a phrase and capture samples in a quiet room." },
                        { "Saved voice profile unreadable. Delete it explicitly to enroll again." })))
            }
        }
    }

    fun retry(phrase: VoiceSignaturePhrase) = mutate("Retraining ${phrase.spoken}; saved samples unchanged.") { it.retry(phrase.id) }
    fun refreshAll() = mutate("All draft phrases refreshed for this microphone. Saved profile unchanged.") { it.refreshAll() }
    fun saveCompleted() = mutate("Completed phrases saved. Older samples for unfinished phrases retained.") { it.saveCompleted() }

    private fun mutate(message: String, transform: (VoiceSignatureProfile) -> VoiceSignatureProfile) {
        val profile = state.profile ?: return
        if (disposed || state.busy) return
        val route = state.route
        publish(state.copy(busy = true, message = "Saving local voice profile…"))
        worker.execute {
            val result = runCatching {
                transform(profile).also { store.write(route, it) }
            }
            main.post {
                if (!disposed) publish(State(route, result.getOrDefault(profile), false, false,
                    result.fold({ message }, { "Voice profile not changed: ${it.message ?: "storage error"}" })))
            }
        }
    }

    fun delete() {
        if (disposed || state.busy) return
        val route = state.route
        val before = state.profile
        publish(state.copy(busy = true, message = "Deleting this microphone profile…"))
        worker.execute {
            val result = runCatching { store.delete(route) }
            main.post {
                if (!disposed) publish(State(route, if (result.isSuccess) VoiceSignatureProfile() else before,
                    false, false, if (result.isSuccess) "Saved and draft profile deleted." else "Voice profile could not be deleted."))
            }
        }
    }

    private fun unsafeAudio(): Boolean =
        HandsFreeSession.state.value.isActive || CallControlGateway.hasOngoingCall(app) ||
            runCatching { manager.isMusicActive }.getOrDefault(true)

    fun capture(phrase: VoiceSignaturePhrase, test: Boolean, threshold: Int) {
        val profile = state.profile ?: return
        if (disposed || state.busy || active != null) return
        if (test && profile.saved[phrase.id]?.size != VOICE_SIGNATURE_SAMPLES) return
        if (!test && profile.draft[phrase.id].orEmpty().size >= VOICE_SIGNATURE_SAMPLES) return
        if (unsafeAudio()) {
            publish(state.copy(message = "Stop hands-free listening, calls and media before enrollment."))
            return
        }
        val lease = ControlOwnership.tryAcquire(ControlOwner.MANUAL, ControlOperation.INPUT)
        if (lease == null) {
            publish(state.copy(message = "Microphone is busy. Finish the current operation first."))
            return
        }
        val job = Capture(state.route, phrase, lease, profile, test, threshold)
        active = job
        publish(state.copy(busy = true, recording = true, message = "Preparing ${job.route.displayName}…"))
        try {
            job.microphone = HandsFreeMicrophone(
                context = app,
                echoCancelled = WakeListeningPreferences.read(app).echoCancelled,
                preferBluetoothWake = job.route == VoiceSignatureRoute.HEADSET,
                onReady = {
                    main.post {
                        if (active === job && !job.cancelled && !disposed) {
                            publish(state.copy(message = "Speak now: ${phrase.spoken}. Say it once, naturally."))
                            job.ready = true
                        }
                    }
                },
                onPcm = { pcm, count ->
                    if (job.ready && !job.cancelled && !job.complete) {
                        if (job.microphone.signatureRoute != job.route || !ControlOwnership.isCurrent(lease)) {
                            job.failure = "Selected microphone route changed."
                            job.cancelled = true
                            job.microphone.close()
                        } else {
                            val size = minOf(count, job.audio.size - job.used)
                            for (i in 0 until size) job.audio[job.used + i] = pcm[i] / 32768f
                            job.used += size
                            if (job.used == job.audio.size) {
                                job.complete = true
                                job.microphone.close()
                            }
                        }
                    }
                },
                onFailure = { reason -> job.failure = reason },
                onClosed = {
                    ControlOwnership.release(lease)
                    main.post { closedCapture(job) }
                }
            )
            job.microphone.start()
            val until = android.os.SystemClock.elapsedRealtime() + 12_000L
            timeout = object : Runnable {
                override fun run() {
                    if (active !== job || job.cancelled || job.complete || disposed) return
                    if (unsafeAudio() || android.os.SystemClock.elapsedRealtime() >= until) {
                        job.failure = "Enrollment interrupted or microphone preparation timed out."
                        job.cancelled = true
                        job.microphone.close()
                    } else main.postDelayed(this, 250L)
                }
            }.also { main.postDelayed(it, 250L) }
        } catch (_: Exception) {
            job.cancelled = true
            active = null
            ControlOwnership.release(lease)
            job.audio.fill(0f)
            publish(state.copy(busy = false, recording = false, message = "Could not start enrollment microphone."))
        }
    }

    private fun closedCapture(job: Capture) {
        if (active !== job || disposed) {
            job.audio.fill(0f)
            return
        }
        timeout?.let(main::removeCallbacks)
        timeout = null
        active = null
        if (job.cancelled || !job.complete || job.failure != null || unsafeAudio()) {
            job.audio.fill(0f)
            publish(state.copy(busy = false, recording = false,
                message = job.failure ?: "Sample cancelled or interrupted. Try again."))
            return
        }
        publish(state.copy(recording = false, message = "Checking phrase and voice quality offline…"))
        worker.execute {
            val result = runCatching {
                val trimmed = VoiceSignatureAudio.trimmed(job.audio)
                    ?: error("Sample too quiet, short, long or clipped. Speak naturally and clearly.")
                val words = try {
                    val decoder = recognizer ?: CommandWindowPcm(app).also { recognizer = it }
                    decoder.reset()
                    val pcm = ShortArray(trimmed.size) { (trimmed[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort() }
                    try {
                        decoder.accept(pcm, pcm.size)
                        decoder.finish()
                    } finally { pcm.fill(0) }
                } finally { trimmed.fill(0f) }
                require(VoiceSignatureCatalog.transcriptMatches(job.phrase, words)) {
                    "Heard '${words.take(100)}' rather than '${job.phrase.spoken}'. Repeat this sample."
                }
                val vector = engine.embedding(job.audio)
                    ?: error("Not enough usable voice information. Try a clear natural utterance.")
                if (job.testing) {
                    val decision = VoiceSignatureMatch.verify(job.profile, job.phrase.group, job.phrase.spoken,
                        vector, job.threshold)
                    val score = decision.score?.let { String.format(Locale.US, "%.2f", it) } ?: "unavailable"
                    job.profile to "${decision.detail} · similarity $score · test did not change saved samples."
                } else {
                    val next = job.profile.withSample(job.phrase.id, vector)
                    if (disposed) error("Enrollment closed")
                    store.write(job.route, next)
                    val n = next.draft[job.phrase.id].orEmpty().size
                    next to "${job.phrase.spoken}: $n / $VOICE_SIGNATURE_SAMPLES samples accepted. ${if (n == VOICE_SIGNATURE_SAMPLES) "Ready to save." else "Try another natural variation."}"
                }
            }
            job.audio.fill(0f)
            main.post {
                if (!disposed) {
                    val value = result.getOrNull()
                    publish(State(job.route, value?.first ?: job.profile, false, false,
                        value?.second ?: result.exceptionOrNull()?.message ?: "Sample rejected. Try again."))
                }
            }
        }
    }

    fun cancelCapture() {
        val job = active ?: return
        job.cancelled = true
        job.failure = "Sample cancelled. Saved profile unchanged."
        job.microphone.close()
    }

    override fun close() {
        if (disposed) return
        disposed = true
        timeout?.let(main::removeCallbacks)
        timeout = null
        active?.let { job ->
            job.cancelled = true
            job.microphone.close()
        }
        worker.execute {
            runCatching { recognizer?.close() }
            runCatching { engine.close() }
        }
        worker.shutdown()
    }
}
