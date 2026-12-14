package com.praveen.ridernotes.cloud

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneMediaStorageStatisticsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun attachmentsCountRegardlessOfExtensionWhileGeneratedBackupsAndTempsStayExcluded() {
        val filesDir = temporary.newFolder("files")
        write(filesDir, "voice_notes/note.m4a", 11)
        write(filesDir, "voice_notes/note.json", 7)
        write(filesDir, "topic_library/topics.json", 13)
        write(filesDir, "topic_library/assets/id_reference.zip", 29)
        write(filesDir, "topic_library/assets/id_upper.ZIP", 31)
        write(filesDir, "topic_library/assets/nested/id_payload.tmp", 17)
        write(filesDir, "topic_library/assets/id_photo.png", 19)

        write(filesDir, "topic_library/RiderNotes_Topics_Backup.zip", 101)
        write(filesDir, "topic_library/RiderNotes_Full_Backup.zip", 103)
        write(filesDir, "topic_library/topics.tmp", 107)
        write(filesDir, "topic_library/rider-write-123.tmp", 109)
        write(filesDir, "voice_notes/rider-write-456.tmp", 113)
        write(filesDir, "topic_library/assets_backup/old.zip", 127)

        assertEquals(127L, PhoneMediaStorage.localStorageBytes(filesDir))
    }

    @Test
    fun anOffloadedZipNoLongerContributesToLocalUsage() {
        val filesDir = temporary.newFolder("files")
        write(filesDir, "topic_library/topics.json", 8)
        val archive = write(filesDir, "topic_library/assets/id_archive.zip", 64)
        assertEquals(72L, PhoneMediaStorage.localStorageBytes(filesDir))

        check(archive.delete())

        assertEquals(8L, PhoneMediaStorage.localStorageBytes(filesDir))
    }

    @Test
    fun missingLibraryFoldersHaveNoLocalUsage() {
        assertEquals(0L, PhoneMediaStorage.localStorageBytes(temporary.newFolder("empty")))
    }

    private fun write(root: File, path: String, bytes: Int): File = File(root, path).apply {
        parentFile?.mkdirs()
        writeBytes(ByteArray(bytes) { (it % 251).toByte() })
    }
}
