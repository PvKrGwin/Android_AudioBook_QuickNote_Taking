package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VOICE_SIGNATURE_SAMPLES
import com.praveen.ridernotes.voice.VoiceSignatureProfile
import com.praveen.ridernotes.voice.VoiceSignatureRoute
import org.junit.Assert.*
import org.junit.Test

class PhoneVoiceComparisonTest {
    private val probe = floatArrayOf(1f, 0f)
    private val other = floatArrayOf(0f, 1f)
    private fun samples(vector: FloatArray) = List(VOICE_SIGNATURE_SAMPLES) { vector.copyOf() }
    private fun comparison(vararg saved: Pair<String, List<FloatArray>>) =
        PhoneVoiceComparison.load { VoiceSignatureProfile(saved = mapOf(*saved)) }

    @Test fun onlyCompleteSavedPhonePhrasesContribute() {
        val reads = mutableListOf<VoiceSignatureRoute>()
        val comparison = PhoneVoiceComparison.load { route ->
            reads.add(route)
            VoiceSignatureProfile(
                saved = mapOf("hey notes" to samples(probe), "play" to samples(other).dropLast(1)),
                draft = mapOf("hey notes" to samples(other)))
        }
        assertEquals(listOf(VoiceSignatureRoute.PHONE), reads)
        assertNull(comparison.unavailable)
        assertEquals(1.0, comparison.score(probe)!!, 1e-6)
    }

    @Test fun normalizesEachRecordingBeforeAveragingAndLeavesInputsIntactOnClose() {
        val saved = listOf(floatArrayOf(3f, 4f), floatArrayOf(30f, -40f),
            floatArrayOf(3f, 4f), floatArrayOf(3f, -4f), floatArrayOf(2f, 0f))
        val original = saved.map { it.copyOf() }
        val comparison = comparison("hey notes" to saved)
        assertEquals(1.0, comparison.score(probe)!!, 1e-6)
        comparison.close()
        assertNull(comparison.score(probe))
        assertEquals("Unavailable", comparison.describe(probe, 8000))
        saved.forEachIndexed { index, vector -> assertArrayEquals(original[index], vector, 0f) }
        assertArrayEquals(floatArrayOf(1f, 0f), probe, 0f)
    }

    @Test fun oneMatchingOutlierCannotOverrideTheMedianAcrossPhrases() {
        val comparison = comparison("hey notes" to samples(probe), "play" to samples(other),
            "rider notes" to samples(floatArrayOf(-3f, 4f)))
        assertEquals(0.0, comparison.score(probe)!!, 1e-6)
    }

    @Test fun unreadableDraftOnlyIncompleteOrIncompatibleProfilesGiveNoScore() {
        val comparisons = listOf(
            PhoneVoiceComparison.load { error("Storage unavailable") },
            PhoneVoiceComparison.load { VoiceSignatureProfile(draft = mapOf("play" to samples(probe))) },
            comparison("play" to samples(probe).dropLast(1)),
            comparison("play" to samples(FloatArray(2))),
            comparison("play" to samples(probe).dropLast(1) + floatArrayOf(1f)),
            comparison("play" to samples(probe), "hey notes" to samples(floatArrayOf(1f))))
        for (comparison in comparisons) {
            assertNotNull(comparison.unavailable)
            assertNull(comparison.score(probe))
            assertEquals(comparison.unavailable, comparison.describe(probe, 8000))
        }
    }

    @Test fun invalidWordVectorsAreNeverReportedAsWeakMatches() {
        val comparison = comparison("hey notes" to samples(probe))
        for (vector in listOf(null, FloatArray(2), floatArrayOf(Float.NaN, 1f), floatArrayOf(1f))) {
            assertNull(comparison.score(vector))
            assertTrue(comparison.describe(vector, 8000).startsWith("Unclear"))
        }
    }

    @Test fun shortWordsNeedMoreEvidenceForAWeakMatch() {
        val comparison = comparison("hey notes" to samples(probe))
        assertEquals("Too short", comparison.describe(probe, 4799))
        assertEquals("Strong match (1.00)", comparison.describe(probe, 4800))
        assertEquals("Unclear (0.60)", comparison.describe(floatArrayOf(3f, 4f), 8000))
        assertEquals("Unclear (0.00)", comparison.describe(other, 6399))
        assertEquals("Weak match (0.00)", comparison.describe(other, 6400))
    }
}
