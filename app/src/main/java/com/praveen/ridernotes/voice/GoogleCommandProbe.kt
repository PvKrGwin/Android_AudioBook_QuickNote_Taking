package com.praveen.ridernotes.voice

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

@RequiresApi(Build.VERSION_CODES.S)
private fun englishCommandClient(): SpeechRecognizer =
    SpeechRecognition.getClient(speechRecognizerOptions {
        locale = Locale.US
        preferredMode = SpeechRecognizerOptions.Mode.MODE_BASIC
    })

internal enum class CommandModelState(val message: String) {
    AVAILABLE("English (US) model ready"),
    MISSING("English (US) model available to download"),
    INSTALLING("English (US) model download in progress"),
    UNSUPPORTED("English (US) on-device model unavailable. Local recognition and Scrib remain active."),
    RETRY("Could not confirm model availability. Check again when connected.")
}

/** Settings only. The recognizer used during hands-free turns cannot download. */
@RequiresApi(Build.VERSION_CODES.S)
internal suspend fun checkCommandModel(install: Boolean): CommandModelState = withContext(Dispatchers.IO) {
    try {
        withTimeoutOrNull(if (install) 180_000L else 5_000L) {
            englishCommandClient().use { client ->
                val initial = client.checkStatus()
                val status = if (install && initial == FeatureStatus.DOWNLOADABLE) {
                    client.download().collect { }
                    client.checkStatus()
                } else initial
                when (status) {
                    FeatureStatus.AVAILABLE -> CommandModelState.AVAILABLE
                    FeatureStatus.DOWNLOADABLE -> CommandModelState.MISSING
                    FeatureStatus.DOWNLOADING -> CommandModelState.INSTALLING
                    else -> CommandModelState.UNSUPPORTED
                }
            }
        } ?: CommandModelState.RETRY
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        CommandModelState.RETRY
    } catch (_: LinkageError) {
        CommandModelState.UNSUPPORTED
    }
}

/**
 * One already-ended command from the existing microphone. No listening
 * session, audio file, download or cloud recognition. Owned by the main
 * thread for exactly one command window, like ScribCommandProbe.
 */
internal class GoogleCommandProbe(context: Context) : AutoCloseable {
    private val main = Handler(context.mainLooper)
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var timeout: Runnable? = null
    private var closed = false

    fun submit(samples: FloatArray, callback: (String?, String) -> Unit) {
        if (closed || timeout != null) return
        fun finish(text: String?, status: String) {
            if (closed) return
            close()
            callback(text, "Google on-device · $status")
        }
        // The deadline must also cover a stalled model availability check.
        timeout = Runnable { finish(null, "timed out") }.also { main.postDelayed(it, 2_200L) }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            main.post { finish(null, "requires Android 12 or later") }
            return
        }
        if (samples.size !in 1..64_000) {
            main.post { finish(null, "invalid command length") }
            return
        }
        val audio = samples.copyOf()
        worker.launch {
            val result = try {
                recognize(audio)
            } catch (error: Exception) {
                null to "unavailable (${error.javaClass.simpleName})"
            } catch (_: LinkageError) {
                null to "unsupported on this device"
            }
            if (isActive) main.post { finish(result.first, result.second) }
        }.invokeOnCompletion { audio.fill(0f) }
    }

    override fun close() {
        if (closed) return
        closed = true
        timeout?.let(main::removeCallbacks)
        timeout = null
        worker.cancel()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private suspend fun recognize(audio: FloatArray): Pair<String?, String> {
        englishCommandClient().use { client ->
            when (client.checkStatus()) {
                FeatureStatus.AVAILABLE -> Unit
                FeatureStatus.DOWNLOADABLE -> return null to "English (US) model not installed"
                FeatureStatus.DOWNLOADING -> return null to "model installation in progress"
                else -> return null to "English recognition unavailable"
            }
            currentCoroutineContext().ensureActive()
            val text = decode(client, audio)
            return if (text.isBlank()) null to "no complete speech" else text to "complete command"
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private suspend fun decode(client: SpeechRecognizer, audio: FloatArray): String {
        val (read, write) = ParcelFileDescriptor.createPipe()
        try {
            AudioSource.fromPfd(read, AudioSource.Mode.ONE_SHOT).use { source ->
                val request = speechRecognizerRequest { audioSource = source }
                return coroutineScope {
                    // Closing the writer after the entire clip signals EOF. A final
                    // segment alone (e.g. "Back" before "twenty") is insufficient.
                    val producer = launch { write.use { sendPcm(it, audio) } }
                    val words = mutableListOf<String>()
                    var completed = false
                    client.startRecognition(request).collect { response ->
                        when (response) {
                            is SpeechRecognizerResponse.FinalTextResponse -> words.add(response.text.trim())
                            is SpeechRecognizerResponse.CompletedResponse -> completed = true
                            is SpeechRecognizerResponse.ErrorResponse -> error("Command recognition failed")
                            else -> Unit
                        }
                    }
                    producer.join()
                    if (completed) words.joinToString(" ").trim() else ""
                }
            }
        } finally {
            // Also covers exceptions creating the source or cancellation before
            // the writer has started. ParcelFileDescriptor.close is idempotent.
            runCatching { write.close() }
            runCatching { read.close() }
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private suspend fun sendPcm(write: ParcelFileDescriptor, audio: FloatArray) {
        // A service that never reads must not trap a writer in a full pipe.
        val fd = write.fileDescriptor
        val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
        Os.fcntlInt(fd, OsConstants.F_SETFL, flags or OsConstants.O_NONBLOCK)
        val pcm = ByteArray(audio.size * 2)
        try {
            audio.forEachIndexed { index, sample ->
                val value = (sample * 32768f).toInt().coerceIn(-32768, 32767)
                pcm[index * 2] = value.toByte()
                pcm[index * 2 + 1] = (value shr 8).toByte()
            }
            audio.fill(0f)
            var offset = 0
            while (offset < pcm.size) {
                currentCoroutineContext().ensureActive()
                try {
                    val count = Os.write(fd, pcm, offset, minOf(4096, pcm.size - offset))
                    check(count > 0)
                    offset += count
                } catch (error: ErrnoException) {
                    if (error.errno != OsConstants.EAGAIN) throw error
                    delay(5L)
                }
            }
        } finally {
            pcm.fill(0)
        }
    }
}
