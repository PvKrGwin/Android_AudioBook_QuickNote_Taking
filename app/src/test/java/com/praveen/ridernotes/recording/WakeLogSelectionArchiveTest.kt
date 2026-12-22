package com.praveen.ridernotes.recording

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream

class WakeLogSelectionArchiveTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root by lazy { temporary.newFolder("wake-events") }
    private val logs by lazy { WakeLogFiles(root) }
    private val profileA = "1a".repeat(12)
    private val profileB = "2b".repeat(12)
    private val wake = WakeAudioAnalysis.wav(shortArrayOf(123, 456))
    private val command = WakeAudioAnalysis.wav(shortArrayOf(-77))

    private fun save(label: WakeLabel, profile: String, text: String = "heard words"): String {
        val id = UUID.randomUUID().toString()
        val missed = label == WakeLabel.FN
        val data = JSONObject().put("schema", WakeLogFiles.SCHEMA).put("id", id).put("timeUtcMs", 42L)
            .put("audioOptIn", true).put("inNote", false).put("output", "phone_speaker")
            .put("phrase", if (missed) "Missed wake" else "Hey Notes")
            .put("outcome", if (missed) "missed_wake" else "no_command")
            .put("settings", JSONObject().put("personalVoiceEnabled", true))
            .put("media", JSONObject().put("playingAtWake", true))
            .put("referenceAvailable", true)
            .put("referenceComparison", JSONObject().put("referenceId", profile).put("spectrumOverlap", .718))
            .put("fields", JSONObject().put("wakeInput", "PHONE")
                .put("wakeEngine", if (missed) "manual_fn" else "wake_native")
                .put("wakeVoiceCheck", "sensitive score").put("recentRejection", "sensitive rejection")
                .put("commandDecision", "sensitive command"))
            .put("wakeSignal", JSONObject().put("noiseFloorDbfs", -50))
            .put("transcripts", JSONArray().put(JSONObject().put("text", text).put("decision", "sensitive detail")))
        val baseline = JSONObject().put("referenceId", profile).put("summary", "sensitive enrollment")
        logs.save(data, baseline, wake, if (missed) null else command)
        logs.rate(id) { it.copy(label = label, intendedPhrase = if (missed) "Hey Notes" else "") }
        return id
    }

    private fun export(ids: Set<String>, clips: Boolean, enrollment: Boolean): Map<String, ByteArray> {
        val output = ByteArrayOutputStream()
        assertEquals(ids.size, logs.export(output, clips, ids, enrollment))
        val files = mutableMapOf<String, ByteArray>()
        ZipInputStream(output.toByteArray().inputStream()).use { zip ->
            while (true) {
                val part = zip.nextEntry ?: break
                check(files.put(part.name, zip.readBytes()) == null)
            }
        }
        return files
    }

    private fun Map<String, ByteArray>.json(name: String) = JSONObject(getValue(name).toString(Charsets.UTF_8))

    @Test fun onlyConfirmedIdsAndTheirOwnClipsSummariesAndCountsReachTheZip() {
        val one = save(WakeLabel.FP, profileA)
        val two = save(WakeLabel.FN, profileA)
        val excluded = save(WakeLabel.TP, profileB, "private transcript")
        val later = save(WakeLabel.PENDING, profileA, "private transcript")
        val files = export(setOf(one, two), clips = true, enrollment = true)
        assertEquals(setOf("README.txt", "manifest.json", "comparison.json", "references/$profileA.json",
            "events/$one/event.json", "events/$one/wake.wav", "events/$one/command.wav",
            "events/$two/event.json", "events/$two/wake.wav"), files.keys)
        val manifest = files.json("manifest.json")
        assertEquals(2, manifest.getInt("eventCount"))
        assertEquals(1, manifest.getInt("fnCount"))
        assertEquals(profileA, manifest.getJSONArray("referenceIds").getString(0))
        val index = manifest.getJSONArray("events")
        assertEquals(setOf(one, two), List(index.length()) { index.getJSONObject(it).getString("id") }.toSet())
        val groups = files.json("comparison.json").getJSONArray("groups")
        assertEquals(1, groups.length())
        val group = groups.getJSONObject(0)
        assertEquals(1, group.getInt("fp"))
        assertEquals(1, group.getInt("fn"))
        assertEquals(0, group.getInt("tp"))
        assertEquals(0, group.getInt("pending"))
        val serialized = files.values.joinToString { it.toString(Charsets.UTF_8) }
        for (sensitive in listOf(excluded, later, profileB, "private transcript")) assertFalse(serialized.contains(sensitive))
        assertArrayEquals(command, files.getValue("events/$one/command.wav"))
        assertArrayEquals(wake, files.getValue("events/$two/wake.wav"))
    }

    @Test fun audioAndEnrollmentChoicesAreIndependentAndLocalDataStaysIntact() {
        val one = save(WakeLabel.TP, profileA)
        val two = save(WakeLabel.FN, profileB)
        val ids = setOf(one, two)
        val path = "events/$one/event.json"
        val original = root.resolve(path).readBytes()
        for (clips in listOf(false, true)) {
            val files = export(ids, clips, enrollment = false)
            assertEquals(clips, files.keys.any { it.endsWith(".wav") })
            assertFalse(files.keys.any { it.startsWith("references/") })
            val manifest = files.json("manifest.json")
            assertEquals(0, manifest.getJSONArray("referenceIds").length())
            assertFalse(manifest.getBoolean("enrollmentRequested"))
            val groups = files.json("comparison.json").getJSONArray("groups")
            assertEquals(1, groups.length())
            assertFalse(groups.getJSONObject(0).has("referenceId"))
            val serialized = files.values.joinToString { it.toString(Charsets.UTF_8) }
            for (sensitive in listOf("sensitive", profileA, profileB, "spectrumOverlap")) assertFalse(serialized.contains(sensitive))
            for (id in ids) {
                val item = files.json("events/$id/event.json")
                assertFalse(item.has("referenceId"))
                assertFalse(item.has("referenceAvailable"))
                assertFalse(item.has("referenceComparison"))
                assertEquals("Hey Notes", item.getString("phrase"))
                assertEquals("heard words", item.getJSONArray("transcripts").getJSONObject(0).getString("text"))
                assertEquals(-50, item.getJSONObject("wakeSignal").getInt("noiseFloorDbfs"))
                assertEquals(clips, item.getBoolean("wakeClip"))
            }
        }
        val full = export(ids, clips = false, enrollment = true)
        assertFalse(full.keys.any { it.endsWith(".wav") })
        assertEquals(2, full.json("manifest.json").getJSONArray("referenceIds").length())
        assertEquals(2, full.json("comparison.json").getJSONArray("groups").length())
        assertTrue(full.json(path).has("referenceComparison"))
        assertEquals("sensitive score", full.json(path).getJSONObject("fields").getString("wakeVoiceCheck"))
        assertArrayEquals(original, root.resolve(path).readBytes())
        assertArrayEquals(wake, logs.clip(two, true).readBytes())
    }

    @Test fun emptyInvalidAndStaleSelectionsStopBeforeWritingOrDeletingAnything() {
        val kept = save(WakeLabel.FP, profileA)
        val gone = save(WakeLabel.FN, profileB)
        logs.delete(gone)
        for (ids in listOf(emptySet(), setOf(kept, "../unrelated"), setOf(kept, gone))) {
            val sink = ByteArrayOutputStream()
            assertTrue(runCatching { logs.export(sink, true, ids) }.isFailure)
            assertEquals(0, sink.size())
            assertTrue(runCatching { logs.deleteSelected(ids) }.isFailure)
            assertEquals(kept, logs.entries().single().id)
            assertArrayEquals(command, logs.clip(kept, false).readBytes())
        }
    }

    @Test fun selectedExportDoesNotDependOnUnrelatedRowsOrOmittedSnapshots() {
        val one = save(WakeLabel.FN, profileA)
        val two = save(WakeLabel.FP, profileB)
        root.resolve("events/$two/event.json").writeText("broken")
        val onlyOne = export(setOf(one), clips = false, enrollment = true)
        assertEquals(1, onlyOne.json("manifest.json").getInt("eventCount"))
        assertTrue(root.resolve("references/$profileA.json").delete())
        val sanitized = export(setOf(one), clips = false, enrollment = false)
        assertEquals("Hey Notes", sanitized.json("events/$one/event.json").getString("phrase"))
        assertTrue(runCatching { logs.deleteSelected(setOf(one, two)) }.isFailure)
        assertTrue(logs.clip(one, true).isFile)
        assertTrue(logs.clip(two, true).isFile)
    }

    @Test fun bulkDeletionExpiresOnlyUnsharedReferencesAndLeavesOtherFilesAlone() {
        val one = save(WakeLabel.FP, profileA)
        val two = save(WakeLabel.FN, profileB)
        val keep = save(WakeLabel.TP, profileA)
        val unrelated = root.resolve("unrelated.zip").apply { writeText("keep") }
        assertEquals(2, logs.deleteSelected(setOf(one, two)))
        assertEquals(keep, WakeLogFiles(root).entries().single().id)
        assertFalse(root.resolve("events/$one").exists())
        assertFalse(root.resolve("events/$two").exists())
        assertFalse(root.resolve("references/$profileB.json").exists())
        assertTrue(root.resolve("references/$profileA.json").isFile)
        assertArrayEquals(wake, logs.clip(keep, true).readBytes())
        assertEquals(1, logs.deleteSelected(setOf(keep)))
        assertFalse(root.resolve("references/$profileA.json").exists())
        assertEquals("keep", unrelated.readText())
    }
}
