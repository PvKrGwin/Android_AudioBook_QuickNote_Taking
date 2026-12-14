package com.praveen.ridernotes.topics

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TopicAttachmentPickerTest {
    @Test
    fun zipPickerIncludesCommonArchiveAndGenericProviderMimeTypes() {
        val types = TopicAttachmentPicker.mimeTypes(zipOnly = true).toSet()

        assertTrue(types.containsAll(setOf(
            "application/zip", "application/x-zip", "application/x-zip-compressed",
            "multipart/x-zip", "application/octet-stream"
        )))
    }

    @Test
    fun aGenericMimeLabelCannotBypassZipFilenameValidation() {
        TopicAttachmentPicker.requireAcceptedName("Course notes.zip", zipOnly = true)
        listOf("Course notes.pdf", "archive.zip.exe", "archive.zip/readme.txt", "attachment").forEach { name ->
            val error = runCatching { TopicAttachmentPicker.requireAcceptedName(name, zipOnly = true) }.exceptionOrNull()
            assertTrue(name, error is IllegalArgumentException)
            assertEquals("Choose a ZIP archive with a .zip filename.", error?.message)
        }
    }

    @Test
    fun ordinaryFileSelectionRemainsUnrestricted() {
        assertArrayEquals(arrayOf("*/*"), TopicAttachmentPicker.mimeTypes(zipOnly = false))
        listOf("photo.jpg", "document.pdf", "attachment", "notes.zip").forEach { name ->
            TopicAttachmentPicker.requireAcceptedName(name, zipOnly = false)
        }
    }
}
