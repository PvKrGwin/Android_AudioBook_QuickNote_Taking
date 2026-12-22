package com.praveen.ridernotes.recording

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream

class WakeLogSelectionTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun pickerRoundTripKeepsTheExactIdsAndOptionsAndRejectsRerating() {
        val ids = MutableList(500) { UUID.randomUUID().toString() }
        val original = ids.toSet()
        val snapshot = WakeLogSelection(ids, 42L)
        ids.clear()
        assertEquals(original, snapshot.ids)
        val defaults = WakeZipRequest(snapshot)
        assertFalse(defaults.includeClips)
        assertFalse(defaults.includeEnrollment)
        val serialized = ByteArrayOutputStream()
        ObjectOutputStream(serialized).use { it.writeObject(defaults.copy(includeClips = true)) }
        val restored = ObjectInputStream(serialized.toByteArray().inputStream()).use { it.readObject() as WakeZipRequest }
        assertEquals(original, restored.selection.ids)
        assertTrue(restored.selection.current(42L))
        assertFalse(restored.selection.current(43L))
        assertTrue(restored.includeClips)
        assertFalse(restored.includeEnrollment)
        val id = original.first()
        for (invalid in listOf(emptyList(), listOf(id, id), listOf("all"), listOf("../"), original + UUID.randomUUID().toString())) {
            assertTrue(runCatching { WakeLogSelection(invalid, 42L) }.isFailure)
        }
    }

    @Test fun chosenFalsePositivesAcrossPagesExportAndDeleteOnlyThoseEvents() {
        val files = WakeLogFiles(temporary.newFolder())
        val ids = List(21) { UUID.randomUUID().toString() }
        ids.forEachIndexed { index, id ->
            val event = JSONObject().put("id", id).put("timeUtcMs", index.toLong())
                .put("inNote", false).put("audioOptIn", true).put("phrase", "Hey Notes")
                .put("output", if (index % 2 == 0) "phone_speaker" else "bluetooth")
                .put("outcome", "no_command").put("fields", JSONObject().put("wakeVoiceCheck", "personal evidence"))
            files.save(event, null, WakeAudioAnalysis.wav(shortArrayOf(123)), null)
            files.rate(id) { it.copy(label = if (index == 10) WakeLabel.TP else WakeLabel.FP) }
        }
        val filter = WakeLogFilter(labels = setOf(WakeLabel.FP), output = WakeOutputFilter.SPEAKER)
        val results = filter.apply(files.entries())
        assertEquals(10, results.size)
        val checked = results.selectedWakeIds(setOf(ids[0], ids[20], ids[10], ids[13]))
        val request = WakeZipRequest(WakeLogSelection(checked, 12L))
        val buffer = ByteArrayOutputStream()
        assertEquals(2, request.write(files, buffer))
        val parts = mutableMapOf<String, String>()
        ZipInputStream(buffer.toByteArray().inputStream()).use { archive ->
            while (true) {
                val entry = archive.nextEntry ?: break
                parts[entry.name] = archive.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertEquals(setOf("README.txt", "manifest.json", "comparison.json", "events/${ids[0]}/event.json",
            "events/${ids[20]}/event.json"), parts.keys)
        assertFalse(parts.values.any { it.contains("personal evidence") })
        assertEquals(2, files.deleteSelected(checked))
        assertEquals(ids.toSet() - setOf(ids[0], ids[20]), files.entries().map { it.id }.toSet())
    }

    @Test fun phoneDestinationHasToReturnAllBytesBeforeSuccess() {
        val archive = temporary.newFile()
        val bytes = ByteArray(150_000) { (it % 203).toByte() }
        archive.writeBytes(bytes)
        val output = ByteArrayOutputStream()
        copyWakeZip(archive, { output }, { output.toByteArray().inputStream() })
        assertArrayEquals(bytes, output.toByteArray())
        for (broken in listOf(bytes.copyOf(20), bytes + byteArrayOf(1), bytes.copyOf().apply { this[0] = 4 })) {
            assertTrue(runCatching { copyWakeZip(archive, { ByteArrayOutputStream() }, { broken.inputStream() }) }.isFailure)
        }
        assertArrayEquals(bytes, archive.readBytes())
    }
}
