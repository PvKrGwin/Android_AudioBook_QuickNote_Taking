package com.praveen.ridernotes.transcription

import com.praveen.ridernotes.cloud.DeltaChangeJournal
import com.praveen.ridernotes.cloud.DeltaEntityKind
import com.praveen.ridernotes.cloud.SyncRevisionStore

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import org.json.JSONArray
import org.json.JSONObject
import com.praveen.ridernotes.common.TranscriptEdits
import org.opentranscribe.api.ITranscriptionCallback
import org.opentranscribe.api.ITranscriptionService
import org.opentranscribe.api.ITranscriptionSession
import org.opentranscribe.api.TranscriptionError
import org.opentranscribe.api.TranscriptionRequest
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Sends saved Rider Notes recordings to a user-approved Open Transcribe engine.
 * Scrib implements this contract entirely on-device.
 */
object ScribTranscriber {
    private data class TimedSegment(
        val startMs: Long,
        val endMs: Long,
        val text: String
    )
    private const val ACTION = "org.opentranscribe.api.ITranscriptionService"
    private const val SCRIB_PACKAGE = "org.scrib.transcriber"
    private const val PREFS = "rider_notes_transcription"
    private const val PREF_COMPONENT = "approved_transcriber_component"
    private const val PREF_LANGUAGE_MODE = "transcription_language_mode"

    const val LANGUAGE_AUTO = "AUTO"
    const val LANGUAGE_ENGLISH = "ENGLISH"
    const val LANGUAGE_KANNADA = "KANNADA"

    private data class ActiveJob(
        val file: File,
        val timeoutMs: Long,
        val connection: ServiceConnection,
        val connectionAttempt: Int,
        var session: ITranscriptionSession? = null
    )

    private data class QueuedJob(
        val file: File,
        val timeoutMs: Long,
        val connectionAttempt: Int = 0
    )

    private val queue = ArrayDeque<QueuedJob>()
    private var activeJob: ActiveJob? = null
    private var commandLease = false

    @Synchronized
    internal fun acquireCommandLease(): Boolean {
        if (commandLease || activeJob != null || queue.isNotEmpty()) return false
        commandLease = true
        return true
    }

    @Synchronized
    internal fun releaseCommandLease(context: Context) {
        if (!commandLease) return
        commandLease = false
        startNext(context.applicationContext)
    }
    private var revisionContext: Context? = null
    private val timeoutHandler = Handler(Looper.getMainLooper())
    private var activeTimeout: Runnable? = null
    private val statusListeners = CopyOnWriteArraySet<() -> Unit>()
    private val notifyStatusChanged = Runnable {
        statusListeners.forEach { listener -> runCatching { listener() } }
    }

    fun registerStatusListener(listener: () -> Unit) {
        statusListeners.add(listener)
    }

    fun unregisterStatusListener(listener: () -> Unit) {
        statusListeners.remove(listener)
    }

    fun status(context: Context): String {
        val component = approvedComponent(context)
        return when {
            component == null && findScrib(context) != null ->
                "Scrib installed — tap Enable Scrib transcription"
            component == null ->
                "Scrib not detected"
            else ->
                "Scrib enabled for automatic offline transcription"
        }
    }

    fun enableScrib(context: Context): String {
        val component = findScrib(context)
            ?: return "Scrib was not detected. Install and open Scrib first."

        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(PREF_COMPONENT, component.flattenToString())
            .apply()

        return "Scrib enabled. New recordings will be transcribed automatically."
    }

    fun languageMode(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(PREF_LANGUAGE_MODE, LANGUAGE_ENGLISH)
            ?: LANGUAGE_ENGLISH

    fun setLanguageMode(context: Context, mode: String) {
        require(mode in setOf(LANGUAGE_AUTO, LANGUAGE_ENGLISH, LANGUAGE_KANNADA))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(PREF_LANGUAGE_MODE, mode)
            .apply()
    }

    fun languageLabel(mode: String): String = when (mode) {
        LANGUAGE_AUTO -> "Auto"
        LANGUAGE_KANNADA -> "Kannada"
        else -> "English"
    }

    @Synchronized
    fun enqueue(context: Context, audioFile: File) {
        revisionContext = context.applicationContext
        val metadata = metadataFileFor(audioFile)
        // The list displayed by the activity may be older than a completed or paused job.
        if (!TranscriptionQueuePolicy.isRecoverable(readStatus(metadata))) return
        val savedTimeout = readTimeout(metadata)
        enqueue(context, audioFile, savedTimeout)
    }

    @Synchronized
    private fun enqueue(context: Context, audioFile: File, timeoutMs: Long) {
        val appContext = context.applicationContext
        val metadataFile = metadataFileFor(audioFile)
        if (!audioFile.isFile || audioFile.length() <= 0L) return
        if (activeJob?.file?.absolutePath == audioFile.absolutePath ||
            queue.any { it.file.absolutePath == audioFile.absolutePath }
        ) {
            startNext(appContext)
            return
        }
        val component = approvedComponent(appContext)

        if (component == null) {
            updateMetadata(
                metadataFile,
                "SCRIB_NOT_ENABLED",
                error = "Open Rider Notes Home and enable Scrib transcription"
            )
            return
        }

        updateMetadata(metadataFile, "QUEUED", timeoutMs = timeoutMs)
        queue.addLast(QueuedJob(audioFile, timeoutMs))
        startNext(appContext)
    }

    @Synchronized
    fun stop(context: Context, audioFile: File): String {
        revisionContext = context.applicationContext
        val queued = queue.firstOrNull { it.file.absolutePath == audioFile.absolutePath }
        if (queued != null) {
            queue.remove(queued)
            updateMetadata(metadataFileFor(audioFile), "PAUSED", error = "Stopped by user")
            return "Transcription stopped; the next queued recording can continue."
        }
        val job = activeJob
        if (job?.file?.absolutePath != audioFile.absolutePath) {
            val metadata = metadataFileFor(audioFile)
            if (metadata.isFile && TranscriptionQueuePolicy.isRecoverable(readStatus(metadata))) {
                updateMetadata(metadata, "PAUSED", error = "Stopped by user")
                return "Transcription stopped."
            }
            return "This recording is not currently queued or transcribing."
        }
        updateMetadata(metadataFileFor(audioFile), "PAUSED", error = "Stopped by user")
        finishActive(context.applicationContext, job.connection, startNext = true, cancelSession = true)
        return "Transcription stopped; moving to the next queued recording."
    }

    @Synchronized
    fun retry(context: Context, audioFile: File): String {
        revisionContext = context.applicationContext
        val wasTimedOut = readStatus(metadataFileFor(audioFile)) == "TIMED_OUT"
        stop(context, audioFile)
        val timeoutMs = if (wasTimedOut) RETRY_AFTER_TIMEOUT_MS else NORMAL_TIMEOUT_MS
        enqueue(context, audioFile, timeoutMs)
        return if (wasTimedOut) {
            "Timed-out transcription queued again with a 3-hour limit."
        } else {
            "Transcription queued again with a 10-minute limit."
        }
    }

    @Synchronized
    private fun startNext(appContext: Context) {
        if (commandLease || activeJob != null || queue.isEmpty()) return
        val queuedJob = queue.removeFirst()
        val audioFile = queuedJob.file
        if (!audioFile.isFile || audioFile.length() <= 0L) {
            startNext(appContext)
            return
        }
        val metadataFile = metadataFileFor(audioFile)
        if (!TranscriptionQueuePolicy.isRecoverable(readStatus(metadataFile))) {
            startNext(appContext)
            return
        }
        val component = approvedComponent(appContext)
        if (component == null) {
            updateMetadata(metadataFile, "SCRIB_NOT_ENABLED", error = "Enable Scrib transcription")
            startNext(appContext)
            return
        }

        lateinit var connection: ServiceConnection
        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (!isActive(connection)) return
                try {
                    val service = ITranscriptionService.Stub.asInterface(binder)
                    val capabilities = service.capabilities
                    synchronized(this@ScribTranscriber) {
                        if (!isActive(connection)) return
                        if (!capabilities.modelReady) {
                            updateMetadata(
                                metadataFile,
                                "MODEL_REQUIRED",
                                error = "Open Scrib and download/select a transcription model"
                            )
                            finishActive(appContext, connection, startNext = true)
                            return
                        }

                        updateMetadata(
                            metadataFile,
                            "TRANSCRIBING",
                            timeoutMs = queuedJob.timeoutMs
                        )
                        scheduleTimeout(
                            appContext,
                            connection,
                            metadataFile,
                            queuedJob.timeoutMs
                        )
                    }
                    val audio = ParcelFileDescriptor.open(
                        audioFile,
                        ParcelFileDescriptor.MODE_READ_ONLY
                    )
                    val request = TranscriptionRequest().apply {
                        fileName = audioFile.name
                        mimeType = if (audioFile.extension.equals("wav", true)) "audio/wav" else "audio/mp4"
                        languageHint = when (languageMode(appContext)) {
                            LANGUAGE_AUTO -> ""
                            LANGUAGE_KANNADA -> "kn"
                            else -> "en"
                        }
                    }
                    val timedSegments = mutableListOf<TimedSegment>()
                    val callback = object : ITranscriptionCallback.Stub() {
                        override fun onTranscriptionProgress(text: String?) {
                            timeoutHandler.post {
                                synchronized(this@ScribTranscriber) {
                                    if (isActive(connection)) updateMetadata(metadataFile, "TRANSCRIBING")
                                }
                            }
                        }

                        override fun onTranscriptionResult(text: String?) {
                            timeoutHandler.post {
                                synchronized(this@ScribTranscriber) {
                                    if (!isActive(connection)) return@synchronized
                                    val transcript = text?.trim().orEmpty()
                                    try {
                                        if (transcript.isBlank()) {
                                            updateMetadata(
                                                metadataFile,
                                                "NO_SPEECH",
                                                error = "Scrib returned an empty transcript"
                                            )
                                        } else {
                                            val completedSegments = synchronized(timedSegments) {
                                                timedSegments.sortedBy { it.startMs }.toList()
                                            }
                                            updateMetadata(
                                                metadataFile,
                                                "COMPLETED",
                                                transcript = transcript,
                                                segments = completedSegments
                                            )
                                            val transcriptFile = File(
                                                audioFile.parentFile,
                                                audioFile.nameWithoutExtension + ".txt"
                                            )
                                            transcriptFile.writeText(transcript)
                                            revisionContext?.let { context ->
                                                DeltaChangeJournal.recordFile(
                                                    context,
                                                    "transcript:${audioFile.nameWithoutExtension}",
                                                    DeltaEntityKind.TRANSCRIPT,
                                                    transcriptFile,
                                                    "recordings/${transcriptFile.name}"
                                                )
                                            }
                                        }
                                    } catch (error: Exception) {
                                        updateMetadata(
                                            metadataFile,
                                            "FAILED",
                                            error = "Could not save transcript: " + error.javaClass.simpleName
                                        )
                                    } finally {
                                        finishActive(appContext, connection, startNext = true)
                                    }
                                }
                            }
                        }

                        override fun onTranscriptionSegment(
                            startMs: Long,
                            endMs: Long,
                            text: String?
                        ) {
                            timeoutHandler.post {
                                synchronized(this@ScribTranscriber) {
                                    if (!isActive(connection)) return@synchronized
                                    val value = text?.trim().orEmpty()
                                    if (value.isNotBlank() && startMs >= 0L && endMs > startMs) {
                                        synchronized(timedSegments) {
                                            timedSegments += TimedSegment(startMs, endMs, value)
                                        }
                                    }
                                }
                            }
                        }

                        override fun onTranscriptionError(error: TranscriptionError?) {
                            timeoutHandler.post {
                                synchronized(this@ScribTranscriber) {
                                    if (!isActive(connection)) return@synchronized
                                    val detail = error?.message
                                        ?: error?.type?.toString()
                                        ?: "Unknown Scrib error"
                                    updateMetadata(metadataFile, "FAILED", error = detail)
                                    finishActive(appContext, connection, startNext = true)
                                }
                            }
                        }
                    }

                    val session = audio.use { service.transcribe(it, request, callback) }
                    val accepted = synchronized(this@ScribTranscriber) {
                        val job = activeJob?.takeIf { it.connection === connection }
                        if (job != null) job.session = session
                        job != null
                    }
                    if (!accepted) runCatching { session?.cancel() }
                } catch (error: Exception) {
                    recoverConnection(appContext, connection, "Scrib connection failed: " + error.javaClass.simpleName)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                recoverConnection(appContext, connection, "Scrib service disconnected")
            }

            override fun onBindingDied(name: ComponentName?) {
                recoverConnection(appContext, connection, "Scrib service stopped unexpectedly")
            }

            override fun onNullBinding(name: ComponentName?) {
                recoverConnection(appContext, connection, "Scrib did not provide its transcription service")
            }
        }

        activeJob = ActiveJob(audioFile, queuedJob.timeoutMs, connection, queuedJob.connectionAttempt)
        scheduleConnectionTimeout(appContext, connection)
        val intent = Intent(ACTION).setComponent(component)
        val bound = runCatching {
            appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) recoverConnection(appContext, connection, "Could not connect to Scrib")
    }

    @Synchronized
    private fun scheduleConnectionTimeout(appContext: Context, connection: ServiceConnection) {
        activeTimeout?.let(timeoutHandler::removeCallbacks)
        val timeout = Runnable {
            recoverConnection(appContext, connection, "Scrib did not connect within 30 seconds")
        }
        activeTimeout = timeout
        timeoutHandler.postDelayed(timeout, TranscriptionQueuePolicy.CONNECTION_TIMEOUT_MS)
    }

    @Synchronized
    private fun recoverConnection(appContext: Context, connection: ServiceConnection, reason: String) {
        val job = activeJob?.takeIf { it.connection === connection } ?: return
        val metadataFile = metadataFileFor(job.file)
        val canRetry = TranscriptionQueuePolicy.canRetryConnection(job.connectionAttempt) &&
            job.file.isFile && job.file.length() > 0L &&
            TranscriptionQueuePolicy.isRecoverable(readStatus(metadataFile))
        if (canRetry) {
            updateMetadata(metadataFile, "QUEUED", error = "$reason; reconnecting once automatically", timeoutMs = job.timeoutMs)
            queue.addFirst(QueuedJob(job.file, job.timeoutMs, job.connectionAttempt + 1))
        } else if (metadataFile.isFile && TranscriptionQueuePolicy.isRecoverable(readStatus(metadataFile))) {
            updateMetadata(metadataFile, "FAILED", error = "$reason; tap Retry to reconnect")
        }
        finishActive(appContext, connection, startNext = true, cancelSession = true)
    }

    @Synchronized
    private fun finishActive(
        appContext: Context,
        connection: ServiceConnection,
        startNext: Boolean,
        cancelSession: Boolean = false
    ) {
        val job = activeJob?.takeIf { it.connection === connection } ?: return
        activeTimeout?.let(timeoutHandler::removeCallbacks)
        activeTimeout = null
        // Invalidate this attempt before cancelling; late callbacks must not affect a retry.
        activeJob = null
        if (cancelSession) runCatching { job.session?.cancel() }
        runCatching { appContext.unbindService(job.connection) }
        if (startNext) startNext(appContext)
    }

    @Synchronized
    private fun scheduleTimeout(
        appContext: Context,
        connection: ServiceConnection,
        metadataFile: File,
        timeoutMs: Long
    ) {
        if (!isActive(connection)) return
        activeTimeout?.let(timeoutHandler::removeCallbacks)
        val timeout = Runnable {
            synchronized(this@ScribTranscriber) {
                if (!isActive(connection)) return@synchronized
                updateMetadata(
                    metadataFile,
                    "TIMED_OUT",
                    error = "Scrib exceeded the ${timeoutLabel(timeoutMs)} transcription limit",
                    timeoutMs = timeoutMs
                )
                finishActive(appContext, connection, startNext = true, cancelSession = true)
            }
        }
        activeTimeout = timeout
        timeoutHandler.postDelayed(timeout, timeoutMs)
    }

    @Synchronized
    private fun isActive(connection: ServiceConnection): Boolean =
        activeJob?.connection === connection

    private fun findScrib(context: Context): ComponentName? {
        val services = context.packageManager.queryIntentServices(Intent(ACTION), 0)
        val service = services.firstOrNull {
            it.serviceInfo.packageName == SCRIB_PACKAGE
        } ?: return null
        return ComponentName(service.serviceInfo.packageName, service.serviceInfo.name)
    }

    internal fun approvedComponent(context: Context): ComponentName? {
        val flattened = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(PREF_COMPONENT, null)
            ?: return null
        val component = ComponentName.unflattenFromString(flattened) ?: return null
        return if (component.packageName == SCRIB_PACKAGE) component else null
    }

    private fun metadataFileFor(audioFile: File) =
        File(audioFile.parentFile, audioFile.nameWithoutExtension + ".json")

    private fun readStatus(metadataFile: File): String? = runCatching {
        JSONObject(metadataFile.readText()).optString("transcriptionStatus")
    }.getOrNull()

    private fun readTimeout(metadataFile: File): Long = runCatching {
        JSONObject(metadataFile.readText())
            .optLong("transcriptionTimeoutMs", NORMAL_TIMEOUT_MS)
            .coerceIn(NORMAL_TIMEOUT_MS, RETRY_AFTER_TIMEOUT_MS)
    }.getOrDefault(NORMAL_TIMEOUT_MS)

    private const val NORMAL_TIMEOUT_MS = 10L * 60L * 1_000L
    private const val RETRY_AFTER_TIMEOUT_MS = 3L * 60L * 60L * 1_000L

    private fun timeoutLabel(timeoutMs: Long): String =
        if (timeoutMs % (60L * 60L * 1_000L) == 0L) {
            "${timeoutMs / (60L * 60L * 1_000L)}-hour"
        } else {
            "${timeoutMs / (60L * 1_000L)}-minute"
        }

    @Synchronized
    private fun updateMetadata(
        metadataFile: File,
        status: String,
        transcript: String? = null,
        error: String? = null,
        segments: List<TimedSegment>? = null,
        timeoutMs: Long? = null
    ) {
        try {
            synchronized(TranscriptEdits) {
                val json = if (metadataFile.exists()) {
                    JSONObject(metadataFile.readText())
                } else {
                    JSONObject()
                }
                json.put("transcriptionStatus", status)
                if (timeoutMs != null) json.put("transcriptionTimeoutMs", timeoutMs)
                if (transcript != null) json.put("transcript", transcript)
                if (segments != null) {
                    val array = JSONArray()
                    segments.forEach { segment ->
                        array.put(
                            JSONObject()
                                .put("startMs", segment.startMs)
                                .put("endMs", segment.endMs)
                                .put("text", segment.text)
                        )
                    }
                    json.put("transcriptSegments", array)
                }
                if (error != null) {
                    json.put("transcriptionError", error)
                } else {
                    json.remove("transcriptionError")
                }
                metadataFile.writeText(json.toString(2))
            }
            timeoutHandler.removeCallbacks(notifyStatusChanged)
            timeoutHandler.postDelayed(notifyStatusChanged, 200L)
            revisionContext?.let { context ->
                DeltaChangeJournal.recordFile(
                    context,
                    "recording-metadata:${metadataFile.nameWithoutExtension}",
                    DeltaEntityKind.RECORDING_METADATA,
                    metadataFile,
                    "recordings/${metadataFile.name}"
                )
                SyncRevisionStore.markLocalModified(context)
            }
        } catch (_: Exception) {
            // Audio remains available even if transcript metadata cannot update.
        }
    }
}
