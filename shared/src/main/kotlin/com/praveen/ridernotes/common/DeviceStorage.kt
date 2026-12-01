package com.praveen.ridernotes.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object DeviceStorage {
    private const val MIB = 1024L * 1024
    const val recordingMinimum = 8 * MIB
    private const val reserve = 64 * MIB
    private const val warningThreshold = 1024 * MIB
    const val warning = "Device storage is almost full. Free up space for new attachments, recordings, or downloads."
    const val retry = "Not enough device storage. Free up space and try again."
    const val recordingStopped = "Device storage is almost full. Recording stopped. Free up space before recording again."

    class Full(cause: Throwable? = null) : IOException(retry, cause)

    fun free(path: File): Long? {
        val existing = generateSequence(path.absoluteFile) { it.parentFile }
            .firstOrNull(File::exists) ?: return null
        return existing.usableSpace.takeIf { existing.totalSpace > 0 }
    }

    fun almostFull(path: File): Boolean = free(path)?.let { it < warningThreshold } == true

    fun fits(available: Long, bytes: Long): Boolean =
        available >= reserve && bytes <= available - reserve

    fun requireSpace(path: File, bytes: Long = 1L) = requireSpace(path, bytes, keepReserve = true)

    private fun requireSpace(path: File, bytes: Long, keepReserve: Boolean) {
        if (free(path)?.let { if (keepReserve) !fits(it, bytes) else it < bytes } == true) throw Full()
    }

    fun recordingMustStop(path: File): Boolean =
        free(path)?.let { !fits(it, MIB) } == true

    fun isFull(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(16).any {
        val message = it.message.orEmpty().lowercase()
        it is Full || "enospc" in message || "no space left on device" in message ||
            "not enough space on the disk" in message || "disk is full" in message
    }

    fun writeAtomically(
        target: File,
        size: Long? = null,
        keepReserve: Boolean = true,
        write: (OutputStream) -> Unit
    ) {
        requireSpace(target, size ?: 1L, keepReserve)
        try {
            target.absoluteFile.parentFile.mkdirs()
            val staged = File.createTempFile("rider-write-", ".tmp", target.absoluteFile.parentFile)
            try {
                staged.outputStream().use { output ->
                    if (!keepReserve) {
                        write(output)
                    } else {
                        // Watch the reserve even when the file size was known at selection time.
                        write(object : OutputStream() {
                            private var untilCheck = 0L

                            override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

                            override fun write(data: ByteArray, offset: Int, length: Int) {
                                if (untilCheck < length) {
                                    requireSpace(staged, length.toLong())
                                    untilCheck = MIB
                                }
                                output.write(data, offset, length)
                                untilCheck -= length
                            }
                        })
                    }
                }
                try {
                    Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                staged.delete()
            }
        } catch (error: IOException) {
            if (error is Full) throw error
            if (isFull(error) || free(target)?.let { it == 0L } == true) throw Full(error)
            throw error
        }
    }

    fun copy(source: File, target: File) {
        if (source.canonicalFile == target.canonicalFile) return
        writeAtomically(target, source.length()) { output -> source.inputStream().use { it.copyTo(output) } }
    }
}

object DeviceStorageAlerts {
    private val current = MutableStateFlow<String?>(null)
    val message = current.asStateFlow()

    fun show(message: String = DeviceStorage.retry) { current.value = message }
    fun clear() { current.value = null }

    fun report(error: Throwable): Boolean {
        if (!DeviceStorage.isFull(error)) return false
        show()
        return true
    }
}
