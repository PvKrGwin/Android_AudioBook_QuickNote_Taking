package com.praveen.ridernotes.topics

import com.praveen.ridernotes.common.topic.TopicAttachmentFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TopicAttachmentFilesTest {
    private val id = "a0b1c2d3-1234-5678-90ab-1234567890ab"

    @Test
    fun zipClassificationUsesTheFileExtensionOnEitherPlatform() {
        assertTrue(TopicAttachmentFiles.isZip("assets/${id}_research.ZIP"))
        assertTrue(TopicAttachmentFiles.isZip("C:\\notes\\research.zip"))
        assertFalse(TopicAttachmentFiles.isZip("assets/research.zip.pdf"))
        assertFalse(TopicAttachmentFiles.isZip("assets/archive.zip/report.pdf"))
        assertFalse(TopicAttachmentFiles.isZip(null))
    }

    @Test
    fun displayedFilenameRetainsDatesAndAmbiguousReplacementPrefixes() {
        assertEquals("research.zip", TopicAttachmentFiles.displayName("assets/${id}_research.zip"))
        assertEquals("20261214_notes.zip", TopicAttachmentFiles.displayName("assets/${id}_20261214_notes.zip"))
        assertEquals("deadbeef_research.zip", TopicAttachmentFiles.displayName("assets/${id}_deadbeef_research.zip"))
        assertEquals("Research.ZIP", TopicAttachmentFiles.displayName("C:\\notes\\${id}_Research.ZIP"))
        assertEquals("plain_name.zip", TopicAttachmentFiles.displayName("assets/plain_name.zip"))
    }

    @Test
    fun zipOpeningUsesCanonicalMimeEvenWhenAProviderReportsAGenericType() {
        assertEquals("application/zip", TopicAttachmentFiles.openMimeType("assets/research.ZIP", "application/octet-stream"))
        assertEquals("application/zip", TopicAttachmentFiles.openMimeType("assets/research.zip", null))
        assertEquals("application/pdf", TopicAttachmentFiles.openMimeType("assets/research.pdf", "application/pdf"))
        assertEquals("*/*", TopicAttachmentFiles.openMimeType("assets/research", " "))
    }
}
