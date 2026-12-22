package com.praveen.ridernotes.recording

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.zip.ZipInputStream

class WakeLogArchiveTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root by lazy { temporary.newFolder("wake-logs") }
    private val logs by lazy { WakeLogFiles(root) }
    private val first = UUID.randomUUID().toString()
    private val second = UUID.randomUUID().toString()
    private val reference = "fc101fed".repeat(3)
    private val baseline = JSONObject().put("referenceId", reference)
    private val wake = WakeAudioAnalysis.wav(shortArrayOf(123, 456))
    private val command = WakeAudioAnalysis.wav(shortArrayOf(-789))

    private fun event(id: String, audio: Boolean = false, inNote: Boolean = false) =
        JSONObject().put("schema", WakeLogFiles.SCHEMA).put("id", id).put("timeUtcMs", 42L)
            .put("audioOptIn", audio).put("inNote", inNote).put("output", "phone_speaker")
            .put("phrase", "Hey Notes").put("outcome", "no_command")
            .put("fields", JSONObject().put("wakeInput", "PHONE"))
            .put("media", JSONObject().put("playingAtWake", true))
            .put("settings", JSONObject().put("personalVoiceEnabled", true))

    private fun archive(clips: Boolean): Map<String, ByteArray> {
        val bytes = ByteArrayOutputStream()
        val count = logs.export(bytes, clips)
        val files = mutableMapOf<String, ByteArray>()
        ZipInputStream(bytes.toByteArray().inputStream()).use { input ->
            while (true) {
                val part = input.nextEntry ?: break
                assertNull(files.put(part.name, input.readBytes()))
                input.closeEntry()
            }
        }
        val manifest = JSONObject(files.getValue("manifest.json").toString(Charsets.UTF_8))
        assertEquals(count, manifest.getInt("eventCount"))
        assertEquals(WakeLogFiles.SCHEMA, manifest.getString("schema"))
        assertEquals(clips, manifest.getBoolean("clipsRequested"))
        val index = manifest.getJSONArray("events")
        assertEquals(count, index.length())
        for (i in 0 until count) {
            val row = index.getJSONObject(i)
            val data = JSONObject(files.getValue(row.getString("path")).toString(Charsets.UTF_8))
            val id = data.getString("id")
            assertEquals(row.getString("id"), id)
            assertEquals(row.getString("label"), data.getJSONObject("review").getString("label"))
            for (part in listOf("wake", "command")) {
                assertEquals(files.containsKey("events/" + id + "/" + part + ".wav"), data.getBoolean(part + "Clip"))
            }
        }
        return files
    }

    @Test fun exportOnlyIncludesListedEventPathsAndExplicitlyRequestedClips() {
        logs.save(event(first, audio = true), baseline, wake, command)
        logs.save(event(second), baseline, null, null)
        File(root, "events/" + first + "/other.wav").writeText("unrelated")
        File(root, "events/" + second + "/wake.wav").writeText("unlisted")
        File(root, "events/.pending-abandoned").apply { mkdir() }.resolve("event.json").writeText("partial")
        File(root, "references/orphan.json").writeText("not referenced")
        File(root, "voice-note.wav").writeText("private")
        val expected = setOf("README.txt", "manifest.json", "comparison.json", "references/" + reference + ".json",
            "events/" + first + "/event.json", "events/" + second + "/event.json")
        assertEquals(expected, archive(false).keys)
        val mediaArchive = archive(true)
        val prefix = "events/" + first + "/"
        assertEquals(expected + setOf(prefix + "wake.wav", prefix + "command.wav"), mediaArchive.keys)
        assertArrayEquals(wake, mediaArchive.getValue(prefix + "wake.wav"))
        assertArrayEquals(command, mediaArchive.getValue(prefix + "command.wav"))
        // Exporting metadata first must not silently erase the local audio opt-in.
        assertTrue(logs.entries().single { it.id == first }.clips)
    }

    @Test fun noAudioCanEnterANoteEventOrAnEventWithoutConsent() {
        for (item in listOf(event(first), event(second, audio = true, inNote = true))) {
            assertTrue(runCatching { logs.save(item, null, wake, null) }.isFailure)
            assertTrue(runCatching { logs.save(item, null, null, command) }.isFailure)
            logs.save(item, null, null, null)
            // Recheck the consent fields at export even if a stale clip flag exists.
            val folder = File(root, "events/" + item.getString("id"))
            File(folder, "event.json").writeText(item.put("wakeClip", true).toString())
            File(folder, "wake.wav").writeBytes(wake)
        }
        assertFalse(archive(true).keys.any { it.endsWith(".wav") })
    }

    @Test fun reviewUsesOneIdAtIdenticalTimesAndReferenceExpiresWithItsLastEvent() {
        val notes = temporary.newFolder("notes").resolve("note.wav").apply { writeText("keep") }
        logs.save(event(first), baseline, null, null)
        logs.save(event(second).put("command", "Play").put("outcome", "command"), baseline, null, null)
        assertTrue(runCatching { logs.save(event(first), null, null, null) }.isFailure)
        val answer = WakeReview(WakeLabel.TP, WakeEnvironment.CAR, CommandReview.MISSED, "Record")
        assertEquals(answer, logs.rate(first) { answer })
        logs.rate(second) { it.copy(label = WakeLabel.FP) }
        val reopened = WakeLogFiles(root).entries().associateBy { it.id }
        assertEquals(answer, reopened.getValue(first).review)
        assertEquals(WakeLabel.FP, reopened.getValue(second).review.label)
        assertEquals(1, archive(false).keys.count { it.startsWith("references/") })
        val ref = File(root, "references/" + reference + ".json")
        logs.delete(first)
        assertTrue(ref.isFile)
        assertNull(logs.rate(first) { error("must ignore stale review") })
        assertEquals(second, logs.entries().single().id)
        logs.delete(second)
        assertFalse(ref.exists())
        assertTrue(runCatching { logs.export(ByteArrayOutputStream(), false) }.isFailure)
        logs.clear()
        assertEquals("keep", notes.readText())
    }

    @Test fun arbitraryIdsCannotBecomeFilesOrOverwriteActualReviews() {
        for (id in listOf("", "../notes", "a/b", "0-0-0-0-0", first + "/../" + second)) {
            assertFalse(WakeLogFiles.validId(id))
            assertTrue(runCatching { logs.save(event(id), null, null, null) }.isFailure)
            assertTrue(runCatching { logs.rate(id) { it } }.isFailure)
            assertTrue(runCatching { logs.delete(id) }.isFailure)
        }
        val bad = JSONObject().put("referenceId", "../bogus")
        assertTrue(runCatching { logs.save(event(first), bad, null, null) }.isFailure)
        assertTrue(runCatching { logs.save(event(first).put("referenceId", reference), null, null, null) }.isFailure)
        assertTrue(logs.entries().isEmpty())
    }

    @Test fun archiveGroupsByConditionsAndExcludesPendingRatingsFromPrecision() {
        fun sample(level: Int, label: WakeLabel, env: WakeEnvironment = WakeEnvironment.QUIET,
                   change: (JSONObject) -> Unit = {}): WakeEntry {
            val data = event(UUID.randomUUID().toString()).put("referenceId", reference)
                .put("wakeSignal", JSONObject().put("noiseFloorDbfs", level))
            change(data)
            return WakeEntry(data, WakeReview(label, env))
        }
        val rows = listOf(
            sample(-48, WakeLabel.TP), sample(-42, WakeLabel.TP), sample(-31, WakeLabel.FP),
            sample(-55, WakeLabel.PENDING), sample(-20, WakeLabel.PENDING, WakeEnvironment.NOISY),
            sample(-50, WakeLabel.FP) { it.put("output", "bluetooth") },
            sample(-50, WakeLabel.FP) { it.getJSONObject("media").put("playingAtWake", false) },
            sample(-50, WakeLabel.FP) { it.getJSONObject("fields").put("wakeInput", "HEADSET") },
            sample(-50, WakeLabel.FP) { it.getJSONObject("settings").put("personalVoiceEnabled", false) },
            sample(-50, WakeLabel.FP) { it.put("referenceId", "a".repeat(24)) },
            sample(-50, WakeLabel.FP) { it.put("inNote", true) },
            sample(-50, WakeLabel.FP) { it.put("phrase", "Rider Notes") }
        )
        val groups = WakeLogFiles.compare(rows).getJSONArray("groups")
        assertEquals(9, groups.length())
        val all = List(groups.length()) { groups.getJSONObject(it) }
        val quiet = all.single { it.getInt("tp") == 2 }
        assertEquals(1, quiet.getInt("fp"))
        assertEquals(1, quiet.getInt("pending"))
        assertEquals(2.0 / 3, quiet.getDouble("reviewedPrecision"), 1e-8)
        assertEquals(-45.0, quiet.getJSONObject("TP").getJSONObject("noiseFloorDbfs").getDouble("median"), .001)
        assertTrue(all.single { it.getString("environment") == "NOISY" }.isNull("reviewedPrecision"))
    }

    @Test fun fullLogsRefuseNewDataAndPreserveOlderEvents() {
        logs.save(event(first), null, null, null)
        val padding = File(root, "reserved")
        RandomAccessFile(padding, "rw").use { it.setLength(WakeLogFiles.MAX_BYTES) }
        assertEquals(WakeLogFiles.FULL, runCatching { logs.save(event(second), baseline, null, null) }.exceptionOrNull()?.message)
        assertTrue(padding.delete())
        assertEquals(first, logs.entries().single().id)
        assertFalse(File(root, "references/" + reference + ".json").exists())
        repeat(WakeLogFiles.MAX_EVENTS - 1) {
            check(File(root, "events/" + UUID.randomUUID()).mkdir())
        }
        assertEquals(WakeLogFiles.FULL, runCatching { logs.save(event(second), null, null, null) }.exceptionOrNull()?.message)
        assertTrue(File(root, "events/" + first + "/event.json").isFile)
    }
}
