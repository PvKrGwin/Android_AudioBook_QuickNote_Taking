package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceSignatureAcoustics
import com.praveen.ridernotes.voice.VoiceSignatureObservation
import com.praveen.ridernotes.voice.VoiceSignatureProfile
import com.praveen.ridernotes.voice.VoiceSignatureRoute
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeReferenceTest {
    private val saved = List(5) { if (it == 4) floatArrayOf(.6f, .8f) else floatArrayOf(1f, 0f) }
    private val phone = VoiceSignatureProfile(
        saved = mapOf("hey notes" to saved),
        draft = mapOf("pause" to saved),
        draftObservations = mapOf("pause" to List(5) { VoiceSignatureObservation("draft only") }),
        savedObservations = mapOf("hey notes" to List(5) { i ->
            VoiceSignatureObservation(
                local = if (i == 0) "" else "Hey Notes",
                scrib = if (i == 0) null else "hay nodes",
                acoustics = VoiceSignatureAcoustics(700.0, -40.0 + i, -14.0, .8,
                    listOf(100.0, 110.0, 130.0), 750.0, 1400.0, List(6) { 1.0 / 6 })
            )
        })
    )
    private val headset = VoiceSignatureProfile(saved = mapOf("play" to saved))

    @Test fun trainingSummariesSeparateMicrophonesAndLeaveOutSelfComparisons() {
        val report = WakeReference.summarize { if (it == VoiceSignatureRoute.PHONE) phone else headset }
        val routes = report.getJSONObject("routes")
        val phoneRoute = routes.getJSONObject("PHONE")
        assertEquals(1, phoneRoute.getInt("phraseCount"))
        val wake = phoneRoute.getJSONArray("phrases").getJSONObject(0)
        assertEquals("hey notes", wake.getString("id"))
        assertEquals("hey_wake", wake.getString("group"))
        assertEquals(5, wake.getInt("acousticSamples"))
        assertEquals(.6, wake.getDouble("minVoiceConsistency"), .0001)
        assertEquals(1.0, wake.getDouble("medianVoiceConsistency"), .0001)
        assertEquals(-38.0, wake.getJSONObject("acoustics").getDouble("rmsDbfs"), .001)
        val takes = wake.getJSONArray("takes")
        assertEquals("", takes.getJSONObject(0).getString("local"))
        assertTrue(takes.getJSONObject(0).isNull("scrib"))
        assertEquals("hay nodes", takes.getJSONObject(1).getString("scrib"))
        val play = routes.getJSONObject("HEADSET").getJSONArray("phrases").getJSONObject(0)
        assertEquals("play", play.getString("group"))
        assertEquals(0, play.getInt("acousticSamples"))
        assertFalse(play.has("acoustics"))
        val text = report.toString()
        for (disallowed in listOf("pause", "draft", "embedding", "vector", "waveform")) {
            assertFalse(text.contains(disallowed, ignoreCase = true))
        }
    }

    @Test fun keyDependsOnExportedReferenceOnlyAndCanBeUsedAsOneFileName() {
        val first = WakeReference.summarize { phone }.getString("referenceId")
        val same = WakeReference.summarize { phone.refreshAll() }.getString("referenceId")
        val changed = WakeReference.summarize { headset }.getString("referenceId")
        assertTrue(first.matches(Regex("[a-f0-9]{24}")))
        assertEquals(first, same)
        assertNotEquals(first, changed)
    }

    @Test fun unavailableProfileCannotEraseAnotherRouteOrLeakAnException() {
        val report = WakeReference.summarize {
            if (it == VoiceSignatureRoute.HEADSET) error("private path")
            VoiceSignatureProfile()
        }
        val routes = report.getJSONObject("routes")
        assertEquals("unavailable", routes.getJSONObject("HEADSET").getString("status"))
        assertEquals("empty", routes.getJSONObject("PHONE").getString("status"))
        assertFalse(report.toString().contains("private path"))
    }

    @Test fun comparisonUsesAcousticsFromTheSameMicrophoneAndExactPhraseOnly() {
        val summary = WakeReference.summarize { if (it == VoiceSignatureRoute.PHONE) phone else headset }
        val features = phone.savedObservations.getValue("hey notes").first().acoustics!!
            .copy(rmsDbfs = -44.0, durationMs = 730.0, pitchHz = listOf(100.0, 120.0, 130.0))
        val event = JSONObject().put("acoustics", WakeReference.acoustics(listOf(features)))
            .put("acousticsSource", "trimmed").put("clippedFraction", .04)
        val diff = WakeReference.compare(summary, "Hey Notes", "PHONE", event)
        assertEquals("available", diff.getString("status"))
        assertEquals("hey notes", diff.getString("phraseId"))
        assertEquals(-6.0, diff.getDouble("rmsDeltaDb"), .001)
        assertEquals(30.0, diff.getDouble("durationDeltaMs"), .001)
        assertEquals(10.0, diff.getDouble("pitchMedianDeltaHz"), .001)
        assertEquals(1.0, diff.getDouble("spectrumOverlap"), .001)
        assertTrue(diff.getJSONArray("limitations").toString().contains("clipping"))
        for ((words, route) in listOf("Hey Notes" to "HEADSET", "Hey Notes" to "UNKNOWN",
            "Hey" to "PHONE", "hey nodes" to "PHONE", "Rider Notes" to "PHONE", "Play" to "HEADSET")) {
            val missing = WakeReference.compare(summary, words, route, event)
            assertNotEquals("available", missing.getString("status"))
            assertFalse(missing.has("rmsDeltaDb"))
            assertFalse(missing.has("spectrumOverlap"))
        }
        assertEquals("no_event_acoustics",
            WakeReference.compare(summary, "Hey Notes", "PHONE", JSONObject()).getString("status"))
    }
}
