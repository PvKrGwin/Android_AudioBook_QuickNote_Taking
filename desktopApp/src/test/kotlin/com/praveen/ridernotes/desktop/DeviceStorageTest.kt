package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.DeviceStorage
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceStorageTest {
    @Test
    fun `file must fit while keeping space for metadata and finalization`() {
        val reserve = 64L * 1024 * 1024
        assertTrue(DeviceStorage.fits(reserve + 100, 100))
        assertFalse(DeviceStorage.fits(reserve + 99, 100))
        assertFalse(DeviceStorage.fits(0, 0))
    }

    @Test
    fun `out of space during replacement preserves the previous attachment`() {
        val directory = Files.createTempDirectory("rider-device-storage-test").toFile()
        try {
            val target = File(directory, "attachment.txt").apply { writeText("original") }
            assertFailsWith<DeviceStorage.Full> {
                DeviceStorage.writeAtomically(target) {
                    it.write("partial replacement".toByteArray())
                    throw IOException("ENOSPC")
                }
            }
            assertEquals("original", target.readText())
            assertEquals(listOf("attachment.txt"), directory.list().orEmpty().toList())
        } finally {
            directory.deleteRecursively()
        }
    }
}
