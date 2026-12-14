package com.praveen.ridernotes.transcription

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.praveen.ridernotes.cloud.PhoneMediaStorage
import com.praveen.ridernotes.recording.SavedVoiceNote
import com.praveen.ridernotes.recording.SavedVoiceNoteRepository
import java.io.File
import java.util.concurrent.Executors

/**
 * Reconciles saved metadata with Scrib while the activity is open. Downloads are serial;
 * admissions run on the main thread and always recheck the engine's current state.
 */
class TranscriptionBacklog internal constructor(
    private val access: TranscriptionBacklogAccess,
    private val dispatcher: TranscriptionBacklogDispatcher,
    private val isWriteLocked: () -> Boolean,
    private val onChanged: () -> Unit,
    private val now: () -> Long
) {
    constructor(context: Context, isWriteLocked: () -> Boolean, onChanged: () -> Unit) : this(
        AndroidTranscriptionBacklogAccess(context.applicationContext),
        AndroidTranscriptionBacklogDispatcher(),
        isWriteLocked,
        onChanged,
        System::currentTimeMillis
    )

    private class Scan(val generation: Long, val manual: Boolean) {
        var notes: List<SavedVoiceNote> = emptyList()
        var index = 0
        var added = 0
        var alreadyQueued = 0
        var missing = 0
        var downloadFailures = 0
        var nextRetryAt: Long? = null
    }

    @Volatile private var running = false
    @Volatile private var generation = 0L
    private var scan: Scan? = null
    private var scanRequested = false
    private var manualRequested = false
    private var scheduled: BacklogCancellation? = null
    private var message = ""
    private var observedQueue: BacklogQueueIdentity? = null
    private val statusListener: () -> Unit = {
        dispatcher.main {
            if (running) {
                val latest = access.queueIdentity()
                if (latest != observedQueue) {
                    observedQueue = latest
                    requestScan()
                }
            }
        }
    }

    fun start() = dispatcher.main {
        if (!running) {
            running = true
            generation++
            observedQueue = access.queueIdentity()
            access.addStatusListener(statusListener)
            requestScan()
        }
    }

    /** Stop future work; an admitted Scrib job continues independently of this activity. */
    fun stop() = dispatcher.main {
        if (running) access.removeStatusListener(statusListener)
        running = false
        generation++
        scheduled?.cancel()
        scheduled = null
        scan = null
        scanRequested = false
        manualRequested = false
        observedQueue = null
    }

    /** Call on a background thread after stop(), before replacing any saved recording files. */
    fun awaitIdleIo() = dispatcher.awaitIdleIo()

    /** A single-note retry uses the same IO barrier as the automatic backlog. */
    fun restoreForManualRetry(file: File, onResult: (Result<Unit>) -> Unit) = dispatcher.main request@ {
        if (!running) return@request
        if (locked()) {
            onResult(Result.failure(IllegalStateException("Review the cloud changes before retrying transcription.")))
            return@request
        }
        val expected = generation
        dispatcher.io {
            if (!running || generation != expected) return@io
            val result = runCatching {
                check(!access.cloudWriteLocked()) { "Review the cloud changes before retrying transcription." }
                access.restore(file)
                check(!access.cloudWriteLocked()) { "Review the cloud changes before retrying transcription." }
            }
            dispatcher.main deliver@ {
                // A download from a closed activity or an old snapshot cannot retry a new note.
                if (!running || generation != expected) return@deliver
                if (locked()) {
                    onResult(Result.failure(IllegalStateException("Review the cloud changes before retrying transcription.")))
                } else onResult(result)
            }
        }
    }

    fun requestScan(manual: Boolean = false) = dispatcher.main {
        if (running) {
            // Repeated clicks during the same manual pass must not replenish retry budgets.
            if (manual && scan?.manual == true) return@main
            scanRequested = true
            manualRequested = manualRequested || manual
            if (scan == null) schedule(if (manualRequested) 0L else STATUS_DEBOUNCE_MS)
        }
    }

    fun statusMessage(): String = message

    fun isBusy(): Boolean = scan != null

    private fun current(candidate: Scan): Boolean =
        running && generation == candidate.generation

    private fun locked(): Boolean = isWriteLocked() || access.cloudWriteLocked()

    private fun schedule(delayMs: Long) {
        scheduled?.cancel()
        val expected = generation
        scheduled = dispatcher.schedule(delayMs.coerceAtLeast(0L)) {
            scheduled = null
            if (running && generation == expected && scan == null) beginScan()
        }
    }

    private fun beginScan() {
        val candidate = Scan(generation, manualRequested)
        manualRequested = false
        scanRequested = false
        if (locked()) {
            message = "Transcription is waiting for cloud changes to be reviewed."
            onChanged()
            return
        }
        if (!access.isEnabled()) {
            message = "Enable Scrib transcription to process saved recordings."
            onChanged()
            return
        }
        scan = candidate
        message = "Checking saved recordings…"
        onChanged()
        dispatcher.io {
            if (!current(candidate)) return@io
            val result = runCatching { access.loadNotes() }
            dispatcher.main {
                if (!current(candidate) || scan !== candidate) return@main
                result.onSuccess { notes ->
                    candidate.notes = notes.distinctBy { recordingIdentity(it.audioFile) }.filter {
                        !it.textOnly && TranscriptionQueuePolicy.isBatchCandidate(it.transcriptionStatus, candidate.manual)
                    }
                    processNext(candidate)
                }.onFailure {
                    finish(candidate, "Saved recordings could not be checked. Refresh to try again.")
                }
            }
        }
    }

    private fun processNext(candidate: Scan) {
        if (!current(candidate) || scan !== candidate) return
        if (locked()) {
            finish(candidate, "Transcription is waiting for cloud changes to be reviewed.")
            return
        }
        if (!access.isEnabled()) {
            finish(candidate, "Enable Scrib transcription to process saved recordings.")
            return
        }
        while (candidate.index < candidate.notes.size) {
            val note = candidate.notes[candidate.index++]
            dispatcher.io {
                if (!current(candidate)) return@io
                val prepared = runCatching {
                    // This may initialize a persisted failure deadline; keep its disk IO off main.
                    if (!candidate.manual) {
                        val due = access.nextAutomaticRetryAt(note.audioFile) ?: return@runCatching Prepared.Skipped
                        if (due > now()) return@runCatching Prepared.Deferred(due)
                    }
                    when {
                        access.cloudWriteLocked() -> Prepared.Paused
                        access.hasLocalAudio(note.audioFile) -> Prepared.Ready(note, restored = false)
                        !candidate.manual && !access.autoRetryEnabled() -> Prepared.Skipped
                        !access.isCloudOnly(note.audioFile) -> Prepared.Missing
                        else -> {
                            // A stopped generation must not start another original-file restore.
                            if (!current(candidate) || access.cloudWriteLocked()) {
                                Prepared.Paused
                            } else {
                                access.restore(note.audioFile)
                                if (!current(candidate) || access.cloudWriteLocked()) {
                                    Prepared.Paused
                                } else {
                                    val identity = recordingIdentity(note.audioFile)
                                    val fresh = access.loadNotes().firstOrNull {
                                        recordingIdentity(it.audioFile) == identity
                                    }
                                    if (fresh == null) Prepared.Skipped else Prepared.Ready(fresh, restored = true)
                                }
                            }
                        }
                    }
                }
                dispatcher.main {
                    if (!current(candidate) || scan !== candidate) return@main
                    if (locked()) {
                        finish(candidate, "Transcription is waiting for cloud changes to be reviewed.")
                        return@main
                    }
                    prepared.onSuccess { ready ->
                        when (ready) {
                            Prepared.Paused -> {
                                finish(candidate, "Transcription is waiting for cloud changes to be reviewed.")
                                return@onSuccess
                            }
                            Prepared.Missing -> candidate.missing++
                            Prepared.Skipped -> Unit
                            is Prepared.Deferred -> rememberRetry(candidate, ready.due)
                            is Prepared.Ready -> {
                                if (ready.restored) access.clearRestoreFailures(ready.note.audioFile)
                                if (!ready.note.textOnly && TranscriptionQueuePolicy.isBatchCandidate(
                                        ready.note.transcriptionStatus, candidate.manual
                                    )
                                ) {
                                    when (access.enqueueBatch(ready.note.audioFile, candidate.manual)) {
                                        ScribTranscriber.BatchEnqueueResult.ADDED -> candidate.added++
                                        ScribTranscriber.BatchEnqueueResult.ALREADY_QUEUED -> candidate.alreadyQueued++
                                        ScribTranscriber.BatchEnqueueResult.DEFERRED ->
                                            access.nextAutomaticRetryAt(ready.note.audioFile)?.let {
                                                rememberRetry(candidate, it)
                                            }
                                        ScribTranscriber.BatchEnqueueResult.CLOUD_LOCKED -> {
                                            finish(candidate, "Transcription is waiting for cloud changes to be reviewed.")
                                            return@onSuccess
                                        }
                                        ScribTranscriber.BatchEnqueueResult.NOT_ENABLED -> {
                                            finish(candidate, "Enable Scrib transcription to process saved recordings.")
                                            return@onSuccess
                                        }
                                        ScribTranscriber.BatchEnqueueResult.MISSING_AUDIO -> candidate.missing++
                                        ScribTranscriber.BatchEnqueueResult.NOT_ELIGIBLE,
                                        ScribTranscriber.BatchEnqueueResult.EXHAUSTED -> Unit
                                    }
                                }
                            }
                        }
                        processNext(candidate)
                    }.onFailure {
                        candidate.downloadFailures++
                        access.noteRestoreFailure(note.audioFile, candidate.manual)
                        access.nextAutomaticRetryAt(note.audioFile)?.let { rememberRetry(candidate, it) }
                        processNext(candidate)
                    }
                }
            }
            return
        }
        finish(candidate, buildString {
            when {
                candidate.added > 0 -> append("Queued ${candidate.added} recording(s) for transcription.")
                candidate.alreadyQueued > 0 -> append("Recordings already queued will continue.")
                else -> append("Checked saved recordings.")
            }
            if (candidate.downloadFailures > 0) {
                append(" ${candidate.downloadFailures} recording(s) could not be downloaded.")
            }
            if (candidate.missing > 0) {
                append(" ${candidate.missing} recording(s) need their original audio.")
            }
            if (candidate.nextRetryAt != null) append(" Waiting for the next automatic retry.")
        })
    }

    private fun rememberRetry(candidate: Scan, due: Long) {
        if (due <= now()) return
        candidate.nextRetryAt = candidate.nextRetryAt?.let { minOf(it, due) } ?: due
    }

    private fun finish(candidate: Scan, status: String) {
        if (!current(candidate) || scan !== candidate) return
        scan = null
        message = status
        onChanged()
        if (!current(candidate)) return
        when {
            scanRequested -> schedule(if (manualRequested) 0L else STATUS_DEBOUNCE_MS)
            candidate.nextRetryAt != null -> schedule((requireNotNull(candidate.nextRetryAt) - now()).coerceAtLeast(STATUS_DEBOUNCE_MS))
        }
    }

    private sealed interface Prepared {
        data class Ready(val note: SavedVoiceNote, val restored: Boolean) : Prepared
        data class Deferred(val due: Long) : Prepared
        data object Missing : Prepared
        data object Skipped : Prepared
        data object Paused : Prepared
    }

    private companion object {
        const val STATUS_DEBOUNCE_MS = 250L
    }
}

internal interface TranscriptionBacklogAccess {
    fun loadNotes(): List<SavedVoiceNote>
    fun cloudWriteLocked(): Boolean
    fun isEnabled(): Boolean
    fun autoRetryEnabled(): Boolean
    fun nextAutomaticRetryAt(file: File): Long?
    fun enqueueBatch(file: File, manual: Boolean): ScribTranscriber.BatchEnqueueResult
    fun hasLocalAudio(file: File): Boolean
    fun isCloudOnly(file: File): Boolean
    fun restore(file: File)
    fun noteRestoreFailure(file: File, manual: Boolean)
    fun clearRestoreFailures(file: File)
    fun queueIdentity(): BacklogQueueIdentity
    fun addStatusListener(listener: () -> Unit)
    fun removeStatusListener(listener: () -> Unit)
}

internal data class BacklogQueueIdentity(val active: String?, val queued: List<String>, val revision: Long = 0L)

internal fun interface BacklogCancellation {
    fun cancel()
}

internal interface TranscriptionBacklogDispatcher {
    fun main(action: () -> Unit)
    fun io(action: () -> Unit)
    fun schedule(delayMs: Long, action: () -> Unit): BacklogCancellation
    fun awaitIdleIo()
}

private class AndroidTranscriptionBacklogAccess(private val context: Context) : TranscriptionBacklogAccess {
    override fun loadNotes() = SavedVoiceNoteRepository.load(context, includeTopicOnly = true)
    override fun cloudWriteLocked() = ScribTranscriber.isWriteLocked(context)
    override fun isEnabled() = ScribTranscriber.isEnabled(context)
    override fun autoRetryEnabled() = ScribTranscriber.autoRetryEnabled(context)
    override fun nextAutomaticRetryAt(file: File) = ScribTranscriber.nextAutomaticRetryAt(context, file)
    override fun enqueueBatch(file: File, manual: Boolean) = ScribTranscriber.enqueueBatch(context, file, manual)
    override fun hasLocalAudio(file: File) = file.isFile && file.length() > 0L
    override fun isCloudOnly(file: File) = PhoneMediaStorage.isCloudOnly(context, file)
    override fun restore(file: File) = PhoneMediaStorage.restore(context, file)
    override fun noteRestoreFailure(file: File, manual: Boolean) = ScribTranscriber.noteRestoreFailure(context, file, manual)
    override fun clearRestoreFailures(file: File) = ScribTranscriber.clearRestoreFailures(context, file)
    override fun queueIdentity(): BacklogQueueIdentity = ScribTranscriber.queueSnapshot().let { snapshot ->
        BacklogQueueIdentity(
            snapshot.activeFile?.let(::recordingIdentity), snapshot.queuedFiles.map(::recordingIdentity), snapshot.revision
        )
    }
    override fun addStatusListener(listener: () -> Unit) = ScribTranscriber.registerStatusListener(listener)
    override fun removeStatusListener(listener: () -> Unit) = ScribTranscriber.unregisterStatusListener(listener)
}

private class AndroidTranscriptionBacklogDispatcher : TranscriptionBacklogDispatcher {
    private val handler = Handler(Looper.getMainLooper())
    override fun main(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else handler.post(action)
    }

    override fun io(action: () -> Unit) {
        executor.execute(action)
    }

    override fun schedule(delayMs: Long, action: () -> Unit): BacklogCancellation {
        val runnable = Runnable(action)
        handler.postDelayed(runnable, delayMs)
        return BacklogCancellation { handler.removeCallbacks(runnable) }
    }

    override fun awaitIdleIo() {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Wait for transcription downloads on a background thread." }
        executor.submit {}.get()
    }

    companion object {
        // A shared executor avoids leaving a worker thread behind after each activity recreation.
        private val executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "rider-transcription-backlog").apply { isDaemon = true }
        }
    }
}
