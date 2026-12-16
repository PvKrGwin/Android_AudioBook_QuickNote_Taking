package com.praveen.ridernotes.recording

import java.util.Random
import org.junit.Assert.*
import org.junit.Test

class WakeEnhancementTest {
    private val speech = RecordingSpeechActivity.SPEECH
    private val quiet = RecordingSpeechActivity.NO_SPEECH

    @Test fun fullSpeechRetryRequiresOnlyOneWakeAndACompleteEndpoint() {
        assertEquals("hey_wake", retryWakeAddress(true, setOf("hey_wake"))?.wakeKeyword)
        assertNull(retryWakeAddress(false, setOf("hey_wake")))
        assertNull(retryWakeAddress(true, setOf("hey_wake", "panda_wake")))
        assertNull(retryWakeAddress(true, setOf("hey_back")))
        assertNull(retryWakeAddress(true, setOf("hey_wake", "hey_back")))
        assertNull(retryWakeAddress(true, emptySet()))
    }

    @Test fun bothChannelsHaveIdenticalPreRollAndEndpointsAfterRingWrap() {
        val window = WakeEnhancementWindow()
        val clips = mutableListOf<WakeEnhancementWindow.Clip>()
        for (i in 0..99) {
            val left = ShortArray(640) { i.toShort() }
            val right = ShortArray(640) { (-i).toShort() }
            window.accept(left, right, 640, 8, if (i in 70..79) speech else quiet, i * 40L)?.let(clips::add)
        }
        val result = clips.single()
        assertTrue(result.endpoint)
        assertEquals(8, result.maxLag)
        assertEquals(20 * 640, result.primary.size)
        for (i in result.primary.indices) {
            val value = (65 + i / 640) / 32768f
            assertEquals(value, result.primary[i], 0f)
            assertEquals(-value, result.other!![i], 0f)
        }
        result.clear()
        assertTrue(result.primary.all { it == 0f } && result.other!!.all { it == 0f })
    }

    @Test fun continuousSpeechUsesOverlappingBoundedKeywordWindowsOnly() {
        val window = WakeEnhancementWindow()
        val pcm = ShortArray(640) { 100 }
        val seen = mutableListOf<Int>()
        for (i in 0..180) {
            val clip = window.accept(pcm, null, 640, 0, speech, 40L * i) ?: continue
            assertFalse(clip.endpoint)
            assertNull(clip.other)
            assertEquals(48_000, clip.primary.size)
            seen.add(i)
        }
        assertEquals(listOf(74, 124, 174), seen)
    }

    @Test fun secondMicCanTriggerAndSpeechAfterRollingScanGetsOneFinalKeywordCheck() {
        val window = WakeEnhancementWindow()
        val pcm = ShortArray(640) { 120 }
        val clips = mutableListOf<WakeEnhancementWindow.Clip>()
        assertEquals(speech, WakeEnhancementWindow.merge(RecordingSpeechActivity.UNAVAILABLE, speech))
        assertEquals(quiet, WakeEnhancementWindow.merge(quiet, null))
        for (i in 0..110) {
            window.accept(pcm, pcm, 640, 5, quiet, i * 40L, if (i < 95) speech else quiet)?.let(clips::add)
        }
        assertEquals(2, clips.size)
        assertTrue(clips.none { it.endpoint })
        assertTrue(clips.all { it.preferOther })
    }

    @Test fun noSpeechOrDiscontinuousCaptureCannotJoinDifferentMics() {
        val window = WakeEnhancementWindow()
        val pcm = ShortArray(640) { 10 }
        repeat(90) {
            assertNull(window.accept(pcm, pcm, 640, 5, RecordingSpeechActivity.POSSIBLE_SPEECH, 40L * it))
        }
        assertNull(window.accept(pcm, pcm, 640, 5, RecordingSpeechActivity.UNAVAILABLE, 3700))
        window.reset()
        assertNull(window.accept(pcm, pcm, 640, 5, speech, 3800))
        repeat(10) { assertNull(window.accept(pcm, null, 640, 0, quiet, 4000 + it * 40L)) }
        assertNull(window.accept(pcm, null, 640, 0, speech, 5000))
        assertNull(window.accept(pcm, null, 640, 0, RecordingSpeechActivity.UNAVAILABLE, 5040))
        repeat(10) { assertNull(window.accept(pcm, null, 640, 0, quiet, 5100 + it * 40L)) }
    }

    @Test fun checksSecondDirectionAfterRejectionAndErasesBothInputs() {
        val random = Random(5)
        val a = FloatArray(16_000) { (random.nextFloat() - .5f) * .4f }
        val b = FloatArray(a.size) { (random.nextFloat() - .5f) * .4f }
        val left = FloatArray(a.size) { a[it] + b[it] }
        val right = FloatArray(a.size) { (a.getOrNull(it - 4) ?: 0f) + (b.getOrNull(it + 3) ?: 0f) }
        val attempts = mutableListOf<FloatArray>()
        val accepted = WakeEnhancementPass.run(WakeEnhancementWindow.Clip(left, right, 6, true), { true }) { audio, lag ->
            assertNotNull(lag)
            assertTrue(audio.any { it != 0f })
            attempts.add(audio)
            attempts.size == 2
        }
        assertTrue(accepted)
        assertEquals(2, attempts.size)
        assertTrue((attempts + listOf(left, right)).all { pcm -> pcm.all { it == 0f } })
    }

    @Test fun duplicateInputGetsOnlyOneMonoTrialAndStaleClipNeverReachesRecognizer() {
        for (current in listOf(true, false)) {
            val left = FloatArray(8_000) { if (it % 2 == 0) .1f else -.1f }
            val clip = WakeEnhancementWindow.Clip(left, left.copyOf(), 6, true)
            var attempts = 0
            assertFalse(WakeEnhancementPass.run(clip, { current }) { _, lag ->
                attempts++
                assertNull(lag)
                false
            })
            assertEquals(if (current) 1 else 0, attempts)
            assertTrue(left.all { it == 0f })
        }
    }
}
