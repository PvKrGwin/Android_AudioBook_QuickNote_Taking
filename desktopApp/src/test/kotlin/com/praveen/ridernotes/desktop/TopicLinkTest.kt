package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.common.TopicLink
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class TopicLinkTest {
    @Test
    fun `opens valid web URLs and registered app URIs`() {
        assertEquals("https", TopicLink.parse("https://example.com/notes").scheme)
        assertEquals("onenote", TopicLink.parse("onenote:https://example.com/notebook").scheme)
    }

    @Test
    fun `rejects missing links malformed links and deleted local files`() {
        val file = Files.createTempFile("rider-topic-link", ".txt")
        val target = file.toUri().toString()
        Files.delete(file)
        assertFails { TopicLink.parse(target) }
        assertFails { TopicLink.parse("https:/missing-host") }
        assertFails { TopicLink.parse(null) }
    }
}
