package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.DeviceStorageAlerts

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

class DesktopAudioRecorder {
    private var line: TargetDataLine? = null
    private var output: File? = null
    private var writer: Thread? = null
    @Volatile private var writeFailed = false
    @Volatile private var reserveReached = false

    val isRecording: Boolean get() = line?.isOpen == true
    fun shouldStop(): Boolean = writeFailed || reserveReached

    fun start(outputFile: File? = null): File {
        check(line == null) { "A recording is already active" }
        check(DesktopBattery.lowPercent() == null) { DesktopBattery.recordingBlocked }
        val file = outputFile ?: File(
            File(System.getProperty("user.home"), "RiderNotesPC/recordings").apply { mkdirs() },
            "RiderTopic_${SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())}.wav"
        )
        DeviceStorage.requireSpace(file, DeviceStorage.recordingMinimum)
        val format = AudioFormat(44_100f, 16, 1, true, false)
        val target = AudioSystem.getLine(DataLine.Info(TargetDataLine::class.java, format)) as TargetDataLine
        target.open(format)
        line = target
        output = file
        writeFailed = false
        reserveReached = false
        target.start()
        writer = Thread({
            runCatching {
                val guardedStream = object : AudioInputStream(target) {
                    private var untilStorageCheck = 0

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (untilStorageCheck <= 0) {
                            if (DeviceStorage.recordingMustStop(file)) {
                                reserveReached = true
                                return -1
                            }
                            untilStorageCheck = 64 * 1024
                        }
                        return super.read(buffer, offset, length).also {
                            if (it > 0) untilStorageCheck -= it
                        }
                    }
                }
                guardedStream.use { stream ->
                    AudioSystem.write(stream, AudioFileFormat.Type.WAVE, file)
                }
            }.onFailure {
                DeviceStorageAlerts.report(it)
                writeFailed = true
            }
        }, "rider-notes-topic-recorder").apply { isDaemon = true; start() }
        return file
    }

    fun stop(): File? {
        val target = line ?: return null
        if (target.isOpen) {
            target.stop()
            target.close()
        }
        writer?.join(2_000)
        line = null
        writer = null
        return output.also { output = null }?.takeUnless { file ->
            val unusable = writeFailed || file.length() <= 44L
            if (unusable) file.delete()
            unusable
        }
    }
}
