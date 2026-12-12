package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.DeviceStorage
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

internal enum class RecordingEnd { REQUESTED, LOW_STORAGE, INTERRUPTED, SIZE_LIMIT }

internal data class DesktopRecordingResult(
    val audio: File? = null,
    val reason: RecordingEnd = RecordingEnd.REQUESTED,
    val recoveryFile: File? = null
) {
    fun notice(): String? {
        val cause = when (reason) {
            RecordingEnd.REQUESTED -> if (audio != null) return null else "Recording stopped."
            RecordingEnd.LOW_STORAGE -> DeviceStorage.recordingStopped
            RecordingEnd.INTERRUPTED -> "Recording was interrupted."
            RecordingEnd.SIZE_LIMIT -> "The recording reached the WAV file size limit."
        }
        val outcome = when {
            audio != null -> "Audio recorded so far is saved locally at ${audio.absolutePath}."
            recoveryFile != null -> "The recording could not be finalized. The captured data is still at ${recoveryFile.absolutePath}."
            else -> "No audio was saved."
        }
        return "$cause $outcome"
    }
}

internal class DesktopAudioRecorder {
    private var capture: Capture? = null

    fun shouldStop(): Boolean = capture?.result != null

    fun start(topic: Boolean = true, beforeCapture: () -> Unit = {}) {
        check(capture == null) { "A recording is already active" }
        check(DesktopBattery.lowPercent() == null) { DesktopBattery.recordingBlocked }
        val folder = File(System.getProperty("user.home"), "RiderNotesPC/recordings")
        DeviceStorage.requireSpace(folder, DeviceStorage.recordingMinimum)
        check(folder.isDirectory || folder.mkdirs()) { "Could not open the local recordings folder." }

        val format = AudioFormat(DesktopWaveFile.SAMPLE_RATE.toFloat(), 16, 1, true, false)
        val target = AudioSystem.getLine(DataLine.Info(TargetDataLine::class.java, format)) as TargetDataLine
        val suspension = DesktopInteractionSounds.suspendForRecording()
        var file: File? = null
        var wave: DesktopWaveFile? = null
        try {
            target.open(format)
            val prefix = if (topic) "RiderTopic" else "RiderPCRecording"
            val time = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
            val output = File.createTempFile("${prefix}_${time}_", ".wav", folder)
            file = output
            val destination = DesktopWaveFile(output)
            wave = destination
            beforeCapture()
            target.start()
            val session = Capture(target, destination, suspension)
            capture = session
            Thread({ readMicrophone(session, output) }, "rider-notes-pc-recorder").apply {
                isDaemon = true
                start()
            }
        } catch (error: Throwable) {
            capture = null
            runCatching { target.close() }
            wave?.finish()
            file?.delete()
            suspension.close()
            throw error
        }
    }

    private fun readMicrophone(session: Capture, file: File) {
        val buffer = ByteArray(8192)
        var untilStorageCheck = 0
        try {
            while (!session.stopping) {
                if (untilStorageCheck <= 0) {
                    if (DeviceStorage.recordingMustStop(file)) {
                        session.wave.fail(RecordingEnd.LOW_STORAGE)
                        break
                    }
                    untilStorageCheck = 64 * 1024
                }
                val count = session.line.read(buffer, 0, buffer.size)
                if (session.stopping) break
                if (count <= 0) {
                    session.wave.fail(RecordingEnd.INTERRUPTED)
                    break
                }
                if (!session.wave.append(buffer, count)) break
                untilStorageCheck -= count
            }
        } catch (error: Exception) {
            if (!session.stopping) {
                session.wave.fail(if (DeviceStorage.isFull(error)) RecordingEnd.LOW_STORAGE else RecordingEnd.INTERRUPTED)
            }
        } finally {
            session.result = session.wave.finish()
        }
    }

    fun stop(): DesktopRecordingResult {
        val session = capture ?: return DesktopRecordingResult()
        session.stopping = true
        try {
            runCatching { session.line.stop() }
            runCatching { session.line.close() }
            // Finalization shares the write lock with the worker, so a delayed microphone
            // read can never keep writing to a file returned to the note editor.
            return session.wave.finish()
        } finally {
            capture = null
            session.soundSuspension.close()
        }
    }

    private class Capture(
        val line: TargetDataLine,
        val wave: DesktopWaveFile,
        val soundSuspension: AutoCloseable
    ) {
        @Volatile var stopping = false
        @Volatile var result: DesktopRecordingResult? = null
    }
}

/** Commits complete PCM frames even when an out-of-space write is interrupted. */
internal class DesktopWaveFile(private val file: File, private val output: RandomAccessFile = RandomAccessFile(file, "rw")) {
    private var written = 0L
    private var reason = RecordingEnd.REQUESTED
    private var result: DesktopRecordingResult? = null

    init {
        try {
            output.write(header(0L))
        } catch (error: IOException) {
            runCatching { output.close() }
            throw error
        }
    }

    @Synchronized
    fun append(buffer: ByteArray, count: Int): Boolean {
        if (result != null || reason != RecordingEnd.REQUESTED) return false
        val completeBytes = count - count % FRAME_BYTES
        if (written + completeBytes > MAX_DATA_BYTES) {
            reason = RecordingEnd.SIZE_LIMIT
            return false
        }
        return try {
            output.write(buffer, 0, completeBytes)
            written += completeBytes
            true
        } catch (error: IOException) {
            reason = if (DeviceStorage.isFull(error)) RecordingEnd.LOW_STORAGE else RecordingEnd.INTERRUPTED
            false
        }
    }

    @Synchronized
    fun fail(cause: RecordingEnd) {
        if (result == null && reason == RecordingEnd.REQUESTED) reason = cause
    }

    @Synchronized
    fun finish(): DesktopRecordingResult {
        result?.let { return it }
        val completed = try {
            output.use { writer ->
                if (written > 0) {
                    writer.setLength(HEADER_BYTES + written)
                    writer.seek(0)
                    writer.write(header(written))
                }
            }
            if (written == 0L) file.delete()
            DesktopRecordingResult(audio = file.takeIf { written > 0 }, reason = reason)
        } catch (error: IOException) {
            val storageError = DeviceStorage.isFull(error) || reason == RecordingEnd.LOW_STORAGE
            if (written == 0L) file.delete()
            DesktopRecordingResult(
                reason = if (storageError) RecordingEnd.LOW_STORAGE else RecordingEnd.INTERRUPTED,
                recoveryFile = file.takeIf { written > 0 }
            )
        }
        result = completed
        return completed
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        private const val FRAME_BYTES = 2
        private const val HEADER_BYTES = 44
        private const val MAX_DATA_BYTES = 0xffff_ffffL - (HEADER_BYTES - 8)

        private fun header(dataBytes: Long): ByteArray = ByteBuffer.allocate(HEADER_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray(Charsets.US_ASCII))
            .putInt((HEADER_BYTES - 8 + dataBytes).toInt())
            .put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            .putInt(16)
            .putShort(1) // PCM
            .putShort(1) // mono
            .putInt(SAMPLE_RATE)
            .putInt(SAMPLE_RATE * FRAME_BYTES)
            .putShort(FRAME_BYTES.toShort())
            .putShort((FRAME_BYTES * 8).toShort())
            .put("data".toByteArray(Charsets.US_ASCII))
            .putInt(dataBytes.toInt())
            .array()
    }
}
