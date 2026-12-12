package com.praveen.ridernotes.recording

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.SystemClock

/** Provides idle command audio without storing it. Callbacks run on the reader thread. */
internal class HandsFreeMicrophone(
    private val context: Context,
    private val onPcm: (ShortArray, Int) -> Unit,
    private val onReady: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onClosed: () -> Unit
) : AutoCloseable {
    private val lock = Any()

    @Volatile
    private var closing = false
    private var started = false
    private var input: AudioRecord? = null

    fun start() {
        synchronized(lock) {
            check(!started && !closing) { "Hands-free microphone has already been used." }
            Thread(::capture, "RiderHandsFreeMicrophone").start()
            started = true
        }
    }

    /** Stops a blocking read without waiting on the service's main thread. */
    override fun close() {
        val active = synchronized(lock) {
            if (closing) return
            closing = true
            input
        } ?: return
        Thread({
            synchronized(active) { stopInput(active) }
        }, "RiderHandsFreeMicrophoneStop").start()
    }

    @SuppressLint("MissingPermission")
    private fun capture() {
        var recorder: AudioRecord? = null
        var echoCanceler: AcousticEchoCanceler? = null
        var failure: String? = null
        try {
            if (closing) return
            val manager = context.getSystemService(AudioManager::class.java)
            val phoneMic = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.isSource && it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                ?: error("No built-in phone microphone is available.")
            val minimumBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            check(minimumBuffer > 0) { "The phone microphone does not support hands-free audio." }
            val audio = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minimumBuffer, CHUNK_SAMPLES * Short.SIZE_BYTES * 4))
                .build()
            recorder = audio
            check(audio.state == AudioRecord.STATE_INITIALIZED) { "The phone microphone could not initialize." }
            audio.setPreferredDevice(phoneMic)
            // Some devices provide speaker echo cancellation for this capture session.
            echoCanceler = runCatching {
                if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(audio.audioSessionId) else null
            }.getOrNull()
            runCatching { echoCanceler?.setEnabled(true) }
            synchronized(lock) {
                if (closing) return
                input = audio
            }
            audio.startRecording()
            check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "The phone microphone could not start."
            }
            readPhoneMicrophone(audio)
        } catch (error: Exception) {
            failure = error.message ?: "Hands-free microphone stopped."
        } finally {
            synchronized(lock) { input = null }
            recorder?.let { audio ->
                synchronized(audio) {
                    stopInput(audio)
                    runCatching { echoCanceler?.release() }
                    runCatching { audio.release() }
                }
            }
            try {
                if (!closing) failure?.let(onFailure)
            } finally {
                onClosed()
            }
        }
    }

    private fun readPhoneMicrophone(audio: AudioRecord) {
        val samples = ShortArray(CHUNK_SAMPLES)
        val routeDeadline = SystemClock.elapsedRealtime() + ROUTE_TIMEOUT_MS
        var ready = false
        var recheckAt = 0L
        while (!closing) {
            val count = audio.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
            if (closing) return
            check(count >= 0) { "The phone microphone stopped supplying audio ($count)." }
            val now = SystemClock.elapsedRealtime()
            if (!ready || now >= recheckAt) {
                if (audio.routedDevice?.type != AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                    check(!ready && now < routeDeadline) { "Hands-free listening requires the built-in phone microphone." }
                    if (count == 0) SystemClock.sleep(10L)
                    continue
                }
                if (!ready) {
                    ready = true
                    onReady()
                }
                recheckAt = now + ROUTE_RECHECK_MS
            }
            if (count > 0) {
                if (!closing) onPcm(samples, count)
            } else {
                SystemClock.sleep(10L)
            }
        }
    }

    private fun stopInput(audio: AudioRecord) {
        runCatching {
            if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop()
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val CHUNK_SAMPLES = 640
        const val ROUTE_TIMEOUT_MS = 1_000L
        const val ROUTE_RECHECK_MS = 500L
    }
}
