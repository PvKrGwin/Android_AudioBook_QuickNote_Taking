package com.praveen.ridernotes.recording

import org.json.JSONArray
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
import java.util.UUID
import java.util.zip.ZipInputStream

class MissedWakeLogTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root by lazy { temporary.newFolder("wake-logs") }
    private val logs by lazy { WakeLogFiles(root) }
    private val wake = WakeAudioAnalysis.wav(ShortArray(80_000) { it.toShort() })

    private fun event(missed: Boolean = true) = JSONObject()
        .put("schema", WakeLogFiles.SCHEMA).put("id", UUID.randomUUID().toString()).put("timeUtcMs", 42L)
        .put("audioOptIn", missed).put("inNote", false).put("output", "phone_speaker")
        .put("phrase", if (missed) "Missed wake" else "Hey Notes")
        .put("outcome", if (missed) "missed_wake" else "no_command")
        .put("fields", JSONObject().put("wakeInput", "PHONE")
            .put("wakeEngine", if (missed) "manual_fn" else "wake_native"))

    private fun export(clips: Boolean): Map<String, ByteArray> {
        val bytes = ByteArrayOutputStream()
        assertEquals(1, logs.export(bytes, clips))
        val parts = mutableMapOf<String, ByteArray>()
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            while (true) {
                val part = zip.nextEntry ?: break
                assertNull(parts.put(part.name, zip.readBytes()))
            }
        }
        return parts
    }

    private fun Map<String, ByteArray>.json(path: String) = JSONObject(getValue(path).toString(Charsets.UTF_8))

    @Test fun missedWakeRequiresExactlyOneConsentedIdleClip() {
        assertTrue(runCatching { logs.save(event(), null, null, null) }.isFailure)
        assertTrue(runCatching { logs.save(event(), null, wake, wake) }.isFailure)
        assertTrue(runCatching { logs.save(event().put("audioOptIn", false), null, wake, null) }.isFailure)
        assertTrue(runCatching { logs.save(event().put("inNote", true), null, wake, null) }.isFailure)
        assertTrue(logs.entries().isEmpty())

        logs.save(event(), null, wake, null)
        val entry = WakeLogFiles(root).entries().single()
        assertEquals(WakeLabel.FN, entry.review.label)
        assertEquals("", entry.review.intendedPhrase)
        assertEquals("Missed wake", entry.phrase)
        val prefix = "events/" + entry.id + "/"
        val metadata = export(false)
        assertFalse(metadata.keys.any { it.endsWith(".wav") })
        assertFalse(metadata.json(prefix + "event.json").getBoolean("wakeClip"))
        assertEquals(1, metadata.json("manifest.json").getInt("fnCount"))
        val group = metadata.json("comparison.json").getJSONArray("groups").getJSONObject(0)
        assertTrue(group.isNull("reviewedPrecision"))
        assertEquals(0.0, group.getDouble("reportedRecall"), .001)
        val full = export(true)
        assertEquals(listOf(prefix + "wake.wav"), full.keys.filter { it.endsWith(".wav") })
        assertArrayEquals(wake, full.getValue(prefix + "wake.wav"))
        val row = full.json(prefix + "event.json")
        assertTrue(row.getBoolean("wakeClip"))
        assertFalse(row.getBoolean("commandClip"))
        assertEquals("FN", row.getJSONObject("review").getString("label"))
    }

    @Test fun staleRatingsCannotTurnMissesIntoDetectionsOrRelabelAnOlderDetectionAsMissed() {
        val missed = event()
        val detected = event(false)
        logs.save(missed, null, wake, null)
        logs.save(detected, null, null, null)
        val id = detected.getString("id")
        // A pre-FN review has no intendedPhrase field.
        val old = JSONObject().put("label", "TP").put("environment", "CAR")
            .put("command", "MISSED").put("expected", "Record")
        root.resolve("events/$id/review.json").writeText(old.toString())
        assertNull(logs.rate(missed.getString("id")) { it.copy(label = WakeLabel.TP) })
        assertNull(logs.rate(missed.getString("id")) { it.copy(intendedPhrase = "Play") })
        assertNull(logs.rate(missed.getString("id")) { it.copy(command = CommandReview.CORRECT) })
        assertNull(logs.rate(id) { it.copy(label = WakeLabel.FN) })
        val entries = WakeLogFiles(root).entries().associateBy { it.id }
        assertEquals(WakeLabel.FN, entries.getValue(missed.getString("id")).review.label)
        assertEquals(WakeReview(WakeLabel.TP, WakeEnvironment.CAR, CommandReview.MISSED, "Record"),
            entries.getValue(id).review)
    }

    @Test fun editingIntendedPhraseUpdatesExportAndComparesOnlyAgainstItsSavedReference() {
        val enrolled = JSONObject().put("id", "hey notes").put("acousticSamples", 5)
            .put("acoustics", JSONObject().put("rmsDbfs", -34.0))
        val phone = JSONObject().put("phrases", JSONArray().put(enrolled))
        val baseline = JSONObject().put("referenceId", "a".repeat(24))
            .put("routes", JSONObject().put("PHONE", phone))
        val missed = event().put("wakeSignal", JSONObject().put("acoustics", JSONObject().put("rmsDbfs", -41.0)))
        val id = missed.getString("id")
        logs.save(missed, baseline, wake, null)
        logs.rate(id) { it.copy(intendedPhrase = "Hey Notes") }
        assertEquals("Hey Notes", WakeLogFiles(root).entries().single().phrase)
        val archive = export(false)
        val item = archive.json("manifest.json").getJSONArray("events").getJSONObject(0)
        assertEquals("FN", item.getString("label"))
        assertEquals("Hey Notes", item.getString("phrase"))
        val group = archive.json("comparison.json").getJSONArray("groups").getJSONObject(0)
        assertEquals("Hey Notes", group.getString("phrase"))
        val path = item.getString("path")
        val row = archive.json(path)
        assertEquals("Hey Notes", row.getString("phrase"))
        assertEquals("Hey Notes", row.getJSONObject("review").getString("intendedPhrase"))
        val comparison = row.getJSONObject("referenceComparison")
        assertEquals("available", comparison.getString("status"))
        assertEquals("manual_review", comparison.getString("phraseSource"))
        assertEquals(baseline.getString("referenceId"), comparison.getString("referenceId"))
        assertEquals(-7.0, comparison.getDouble("rmsDeltaDb"), .001)
        logs.rate(id) { it.copy(intendedPhrase = "Rider Notes") }
        val changed = export(false).json(path)
        assertEquals("Rider Notes", changed.getString("phrase"))
        assertFalse(changed.optJSONObject("referenceComparison")?.has("rmsDeltaDb") == true)
    }

    @Test fun reportedMissesShareTheIntendedPhraseGroupAndOnlyAffectReportedRecall() {
        logs.save(event(), null, wake, null)
        logs.rate(logs.entries().single().id) { it.copy(intendedPhrase = "Hey Notes") }
        for (label in listOf(WakeLabel.TP, WakeLabel.TP, WakeLabel.FP, WakeLabel.FP, WakeLabel.PENDING)) {
            val detected = event(false)
            logs.save(detected, null, null, null)
            if (label != WakeLabel.PENDING) logs.rate(detected.getString("id")) { it.copy(label = label) }
        }
        val groups = WakeLogFiles.compare(WakeLogFiles(root).entries()).getJSONArray("groups")
        assertEquals(1, groups.length())
        val group = groups.getJSONObject(0)
        assertEquals("Hey Notes", group.getString("phrase"))
        assertEquals(2, group.getInt("tp"))
        assertEquals(2, group.getInt("fp"))
        assertEquals(1, group.getInt("fn"))
        assertEquals(1, group.getInt("pending"))
        assertEquals(.5, group.getDouble("reviewedPrecision"), 1e-8)
        assertEquals(2.0 / 3, group.getDouble("reportedRecall"), 1e-8)
    }

    @Test fun comparisonIsPrivateAndOnlyTheReviewedPhraseCanUseTheLocalizedRegion() {
        val phrase = JSONObject().put("id", "hey notes").put("acousticSamples", 5)
            .put("acoustics", JSONObject().put("rmsDbfs", -34.0))
        val profile = JSONObject().put("referenceId", "b".repeat(24)).put("routes",
            JSONObject().put("PHONE", JSONObject().put("phrases", JSONArray().put(phrase))))
        val earlier = JSONObject().put("regionSource", "comparison_keyword_tokens")
            .put("acoustics", JSONObject().put("rmsDbfs", -40.0))
        val data = event().put("wakeSignal", JSONObject().put("regionSource", "estimated_level_rise"))
            .put("wakeComparison", JSONObject().put("phrase", "Hey Notes").put("localizedSignal", earlier)
                .put("speakerCheck", "private verdict"))
        val id = data.getString("id")
        logs.save(data, profile, wake, null)
        logs.rate(id) { it.copy(intendedPhrase = "Hey Notes") }
        val row = logs.entries().single().data
        assertEquals("estimated_level_rise", row.getJSONObject("wakeSignal").getString("regionSource"))
        assertEquals("comparison_keyword_tokens", row.getJSONObject("referenceComparison").getString("regionSource"))
        assertEquals(-6.0, row.getJSONObject("referenceComparison").getDouble("rmsDeltaDb"), .001)
        val out = ByteArrayOutputStream()
        logs.export(out, includeClips = false, includeEnrollment = false)
        val files = mutableListOf<String>()
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (zip.nextEntry != null) files.add(zip.readBytes().toString(Charsets.UTF_8))
        }
        assertFalse(files.any { "private verdict" in it || "\"wakeComparison\"" in it })
        logs.rate(id) { it.copy(intendedPhrase = "Rider Notes") }
        assertEquals("estimated_level_rise", logs.entries().single().data
            .getJSONObject("referenceComparison").getString("regionSource"))
    }

    @Test fun comparisonRequiresIndependentConsent() {
        val old = JSONObject().put("enabled", true).put("audio", true).put("titles", true)
        assertFalse(WakeLogSettings.parse(old).compareWake)
        val on = WakeLogSettings(enabled = true, compareWake = true)
        assertEquals(on, WakeLogSettings.parse(on.json()))
        assertFalse(WakeLogSettings.parse(on.copy(enabled = false).json()).compareWake)
        assertFalse(on.audio || on.missed)
    }
}
