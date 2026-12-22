package com.praveen.ridernotes.recording

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.Serializable
import java.security.MessageDigest
import java.util.UUID

/** An exact snapshot of the rows shown for confirmation, including across a
 * document picker round trip. A restarted process cannot reuse an old revision. */
internal class WakeLogSelection(ids: Collection<String>, val revision: Long) : Serializable {
    val ids = ids.toSet()
    private val process = processId

    init {
        require(this.ids.isNotEmpty() && this.ids.size == ids.size &&
            this.ids.size <= WakeLogFiles.MAX_EVENTS && this.ids.all { WakeLogFiles.validId(it) })
    }

    fun current(version: Long): Boolean = process == processId && version == revision

    companion object {
        private val processId = UUID.randomUUID().toString()
    }
}

internal data class WakeZipRequest(
    val selection: WakeLogSelection,
    val includeClips: Boolean = false,
    val includeEnrollment: Boolean = false
) : Serializable {
    fun write(files: WakeLogFiles, stream: OutputStream): Int =
        files.export(stream, includeClips, selection.ids, includeEnrollment)
}

/** The document picker can supply a cloud-backed document even for Save to
 * phone. Check the provider's actual bytes before reporting a successful save. */
internal fun copyWakeZip(archive: File, write: () -> OutputStream, read: () -> InputStream) {
    fun digest(input: InputStream): ByteArray = input.use {
        val hash = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(64 * 1024)
        while (true) {
            val count = it.read(bytes)
            if (count < 0) break
            hash.update(bytes, 0, count)
        }
        hash.digest()
    }
    write().use { output -> archive.inputStream().use { it.copyTo(output) } }
    check(digest(archive.inputStream()).contentEquals(digest(read())))
}
