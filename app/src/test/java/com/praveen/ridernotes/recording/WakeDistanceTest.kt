package com.praveen.ridernotes.recording

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream

class WakeDistanceTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root by lazy { temporary.newFolder("wake-events") }
    private val logs by lazy { WakeLogFiles(root) }

    private fun save(missed: Boolean = false, time: Long = 42L): String {
        val id = UUID.randomUUID().toString()
        val data = JSONObject().put("schema", WakeLogFiles.SCHEMA).put("id", id).put("timeUtcMs", time)
            .put("audioOptIn", missed).put("inNote", false).put("output", "phone_speaker")
            .put("phrase", if (missed) "Missed wake" else "Hey Notes")
            .put("outcome", if (missed) WakeLogFiles.MISSED else "no_command")
            .put("fields", JSONObject().put("wakeEngine", if (missed) "manual_fn" else "wake_native"))
        logs.save(data, null, if (missed) WakeAudioAnalysis.wav(shortArrayOf(123, 456)) else null, null)
        return id
    }

    @Test fun everyRangeRoundTripsAlongsideTheCommandReview() {
        for (range in WakeDistance.entries) {
            val review = WakeReview(WakeLabel.TP, WakeEnvironment.CAR, CommandReview.MISSED, "Record",
                distance = range)
            assertEquals(range.name, review.json().getString("distanceRangeCm"))
            assertEquals(review, WakeReview.read(review.json()))
        }
    }

    @Test fun legacyAndUnrecognizedDistancesPreserveTheRestOfTheReview() {
        val legacy = JSONObject().put("label", "FN").put("environment", "NOISY")
            .put("command", "UNKNOWN").put("intendedPhrase", "Rider Notes")
        val review = WakeReview(WakeLabel.FN, WakeEnvironment.NOISY, intendedPhrase = "Rider Notes")
        assertEquals(review, WakeReview.read(legacy))
        for (value in listOf(JSONObject.NULL, 55, "future_range")) {
            assertEquals(review, WakeReview.read(legacy.put("distanceRangeCm", value)))
        }
        assertEquals(WakeDistance.UNKNOWN, WakeReview.read(null).distance)
    }

    @Test fun lastExplicitChoiceSurvivesReopeningWithoutAssigningItToOtherEvents() {
        assertEquals(WakeDistance.UNKNOWN, logs.lastDistance())
        val first = save()
        logs.rate(first, rememberDistance = true) { it.copy(distance = WakeDistance.CM_20_49) }
        val second = save()
        val reopened = WakeLogFiles(root)
        assertEquals(WakeDistance.CM_20_49, reopened.lastDistance())
        assertEquals(WakeDistance.UNKNOWN, reopened.entries().single { it.id == second }.review.distance)
        reopened.rate(second, rememberDistance = true) { it.copy(distance = WakeDistance.CM_100_199) }
        reopened.rate(first) { it.copy(label = WakeLabel.FP) }
        assertEquals(WakeDistance.CM_100_199, WakeLogFiles(root).lastDistance())
        val saved = logs.entries().associate { it.id to it.review.distance }
        assertEquals(WakeDistance.CM_20_49, saved[first])
        assertEquals(WakeDistance.CM_100_199, saved[second])
    }

    @Test fun invalidOrDeletedEventCannotChangeTheRememberedRange() {
        val id = save(missed = true)
        logs.rate(id, rememberDistance = true) { it.copy(distance = WakeDistance.IN_POCKET) }
        assertNull(logs.rate(id, rememberDistance = true) {
            it.copy(label = WakeLabel.TP, distance = WakeDistance.UNDER_20)
        })
        val deleted = save()
        logs.delete(deleted)
        assertNull(logs.rate(deleted, rememberDistance = true) { it.copy(distance = WakeDistance.CM_300_PLUS) })
        assertEquals(WakeDistance.IN_POCKET, WakeLogFiles(root).lastDistance())
        assertEquals(WakeDistance.IN_POCKET, logs.entries().single().review.distance)
    }

    @Test fun explicitUnknownAndClearingTheLogBothResetTheSuggestion() {
        val id = save()
        logs.rate(id, rememberDistance = true) { it.copy(distance = WakeDistance.CM_200_299) }
        logs.rate(id, rememberDistance = true) { it.copy(distance = WakeDistance.UNKNOWN) }
        assertEquals(WakeDistance.UNKNOWN, WakeLogFiles(root).lastDistance())
        assertEquals(WakeDistance.UNKNOWN, logs.entries().single().review.distance)
        logs.rate(id, rememberDistance = true) { it.copy(distance = WakeDistance.CM_300_PLUS) }
        logs.clear()
        assertEquals(WakeDistance.UNKNOWN, WakeLogFiles(root).lastDistance())
    }

    @Test fun pendingDetectedWakeCannotHideTheNewestUnlabelledMissAfterRestart() {
        val first = save(missed = true, time = 10L)
        val second = save(missed = true, time = 20L)
        val pending = save(time = 30L)
        val reopened = WakeLogFiles(root)
        assertEquals(second, reopened.newestUntitledMiss()?.id)
        reopened.rate(second) { it.copy(intendedPhrase = "Chit-Chat Notes") }
        assertEquals(first, reopened.newestUntitledMiss()?.id)
        reopened.delete(first)
        assertNull(reopened.newestUntitledMiss())
        assertEquals(WakeLabel.PENDING, reopened.entries().single { it.id == pending }.review.label)
        reopened.rate(second) { it.copy(intendedPhrase = "") }
        assertEquals(second, reopened.newestUntitledMiss()?.id)
        reopened.clear()
        assertNull(reopened.newestUntitledMiss())
    }

    @Test fun changingOrClearingAMissedWakeTitleKeepsItsDistance() {
        val id = save(missed = true)
        logs.rate(id, rememberDistance = true) { it.copy(distance = WakeDistance.CM_20_49) }
        for (phrase in listOf("Hey Notes", "Rider Notes", "Panda Notes", "Tik-Tik Notes", "Chit-Chat Notes", "")) {
            logs.rate(id) { it.copy(intendedPhrase = phrase) }
            val saved = WakeLogFiles(root).entries().single()
            assertEquals(phrase.ifBlank { "Missed wake" }, saved.phrase)
            assertEquals(phrase, saved.review.intendedPhrase)
            assertEquals(WakeDistance.CM_20_49, saved.review.distance)
            assertEquals(WakeLabel.FN, saved.review.label)
        }
    }

    @Test fun metadataOnlyExportIndexesEachEventsOwnRangeIncludingMissesAndUnknowns() {
        val tp = save()
        val fn = save(missed = true)
        logs.rate(tp, rememberDistance = true) {
            it.copy(label = WakeLabel.TP, command = CommandReview.MISSED, distance = WakeDistance.CM_50_99)
        }
        logs.rate(fn, rememberDistance = true) {
            it.copy(intendedPhrase = "Hey Notes", distance = WakeDistance.IN_POCKET)
        }
        val pending = save()
        val expected = mapOf(tp to "CM_50_99", fn to "IN_POCKET", pending to "UNKNOWN")
        val output = ByteArrayOutputStream()
        assertEquals(expected.size, logs.export(output, includeClips = false, selectedIds = expected.keys,
            includeEnrollment = false))
        val files = mutableMapOf<String, JSONObject>()
        ZipInputStream(output.toByteArray().inputStream()).use { zip ->
            while (true) {
                val part = zip.nextEntry ?: break
                assertFalse(part.name.endsWith(".wav"))
                if (part.name.endsWith(".json")) files[part.name] = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
            }
        }
        val index = files.getValue("manifest.json").getJSONArray("events")
        assertEquals(expected.size, index.length())
        val indexed = (0 until index.length()).associate { i ->
            val row = index.getJSONObject(i)
            val event = files.getValue(row.getString("path"))
            assertEquals(row.getString("id"), event.getString("id"))
            val range = row.getString("distanceRangeCm")
            assertEquals(range, event.getJSONObject("review").getString("distanceRangeCm"))
            if (row.getString("id") == fn) {
                assertEquals("Hey Notes", row.getString("phrase"))
                assertEquals("Hey Notes", event.getJSONObject("review").getString("intendedPhrase"))
            }
            row.getString("id") to range
        }
        assertEquals(expected, indexed)
        val groups = files.getValue("comparison.json").getJSONArray("groups")
        assertEquals(expected.values.toSet(), (0 until groups.length()).map {
            groups.getJSONObject(it).getString("distanceRangeCm")
        }.toSet())
    }
}
