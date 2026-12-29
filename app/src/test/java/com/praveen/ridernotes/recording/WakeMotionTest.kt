package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeTrajectory
import com.praveen.ridernotes.voice.WakeTrajectoryDsp
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class WakeMotionTest {
    // Two pitched, time-varying harmonic bursts with a quiet boundary.
    // These are alignment fixtures, not a speech recognition benchmark.
    private fun sample(size: Int, gain: Double = .18, omitName: Boolean = false,
                       omitEnding: Boolean = false): FloatArray {
        var phase = .0
        return FloatArray(size) { i ->
            val position = i.toDouble() / size
            val first = position < .44
            val t = if (first) position / .44 else (position - .44) / .56
            val envelope = ((minOf(t, 1 - t) - .055) * 9).coerceIn(.0, 1.0) * (.8 + .2 * sin(t * PI * 3))
            val hz = if (first) 148 + 28 * t else 220 - 58 * t
            phase += 2 * PI * hz / 16_000
            if ((first && omitName) || (!first && omitEnding)) 0f else {
                (gain * envelope * (sin(phase) + .55 * sin(2 * phase) + .25 * sin(4 * phase))).toFloat()
            }
        }
    }

    private val reference = checkNotNull(WakeTrajectoryDsp.extract(sample(19_200)))
    private val takes = List(5) { reference }
    private val enrolled = mapOf(VoiceWakeAddress.HEY to takes)

    @Test fun shorterQuietPhraseIsLocalizedBeforeGainWithOriginalSamplesIntact() {
        val audio = FloatArray(3_200) + sample(12_800, .002) + FloatArray(3_200)
        val before = audio.copyOf()
        val log = JSONObject()
        val result = checkNotNull(WakeMotion.analyze(audio, enrolled, log))
        assertTrue(log.toString(), result.strong && result.prefixClear)
        assertTrue(abs(result.start - 3_200) <= 1_280)
        assertTrue(abs(result.end - 16_000) <= 1_280)
        assertTrue(abs(result.split - (3_200 + 12_800 * .44)) < 1_600)
        assertEquals(.8 / 1.2, log.getJSONObject("motion").getDouble("durationRatio"), .10)
        assertArrayEquals(before, audio, 0f)
    }

    @Test fun strongTimingCanRescueADroppedSpeechVoteButNeverSkipIdentity() {
        val audio = FloatArray(3200) + sample(12800, .002) + FloatArray(3200)
        val untouched = audio.copyOf()
        for (authorized in listOf(false, true)) {
            var voices = 0
            val models = object : ComparisonModels {
                override fun templates() = enrolled
                override fun speech(pcm: FloatArray) = ShadowSpeech(.01f, false)
                override fun keyword(pcm: FloatArray): WakeSpan {
                    val lead = pcm.size - audio.size
                    return WakeSpan(VoiceWakeAddress.HEY, 3200 + lead, 16000 + lead)
                }
                override fun speaker(address: VoiceWakeAddress, pcm: FloatArray): ShadowSpeaker {
                    voices++
                    return ShadowSpeaker(authorized, "Test")
                }
            }
            val result = WakeComparisonCore.trial(audio, models, false)
            assertTrue(result.json.toString(), result.json.optBoolean("motionRescue"))
            assertEquals(1, voices)
            assertEquals(authorized, result.confirmed)
            assertArrayEquals(untouched, audio, 0f)
        }
    }

    @Test fun matchingSuffixCannotReplaceMissingFirstWordAndViceVersa() {
        val suffix = checkNotNull(WakeMotion.analyze(sample(12_800, omitName = true), enrolled, JSONObject()))
        assertFalse(suffix.prefixClear)
        assertFalse(suffix.strong)
        val prefix = checkNotNull(WakeMotion.analyze(sample(12_800, omitEnding = true), enrolled, JSONObject()))
        assertFalse(prefix.strong)
    }

    @Test fun steadyToneCannotSupplyAWordBoundary() {
        val audio = FloatArray(19_200) { (.15 * sin(it * 2 * PI * 170 / 16_000)).toFloat() }
        assertFalse(WakeMotion.analyze(audio, enrolled, JSONObject())?.strong == true)
    }

    @Test fun matchingTakesForDifferentNamesAreAmbiguous() {
        val names = enrolled + (VoiceWakeAddress.RIDER to takes)
        val log = JSONObject()
        val result = checkNotNull(WakeMotion.analyze(sample(19_200), names, log))
        assertFalse(result.strong)
        assertFalse(result.prefixClear)
        assertEquals(2, log.getJSONObject("motion").getJSONArray("scores").length())
    }

    @Test fun pitchBaselineIsNotAnAbsolutePitchGate() {
        val shifted = WakeTrajectory(reference.frames.map { row ->
            row.mapIndexed { i, value -> if (i == 10 && value > 0) minOf(255, value + 18) else value }
        })
        val original = checkNotNull(WakeMotion.analyze(sample(19_200), enrolled, JSONObject()))
        val result = checkNotNull(WakeMotion.analyze(sample(19_200),
            mapOf(VoiceWakeAddress.HEY to List(5) { shifted }), JSONObject()))
        assertEquals(original.score, result.score, .001)
        assertTrue(result.strong)
    }

    @Test fun silentOrInvalidInputAndIncompleteReferenceDataCannotProposeAPhrase() {
        val log = JSONObject()
        assertNull(WakeMotion.analyze(FloatArray(23_680), enrolled, log))
        assertEquals("insufficient_signal", log.getJSONObject("motion").getString("status"))
        assertNull(WakeMotion.analyze(sample(12_800).apply { this[42] = Float.NaN }, enrolled, log))
        assertNull(WakeMotion.analyze(sample(12_800), emptyMap(), log))
        assertEquals("no_timing_templates", log.getJSONObject("motion").getString("status"))
        assertNull(WakeMotion.analyze(sample(12_800), mapOf(VoiceWakeAddress.HEY to
            listOf(WakeTrajectory(emptyList()))), log))
        assertNull(WakeMotion.analyze(sample(12_800), mapOf(VoiceWakeAddress.HEY to List(6) { reference }), log))
    }
}
