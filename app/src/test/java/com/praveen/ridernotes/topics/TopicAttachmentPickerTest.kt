package com.praveen.ridernotes.topics

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TopicAttachmentPickerTest {
    @Test
    fun requireAnExplicitHeadingForFilesImagesAndZipArchives() {
        for (zipOnly in listOf(false, true)) {
            val draft = TopicAttachmentDraft("folder", zipOnly, notes = "Optional context")
            assertNull(draft.forPicker())
            assertNull(draft.copy(heading = "  \n  ").forPicker())
            val pending = draft.copy(heading = "  My own heading  ").forPicker()
            assertEquals(
                TopicAttachmentDraft("folder", zipOnly, "My own heading", "Optional context", picking = true),
                pending
            )
            assertNull(requireNotNull(pending).forPicker())
        }
    }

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
