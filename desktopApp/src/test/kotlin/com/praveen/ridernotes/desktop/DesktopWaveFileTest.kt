package com.praveen.ridernotes.desktop

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import javax.sound.sampled.AudioSystem
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DesktopWaveFileTest {
    @Test
    fun `disk full cuts away an incomplete write and keeps preceding audio playable`() = withOutput { file ->
        var failNextWrite = false
        val disk = object : RandomAccessFile(file, "rw") {
            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                if (failNextWrite) {
                    failNextWrite = false
                    super.write(buffer, offset, 3)
                    throw IOException("There is not enough space on the disk")
                }
                super.write(buffer, offset, length)
            }
        }
        val recording = DesktopWaveFile(file, disk)
        val audio = byteArrayOf(1, 2, 3, 4, 5, 6)
        assertTrue(recording.append(audio, audio.size))
        failNextWrite = true
        assertFalse(recording.append(audio, audio.size))

        val result = recording.finish()
        assertEquals(RecordingEnd.LOW_STORAGE, result.reason)
        assertEquals(file, result.audio)
        assertFalse(recording.append(audio, audio.size))
        assertSame(result, recording.finish())
        AudioSystem.getAudioInputStream(file).use { stream ->
            assertEquals(3L, stream.frameLength)
            assertContentEquals(audio, stream.readBytes())
        }
    }

    @Test
    fun `audio remains on disk when the wave header cannot be finalized`() = withOutput { file ->
        val disk = object : RandomAccessFile(file, "rw") {
            override fun setLength(newLength: Long) = throw IOException("ENOSPC")
        }
        val recording = DesktopWaveFile(file, disk)
        val audio = byteArrayOf(1, 2, 3, 4)
        assertTrue(recording.append(audio, audio.size))

        val result = recording.finish()
        assertEquals(RecordingEnd.LOW_STORAGE, result.reason)
        assertNull(result.audio)
        assertEquals(file, result.recoveryFile)
        assertContentEquals(audio, file.readBytes().takeLast(audio.size).toByteArray())
    }

    @Test
    fun `aborted capture with no frames removes the empty draft`() = withOutput { file ->
        val recording = DesktopWaveFile(file)
        recording.fail(RecordingEnd.LOW_STORAGE)

        val result = recording.finish()
        assertEquals(RecordingEnd.LOW_STORAGE, result.reason)
        assertNull(result.audio)
        assertNull(result.recoveryFile)
        assertFalse(file.exists())
    }

    private fun withOutput(test: (File) -> Unit) {
        val directory = Files.createTempDirectory("rider-pc-wave-test").toFile()
        try {
            test(File(directory, "recording.wav"))
        } finally {
            directory.deleteRecursively()
        }
    }
}
