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
        val message: String = "Loading private voice profile…",
        val validating: Boolean = false,
        val readyForSpeech: Boolean = false,
        val review: SampleReview? = null
    )

    data class SampleReview(
        val intended: String,
        val observation: VoiceSignatureObservation,
        val scribStatus: String?,
        val testing: Boolean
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

    /** Main-thread identity for one captured utterance, including its fallback. */
    private class Validation(val capture: Capture) {
        var prepared: PreparedSample? = null
        var probe: ScribCommandProbe? = null
        var finishing = false
        @Volatile var cancelled = false
    }

    private class PreparedSample(
        val localWords: String?,
        val embedding: FloatArray,
        val acoustics: VoiceSignatureAcoustics,
        val trajectory: WakeTrajectory?,
        var fallbackAudio: FloatArray?
    ) {
        fun eraseAudio() {
            fallbackAudio?.fill(0f)
            fallbackAudio = null
        }

        fun erase() {
            eraseAudio()
            embedding.fill(0f)
        }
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
    private var validation: Validation? = null // main owned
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
        publish(state.copy(busy = true, recording = true, readyForSpeech = false, message = "Preparing ${job.route.displayName}…"))
        try {
            job.microphone = HandsFreeMicrophone(
                context = app,
                echoCancelled = WakeListeningPreferences.read(app).echoCancelled,
                preferBluetoothWake = job.route == VoiceSignatureRoute.HEADSET,
                onReady = {
                    main.post {
                        if (active === job && !job.cancelled && !disposed) {
                            publish(state.copy(readyForSpeech = true, message = "Speak now: ${phrase.spoken}. Say it once, naturally."))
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
        val check = Validation(job)
        validation = check
        publish(state.copy(recording = false, readyForSpeech = false, validating = true,
            message = "Checking phrase and voice quality offline…"))
        worker.execute {
            val result = runCatching { prepareSample(job) }
            main.post {
                val sample = result.getOrNull()
                if (!isCurrent(check)) {
                    sample?.erase()
                    return@post
                }
                if (sample == null) {
                    rejectValidation(check, result.exceptionOrNull()?.message ?: "Sample rejected. Try again.")
                    return@post
                }
                check.prepared = sample
                verifyWithScrib(check, sample)
            }
        }
    }

    private fun isCurrent(check: Validation): Boolean =
        !disposed && validation === check && !check.cancelled

    /** Quality and speaker evidence are mandatory, irrespective of the text decoder. */
    private fun prepareSample(job: Capture): PreparedSample {
        try {
            val trimmed = VoiceSignatureAudio.trimmed(job.audio)
                ?: error("Sample too quiet, short, long or clipped. Speak naturally and clearly.")
            var retained = false
            try {
                val words = decodeLocally(trimmed)?.takeIf { it.length <= 2048 }
                val acoustics = VoiceSignatureAcousticAnalyzer.analyze(trimmed)
                // Every captured block was checked against job.route before copying.
                // The microphone has closed by now, so use that verified input.
                val trajectory = if (job.phrase.collectsWakeTiming(job.route, job.testing))
                    WakeTrajectoryDsp.extract(trimmed) else null
                val vector = engine.embedding(job.audio)
                    ?: error("Not enough usable voice information. Try a clear natural utterance.")
                retained = true
                return PreparedSample(words, vector, acoustics, trajectory, trimmed)
            } finally {
                if (!retained) trimmed.fill(0f)
            }
        } finally { job.audio.fill(0f) }
    }

    private fun decodeLocally(audio: FloatArray): String? = runCatching {
        val decoder = recognizer ?: CommandWindowPcm(app).also { recognizer = it }
        decoder.reset()
        val pcm = ShortArray(audio.size) { (audio[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort() }
        try {
            decoder.accept(pcm, pcm.size)
            decoder.finish()
        } finally { pcm.fill(0) }
    }.getOrElse {
        // A missing/failing local recognizer should not prevent the existing
        // approved offline Scrib service from checking this same utterance.
        runCatching { recognizer?.close() }
        recognizer = null
        null
    }

    private fun verifyWithScrib(check: Validation, sample: PreparedSample) {
        if (!isCurrent(check)) return
        val audio = sample.fallbackAudio
        if (audio == null) {
            rejectValidation(check, "Enrollment audio unavailable. Record this sample again.")
            return
        }
        publish(state.copy(message = "Capturing both recognizers' interpretations of '${check.capture.phrase.spoken}'…"))
        try {
            val probe = ScribCommandProbe(app) { words ->
                if (!isCurrent(check) || check.finishing || state.review != null) return@ScribCommandProbe
                if (words == "Scrib: decoding…") return@ScribCommandProbe
                val result = when {
                    words.isBlank() || words == "(No speech decoded)" -> "" to null
                    !com.praveen.ridernotes.recording.isDecodedScribText(words) -> null to words.take(160)
                    words.length > 2048 -> null to "Decoder output too long"
                    else -> words to null
                }
                presentReview(check, result.first, result.second)
            }
            check.probe = probe
            // The approved offline Binder service receives only this trimmed
            // sample; the note queue still owns its existing priority.
            probe.submit(audio)
        } catch (_: Exception) {
            presentReview(check, null, "Scrib could not start")
        } finally {
            sample.eraseAudio()
        }
    }

    private fun presentReview(check: Validation, scribWords: String?, scribStatus: String?) {
        if (!isCurrent(check) || check.finishing || state.review != null) return
        val sample = check.prepared ?: return
        sample.eraseAudio()
        check.probe?.close()
        check.probe = null
        val observation = VoiceSignatureObservation(sample.localWords, scribWords, sample.acoustics, sample.trajectory)
        publish(state.copy(validating = false,
            message = "Confirm what you actually said. Different decoder words are useful training data.",
            review = SampleReview(check.capture.phrase.spoken, observation, scribStatus, check.capture.testing)))
    }

    /** Explicit foreground confirmation supplies the label, not either recognizer. */
    fun confirmSample() {
        val check = validation ?: return
        val review = state.review ?: return
        if (!isCurrent(check) || check.finishing || review.intended != check.capture.phrase.spoken) return
        if (unsafeAudio()) {
            rejectValidation(check, "Training was interrupted. Record a fresh sample.")
            return
        }
        acceptValidation(check, review.observation)
    }

    private fun rejectValidation(check: Validation, message: String) {
        if (!isCurrent(check) || check.finishing) return
        validation = null
        check.cancelled = true
        check.probe?.close()
        check.probe = null
        check.prepared?.erase()
        check.prepared = null
        publish(State(check.capture.route, check.capture.profile, false, false, message))
    }

    /** User-confirmed label plus quality-screened acoustic evidence; no spelling gate. */
    private fun acceptValidation(check: Validation, observation: VoiceSignatureObservation) {
        if (!isCurrent(check) || check.finishing) return
        val sample = check.prepared ?: return
        val job = check.capture
        check.finishing = true
        check.prepared = null
        check.probe?.close()
        check.probe = null
        sample.eraseAudio()
        publish(state.copy(validating = false, review = null,
            message = "Checking personal voice consistency…"))
        worker.execute {
            val result = runCatching {
                kotlin.check(!disposed && !check.cancelled) { "Enrollment closed" }
                if (job.testing) {
                    val spectrum = if (job.phrase.group.endsWith("_wake"))
                        VoiceSignatureSpectralMatch.referenceScore(job.profile, setOf(job.phrase.id),
                            sample.acoustics.bandFractions) else null
                    val decision = VoiceSignatureMatch.verify(job.profile, job.phrase.group, job.phrase.spoken,
                        sample.embedding, job.threshold, knownWakeSpectrum = spectrum)
                    job.profile to "${decision.detail} · ${decision.scores()} / ${job.threshold / 100.0} · saved samples unchanged."
                } else {
                    val next = job.profile.withSample(job.phrase.id, sample.embedding, observation)
                    kotlin.check(!disposed && !check.cancelled) { "Enrollment closed" }
                    store.write(job.route, next)
                    val n = next.draft[job.phrase.id].orEmpty().size
                    next to "${job.phrase.spoken}: $n / $VOICE_SIGNATURE_SAMPLES samples accepted. ${if (n == VOICE_SIGNATURE_SAMPLES) "Ready to save." else "Try another natural variation."}"
                }
            }
            sample.erase()
            main.post {
                if (isCurrent(check)) {
                    validation = null
                    val value = result.getOrNull()
                    publish(State(job.route, value?.first ?: job.profile, false, false,
                        value?.second ?: result.exceptionOrNull()?.message ?: "Sample rejected. Try again."))
                }
            }
        }
    }

    fun cancelCapture() {
        val job = active
        if (job != null) {
            job.cancelled = true
            job.failure = "Sample cancelled. Saved profile unchanged."
            job.microphone.close()
        } else {
            validation?.let { rejectValidation(it, "Sample cancelled. Saved profile unchanged.") }
        }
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
        validation?.let { check ->
            check.cancelled = true
            check.probe?.close()
            check.probe = null
            check.prepared?.erase()
            check.prepared = null
        }
        validation = null
        worker.execute {
            runCatching { recognizer?.close() }
            runCatching { engine.close() }
        }
        worker.shutdown()
    }
}
