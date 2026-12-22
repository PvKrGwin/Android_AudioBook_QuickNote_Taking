package com.praveen.ridernotes.recording

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class WakeShareCacheTest {
    @get:Rule val temporary = TemporaryFolder()
    private val cache by lazy { temporary.newFolder("cache").canonicalFile }
    private val staging by lazy { File(cache, "wake-exports").apply { check(mkdir()) } }
    private val shares get() = File(cache, "wake-shares")
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private val name = "WakeLog-20261222-123456-ab123def.zip"
    private fun archive(text: String) = File.createTempFile("wake-", ".tmp", staging).apply { writeText(text) }

    @Test fun delayedCleanupOnlyDeletesGeneratedCopiesThatAreAtLeastOneHourOld() {
        val source = archive("first").apply { check(setLastModified(now - hour)) }
        val bytes = source.readBytes()
        var scheduled = false
        val first = WakeShareCache.publish(cache, source, name, now) {
            assertFalse(File(shares, name).exists())
            scheduled = true
        }
        assertTrue(scheduled)
        assertFalse(source.exists())
        assertEquals(File(shares, name), first)
        assertArrayEquals(bytes, first.readBytes())
        val second = WakeShareCache.publish(cache, archive("second"),
            name.replace("ab123def", "deadbeef"), now + hour / 2) {}
        val untouched = listOf(
            File(cache, name),
            File(staging, name),
            File(shares, "notes.zip"),
            File(shares, "WakeLog-unrelated.zip")
        ).onEach { it.writeText("keep"); check(it.setLastModified(now - hour)) }
        val nested = File(shares, name.replace("ab123def", "abcdef99")).apply { check(mkdir()) }
        assertTrue(WakeShareCache.removeExpired(cache, now + hour - 1))
        assertTrue(first.exists())
        assertTrue(WakeShareCache.removeExpired(cache, now + hour))
        assertFalse(first.exists())
        assertEquals("second", second.readText())
        assertTrue(WakeShareCache.removeExpired(cache, now + 2 * hour))
        assertFalse(second.exists())
        assertTrue(nested.isDirectory)
        untouched.forEach { assertEquals("keep", it.readText()) }
    }

    @Test fun invalidRequestsAndSchedulingFailureNeverReturnAnExistingZip() {
        val source = archive("sensitive")
        for (invalid in listOf("../$name", "/$name", "WakeLog-20261222-123456-abc.zip", "notes.zip", "$name.tmp")) {
            assertTrue(runCatching { WakeShareCache.publish(cache, source, invalid, now) {} }.isFailure)
        }
        for (invalid in listOf(File(cache, "other.tmp"), File(staging, "note.wav"))) {
            invalid.writeText("unrelated")
            assertTrue(runCatching { WakeShareCache.publish(cache, invalid, name, now) {} }.isFailure)
            assertEquals("unrelated", invalid.readText())
        }
        assertTrue(runCatching { WakeShareCache.publish(cache, archive(""), name, now) {} }.isFailure)
        assertTrue(runCatching { WakeShareCache.publish(cache, source, name, now) { error("queue failed") } }.isFailure)
        assertFalse(File(shares, name).exists())
        assertEquals("sensitive", source.readText())
        val first = WakeShareCache.publish(cache, source, name, now) {}
        val other = archive("replacement")
        assertTrue(runCatching { WakeShareCache.publish(cache, other, name, now) {} }.isFailure)
        assertEquals("sensitive", first.readText())
        assertEquals("replacement", other.readText())
    }

    @Test fun activeCopiesAreBoundedAndAreNeverEvictedByAnotherShare() {
        val active = List(8) { i ->
            WakeShareCache.publish(cache, archive("file $i"), name.replace("ab123def", "0000000$i"), now) {}
        }
        val pending = archive("next")
        assertTrue(runCatching { WakeShareCache.publish(cache, pending, name, now + 500L) {} }.isFailure)
        active.forEachIndexed { index, file -> assertEquals("file $index", file.readText()) }
        val fresh = WakeShareCache.publish(cache, pending, name, now + hour) {}
        assertEquals("next", fresh.readText())
        assertTrue(active.none { it.exists() })
        val huge = archive("large")
        RandomAccessFile(huge, "rw").use { it.setLength(256L * 1024 * 1024) }
        assertTrue(runCatching {
            WakeShareCache.publish(cache, huge, name.replace("ab123def", "eeeeeeee"), now + hour) {}
        }.isFailure)
        assertEquals("next", fresh.readText())
    }
}
