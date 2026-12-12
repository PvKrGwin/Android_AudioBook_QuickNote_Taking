package com.praveen.ridernotes.recording

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import com.praveen.ridernotes.common.DeviceStorage
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean

/** Records one microphone stream to WAV and supplies the same samples to the phrase detector. */
internal class VoicePcmRecorder(
    private val file: File,
    private val preferredDevice: AudioDeviceInfo?,
    private val onPcm: (ShortArray, Int) -> Unit,
    private val onFailure: (String) -> Unit,
    private val requireBuiltInMic: Boolean = false
) {
    private val capturing = AtomicBoolean(false)
    private var input: AudioRecord? = null
    private var output: PcmWaveFile? = null
    private var reader: Thread? = null

    val routedDevice: AudioDeviceInfo?
        get() = runCatching { input?.routedDevice }.getOrNull()
    var preferredDeviceSet: Boolean = false
        private set

    @SuppressLint("MissingPermission")
    fun start() {
        check(input == null) { "Voice recording has already started." }
        DeviceStorage.requireSpace(file, DeviceStorage.recordingMinimum)
        val minimum = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        check(minimum > 0) { "This microphone cannot record 16 kHz audio." }
        val audio = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minimum, CHUNK_SAMPLES * BYTES_PER_SAMPLE * 4))
            .build()
        input = audio
        try {
            check(audio.state == AudioRecord.STATE_INITIALIZED) { "The microphone could not initialize." }
            preferredDeviceSet = preferredDevice != null &&
                runCatching { audio.setPreferredDevice(preferredDevice) }.getOrDefault(false)
            val wave = PcmWaveFile(file)
            output = wave
            audio.startRecording()
            check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "The microphone did not start." }
            capturing.set(true)
            reader = Thread({ readMicrophone(audio, wave) }, "RiderVoicePcmCapture").also { it.start() }
        } catch (error: Exception) {
            release()
            throw error
        }
    }

    private fun readMicrophone(audio: AudioRecord, wave: PcmWaveFile) {
        val samples = ShortArray(CHUNK_SAMPLES)
        val encoded = ByteArray(CHUNK_SAMPLES * BYTES_PER_SAMPLE)
        val routeDeadline = SystemClock.elapsedRealtime() + ROUTE_TIMEOUT_MS
        var confirmedBuiltInMic = false
        var failure: Exception? = null
        try {
            while (capturing.get()) {
                val builtInBeforeRead = !requireBuiltInMic ||
                    audio.routedDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
                val count = audio.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
                if (!capturing.get()) break
                if (count < 0) throw IOException("The microphone stopped supplying audio ($count).")
                if (requireBuiltInMic) {
                    if (!builtInBeforeRead || audio.routedDevice?.type != AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                        check(!confirmedBuiltInMic && SystemClock.elapsedRealtime() < routeDeadline) {
                            "Hands-free recording requires the built-in phone microphone."
                        }
                        if (count == 0) SystemClock.sleep(10L)
                        continue
                    }
                    confirmedBuiltInMic = true
                }
                if (count == 0) {
                    SystemClock.sleep(10L)
                    continue
                }
                for (index in 0 until count) {
                    val sample = samples[index].toInt()
                    encoded[index * BYTES_PER_SAMPLE] = sample.toByte()
                    encoded[index * BYTES_PER_SAMPLE + 1] = (sample shr 8).toByte()
                }
                if (!wave.append(encoded, count * BYTES_PER_SAMPLE)) break
                if (capturing.get()) onPcm(samples, count)
            }
        } catch (error: Exception) {
            failure = error
        } finally {
            val unexpected = capturing.getAndSet(false)
            val finalizationError = wave.finish().exceptionOrNull()
            if (unexpected) {
                val cause = failure ?: finalizationError
                val message = when {
                    cause != null && DeviceStorage.isFull(cause) -> "low device storage"
                    else -> cause?.message ?: "The microphone stopped supplying audio."
                }
                onFailure(message)
            }
        }
    }

    fun stop() {
        capturing.set(false)
        input?.let { audio ->
            runCatching {
                if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop()
            }
        }
        // The output lock covers only file writes. Finishing does not depend on
        // the microphone read or the phrase detector callback returning.
        val result = output?.finish()
        val thread = reader
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(READER_JOIN_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        result?.exceptionOrNull()?.let { throw IllegalStateException("Could not save recorded audio.", it) }
    }

    fun release() {
        runCatching { stop() }
        runCatching { input?.release() }
        input = null
        output = null
        reader = null
    }

    private class PcmWaveFile(private val target: File) {
        private val staged = File.createTempFile("rider-voice-", ".part", target.absoluteFile.parentFile)
        private val writer = try {
            RandomAccessFile(staged, "rw").also { output ->
                try {
                    output.write(waveHeader(0L))
                } catch (error: IOException) {
                    output.close()
                    throw error
                }
            }
        } catch (error: IOException) {
            staged.delete()
            throw error
        }
        private var size = 0L
        private var completed: Result<Unit>? = null

        @Synchronized
        fun append(bytes: ByteArray, count: Int): Boolean {
            if (completed != null) return false
            check(size + count <= MAX_WAVE_DATA_BYTES) { "The recording reached the WAV file size limit." }
            writer.write(bytes, 0, count)
            size += count
            return true
        }

        @Synchronized
        fun finish(): Result<Unit> {
            completed?.let { return it }
            return runCatching<Unit> {
                try {
                    writer.use {
                        if (size > 0) {
                            // Preserve the last complete chunk if a storage error cut a write short.
                            it.setLength(WAVE_HEADER_BYTES + size)
                            it.seek(0)
                            it.write(waveHeader(size))
                        }
                    }
                    if (size > 0) {
                        try {
                            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                        } catch (_: AtomicMoveNotSupportedException) {
                            Files.move(staged.toPath(), target.toPath())
                        }
                    }
                } finally {
                    staged.delete()
                }
            }.also { completed = it }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val CHUNK_SAMPLES = 640
        private const val BYTES_PER_SAMPLE = 2
        private const val READER_JOIN_MS = 350L
        private const val ROUTE_TIMEOUT_MS = 1_000L
        private const val WAVE_HEADER_BYTES = 44
        private const val MAX_WAVE_DATA_BYTES = 0xffff_ffffL - (WAVE_HEADER_BYTES - 8)

        private fun waveHeader(size: Long): ByteArray = ByteBuffer.allocate(WAVE_HEADER_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray(Charsets.US_ASCII))
            .putInt((WAVE_HEADER_BYTES - 8 + size).toInt())
            .put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            .putInt(16)
            .putShort(1) // PCM
            .putShort(1) // mono
            .putInt(SAMPLE_RATE)
            .putInt(SAMPLE_RATE * BYTES_PER_SAMPLE)
            .putShort(BYTES_PER_SAMPLE.toShort())
            .putShort((BYTES_PER_SAMPLE * 8).toShort())
            .put("data".toByteArray(Charsets.US_ASCII))
            .putInt(size.toInt())
            .array()
    }
}
