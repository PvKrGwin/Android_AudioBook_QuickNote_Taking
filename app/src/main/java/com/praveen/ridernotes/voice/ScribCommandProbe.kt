package com.praveen.ridernotes.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.praveen.ridernotes.transcription.ScribTranscriber
import org.opentranscribe.api.ITranscriptionCallback
import org.opentranscribe.api.ITranscriptionService
import org.opentranscribe.api.ITranscriptionStream
import org.opentranscribe.api.StreamRequest
import org.opentranscribe.api.TranscriptionError
import java.util.concurrent.Executors

/** One bounded utterance, diagnostic only. Never creates a note. */
internal class ScribCommandProbe(
    context: Context,
    private val timeoutMs: Long = 12_000L,
    private val report: (String) -> Unit
) : AutoCloseable {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var connection: ServiceConnection? = null
    private var stream: ITranscriptionStream? = null
    private var generation = 0L
    private var leased = false
    private var closed = false
    private var timeout: Runnable? = null

    fun submit(samples: FloatArray) {
        if (samples.isEmpty()) return
        val pcm = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, sample ->
            val n = (sample * 32768).toInt().coerceIn(-32768, 32767)
            pcm[i * 2] = n.toByte()
            pcm[i * 2 + 1] = (n shr 8).toByte()
        }
        main.post { begin(pcm) }
    }

    private fun begin(pcm: ByteArray) {
        if (closed || leased) return
        val component = ScribTranscriber.approvedComponent(app)
        if (component == null) {
            report("Enable Scrib transcription first")
            return
        }
        if (!ScribTranscriber.acquireCommandLease()) {
            report("Scrib busy with saved notes; try again later")
            return
        }
        leased = true
        val token = ++generation
        report("Scrib: decoding…")
        val link = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (token != generation || closed) return
                worker.execute {
                    var opened: ITranscriptionStream? = null
                    try {
                        val service = ITranscriptionService.Stub.asInterface(binder)
                        val caps = service.capabilities
                        check(caps.modelReady) { "Scrib model not ready" }
                        check(caps.streaming) { "Installed Scrib does not support streaming" }
                        val callback = object : ITranscriptionCallback.Stub() {
                            override fun onTranscriptionProgress(text: String?) = Unit
                            override fun onTranscriptionSegment(startMs: Long, endMs: Long, text: String?) = Unit
                            override fun onTranscriptionResult(text: String?) {
                                main.post { finish(token, text?.trim().orEmpty().ifBlank { "(No speech decoded)" }) }
                            }
                            override fun onTranscriptionError(error: TranscriptionError?) {
                                main.post { finish(token, "Scrib error: " + (error?.message ?: "unknown")) }
                            }
                        }
                        val request = StreamRequest().apply {
                            languageHint = "en"
                            sampleRate = 16000
                            channels = 1
                        }
                        opened = service.openStream(request, callback) ?: error("No Scrib stream")
                        val active = opened
                        main.post {
                            if (token == generation && !closed) stream = active
                            else runCatching { active.cancel() }
                        }
                        var offset = 0
                        while (offset < pcm.size) {
                            val end = minOf(offset + 8192, pcm.size)
                            val chunk = pcm.copyOfRange(offset, end)
                            active.write(chunk, chunk.size)
                            offset = end
                        }
                        active.endOfStream()
                    } catch (e: Exception) {
                        runCatching { opened?.cancel() }
                        main.post { finish(token, "Scrib: " + (e.message ?: e.javaClass.simpleName)) }
                    }
                }
            }
            override fun onServiceDisconnected(name: ComponentName?) { finish(token, "Scrib disconnected") }
            override fun onBindingDied(name: ComponentName?) { finish(token, "Scrib binding ended") }
            override fun onNullBinding(name: ComponentName?) { finish(token, "Scrib service unavailable") }
        }
        connection = link
        timeout = Runnable { finish(token, "Scrib timed out") }.also { main.postDelayed(it, timeoutMs) }
        val bound = runCatching {
            app.bindService(Intent("org.opentranscribe.api.ITranscriptionService").setComponent(component), link, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) finish(token, "Cannot connect to Scrib")
    }

    private fun finish(token: Long, message: String?) {
        if (token != generation || !leased) return
        generation++
        timeout?.let(main::removeCallbacks)
        timeout = null
        runCatching { stream?.cancel() }
        stream = null
        connection?.let { runCatching { app.unbindService(it) } }
        connection = null
        leased = false
        ScribTranscriber.releaseCommandLease(app)
        if (!closed && message != null) report(message)
    }

    override fun close() {
        fun dispose() {
            if (closed) return
            closed = true
            finish(generation, null)
            worker.shutdownNow()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) dispose() else main.post { dispose() }
    }
}
