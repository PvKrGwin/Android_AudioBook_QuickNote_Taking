package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.WakeListeningPreferences
import com.praveen.ridernotes.voice.WakeWord
import kotlin.math.log10
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerWakeLevelTest {
    private val enabled = WakeListeningPreferences.Options(filterSpeakerWakeLevel = true)
    private val gate = SpeakerWakeLevel(-45)
    private val frame = 320 // 20 ms at 16 kHz

    private fun samples(frames: Int, amplitude: (Int) -> Int) = ShortArray(frames * frame) { i ->
        val level = amplitude(i / frame)
        (if (i % 2 == 0) level else -level).toShort()
    }

    private fun ShortArray.normalized() = FloatArray(size) { this[it] / 32768f }
    private fun speaker(level: Double?) = gate.accepts(level, phoneInput = true, speakerSelected = true)

    @Test fun existingSettingsLeaveTheSpeakerFilterOffUntilEnabled() {
        val defaults = WakeListeningPreferences.Options()
        assertFalse(defaults.filterSpeakerWakeLevel)
        assertEquals(-45, defaults.minimumSpeakerWakeDbfs)
        assertNull(SpeakerWakeLevel.create(defaults, bluetoothWake = false, routeSupported = true))
        assertNull(SpeakerWakeLevel.create(defaults.copy(minimumSpeakerWakeDbfs = -20),
            bluetoothWake = false, routeSupported = true))
    }

    @Test fun speakerThresholdIsIndependentOfKeywordSensitivityCommandLevelAndVolumeDip() {
        assertEquals(-60, WakeListeningPreferences.MIN_SPEAKER_WAKE_DBFS)
        assertEquals(-20, WakeListeningPreferences.MAX_SPEAKER_WAKE_DBFS)
        val settings = enabled.copy(minimumCommandDbfs = -52, lowerSpeakerForWake = false)
        for (sensitive in listOf(false, true)) {
            for (minimum in listOf(-60, -45, -20)) {
                val options = settings.copy(highSensitivity = sensitive, minimumSpeakerWakeDbfs = minimum)
                val filter = checkNotNull(SpeakerWakeLevel.create(options, false, true))
                assertEquals(-52, options.minimumCommandDbfs)
                assertEquals(if (sensitive) 0.15f else 0.25f, options.threshold, 0f)
                assertTrue(filter.accepts(minimum.toDouble(), true, true))
                assertFalse(filter.accepts(minimum - 0.001, true, true))
            }
        }
    }

    @Test fun bluetoothAndUnconfirmedOutputsBypassTheFilterEvenWhenThePhoneMicIsUsed() {
        // The pocket Bluetooth route never needs a meter.
        assertNull(SpeakerWakeLevel.create(enabled, bluetoothWake = true, routeSupported = true))
        assertNull(SpeakerWakeLevel.create(enabled, bluetoothWake = false, routeSupported = false))
        for (level in listOf(null, -89.0)) {
            assertTrue(gate.accepts(level, phoneInput = true, speakerSelected = false))
            assertTrue(gate.accepts(level, phoneInput = false, speakerSelected = false))
            assertTrue(gate.accepts(level, phoneInput = false, speakerSelected = true))
            assertFalse(speaker(level))
        }
    }

    @Test fun confirmedSpeakerRejectsInvalidOrInsufficientEvidence() {
        for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertFalse(speaker(invalid))
        }
        assertNull(gate.live.measureOriginal(samples(4) { 1_024 }.normalized()))
        assertFalse(speaker(gate.live.measureOriginal(FloatArray(10 * frame))))
    }

    @Test fun realPcmStraddlesMinus45DbfsRegardlessOfMicrophoneReadSizes() {
        // 184 and 185 PCM counts lie just below and above the configured threshold.
        for (level in listOf(184, 185)) {
            val pcm = samples(11) { level }
            val expected = 20 * log10(level / 32768.0)
            for (chunk in listOf(37, 319, 512, 640, pcm.size)) {
                val buffer = ShortArray(chunk) { Short.MAX_VALUE }
                for (offset in pcm.indices step chunk) {
                    val count = minOf(chunk, pcm.size - offset)
                    pcm.copyInto(buffer, 0, offset, offset + count)
                    gate.live.observe(buffer, count)
                }
                val measured = checkNotNull(gate.live.finish())
                assertEquals(expected, measured, 1e-8)
                assertEquals(level == 185, speaker(measured))
            }
            assertEquals(expected, checkNotNull(gate.live.measureOriginal(pcm.normalized())), 1e-8)
        }
    }

    @Test fun fiveStrongFramesMustFitInOneThreeHundredMillisecondInterval() {
        fun supported(last: Int): Boolean {
            val clip = samples(60) { index ->
                if (index in 20..23 || index == last) 512 else 64
            }
            return speaker(gate.live.measureOriginal(clip.normalized()))
        }
        assertTrue(supported(34))
        assertFalse(supported(35))
        assertFalse(supported(23))
        val clicks = samples(50) { 70 }
        for (i in 0 until 50 step 5) clicks[i * frame] = Short.MAX_VALUE
        assertFalse(speaker(gate.live.measureOriginal(clicks.normalized())))
    }

    @Test fun matchedWordTimesExcludeLouderSpeechBeforeAndAfterTheCandidate() {
        // These offsets refer to the final 40 frames of a longer stream.
        val timing = TimedWakeWords(listOf(
            WakeWord("hey", 10 * frame, 15 * frame),
            WakeWord("notes", 15 * frame, 20 * frame)
        ), 40 * frame)
        for (candidate in listOf(64, 512)) {
            val pcm = samples(260) { if (it in 230..239) candidate else 2_048 }
            gate.live.observe(pcm, pcm.size)
            val live = checkNotNull(gate.live.finish(timing))
            val clip = checkNotNull(gate.live.measureOriginal(pcm.normalized(), timing))
            assertEquals(20 * log10(candidate / 32768.0), live, 1e-8)
            assertEquals(live, clip, 1e-8)
            assertEquals(candidate == 512, speaker(live))
        }
    }

    @Test fun unrelatedSoundBetweenWakeWordsDoesNotRaiseTheirLevelOrShortenTheGap() {
        val timing = TimedWakeWords(listOf(
            WakeWord("hey", 0, 10 * frame),
            WakeWord("notes", 25 * frame, 35 * frame)
        ), 35 * frame)
        for (strong in listOf(10..24, 7..26, 25..29)) {
            val pcm = samples(35) { if (it in strong) 512 else 64 }
            // In the second case three loud frames precede the interruption and
            // two follow. Joining them would invent 100 ms of nearby evidence.
            gate.live.observe(pcm, pcm.size)
            assertEquals(strong.first == 25, speaker(gate.live.finish(timing)))
            assertEquals(strong.first == 25, speaker(gate.live.measureOriginal(pcm.normalized(), timing)))
        }
    }

    @Test fun shortTimedMatchesCannotUseLoudPaddingAndTouchingWordsShareAFrame() {
        val pcm = samples(20) { 512 }.normalized()
        val partial = TimedWakeWords(listOf(WakeWord("hey", 1, 6 * frame - 1)), pcm.size)
        assertNull(gate.live.measureOriginal(pcm, partial))
        val adjacent = TimedWakeWords(listOf(
            WakeWord("hey", 0, 2 * frame + 1), WakeWord("notes", 2 * frame + 1, 5 * frame)
        ), pcm.size)
        assertTrue(speaker(gate.live.measureOriginal(pcm, adjacent)))
    }

    @Test fun enhancedNativeMatchCannotBorrowAudioFromAnotherStreamOrLaterNarration() {
        for (level in listOf(64, 512)) {
            val pcm = samples(120) { if (it in 15..34) level else 2_048 }.normalized()
            val timed = TimedWakeWords(listOf(WakeWord("notes", 5 * frame, 15 * frame)), 20 * frame)
            for (timing in listOf(null, TimedWakeWords(emptyList(), 20 * frame), timed)) {
                val measured = gate.live.measureOriginal(pcm, timing, 15 * frame, 35 * frame)
                assertEquals(20 * log10(level / 32768.0), checkNotNull(measured), 1e-8)
                assertEquals(level == 512, speaker(measured))
            }
            assertNull(gate.live.measureOriginal(pcm, from = pcm.size, endExclusive = pcm.size))
        }
    }

    @Test fun missingOrExpiredTimestampsCannotBorrowOldLoudAudio() {
        val stale = TimedWakeWords(listOf(WakeWord("hey", 0, 10 * frame)), 260 * frame)
        for (timing in listOf(null, stale, TimedWakeWords(emptyList(), 10 * frame))) {
            // Only the last 75 frames are eligible when keyword timing is lost.
            val quietTail = samples(260) { if (it < 185) 3_000 else 64 }
            assertFalse(speaker(gate.live.measureOriginal(quietTail.normalized(), timing)))
            val fresh = samples(260) { if (it in 185..189) 512 else 64 }
            assertTrue(speaker(gate.live.measureOriginal(fresh.normalized(), timing)))
        }
    }

    @Test fun enhancedWakeUsesTheOriginalWinningChannelBeforeGainAndDisposal() {
        val loud = samples(50) { 2_000 }.normalized()
        val quiet = samples(50) { 64 }.normalized()
        val clip = WakeEnhancementWindow.Clip(loud, quiet, maxLag = 0, endpoint = true, preferOther = true)
        var measured: Double? = null
        assertTrue(WakeEnhancementPass.runWithSource(clip, { true }, filter = false) { decoded, _, original ->
            // Changing the decoder copy must not let a quiet phrase cross the minimum.
            for (i in decoded.indices) decoded[i] *= 8f
            assertTrue(speaker(gate.live.measureOriginal(decoded)))
            measured = gate.live.measureOriginal(original)
            true
        })
        assertEquals(20 * log10(64 / 32768.0), checkNotNull(measured), 1e-8)
        assertFalse(speaker(measured))
        assertTrue(loud.all { it == 0f } && quiet.all { it == 0f })
    }

    @Test fun resetsAndCompletedMatchesDiscardBothFullAndPartialFrames() {
        val loud = samples(10) { 512 }
        gate.live.observe(loud, 6 * frame - 1)
        gate.live.reset()
        gate.live.observe(loud, 5 * frame - 1)
        assertNull(gate.live.finish())
        gate.live.observe(loud, 1)
        assertNull(gate.live.finish())
        gate.live.observe(loud, loud.size)
        assertTrue(speaker(gate.live.finish()))
        assertNull(gate.live.finish())
        val quiet = samples(7) { 64 }
        gate.live.observe(quiet, quiet.size)
        assertFalse(speaker(gate.live.finish()))
        assertNull(gate.live.finish())
    }
}
