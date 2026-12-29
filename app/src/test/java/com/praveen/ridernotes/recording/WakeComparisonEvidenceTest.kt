package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.TimedWakeWords
import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeWord
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class WakeComparisonEvidenceTest {
    private val hey = WakeSpan(VoiceWakeAddress.HEY, 1600, 9600)
    private fun words(vararg names: String): TimedWakeWords {
        val width = 12000 / names.size
        return TimedWakeWords(names.mapIndexed { i, text ->
            WakeWord(text, i * width, (i + 1) * width)
        }, 12000)
    }

    @Test fun suffixCannotSupplyTheNameOrHideAnIntruder() {
        assertNull(WakeOpening.validate(hey, null))
        assertNull(WakeOpening.validate(hey, words("Notes")))
        assertNull(WakeOpening.validate(hey, words("NOT")))
        assertNull(WakeOpening.validate(hey, words("Panda", "Notes")))
        assertNull(WakeOpening.validate(hey, words("hey", "no", "notes")))
        assertNull(WakeOpening.validate(hey, words("hey", "other")))
        assertNull(WakeOpening.validate(hey, words("hey", "notes").copy(samples = 5000)))
        val valid = requireNotNull(WakeOpening.validate(hey, words("HEY", "NOTES")))
        assertEquals(6000, valid.split)
        assertEquals(7280, valid.shifted(1280).split)
        assertTrue(valid.exactSuffix)
        assertFalse(requireNotNull(WakeOpening.validate(hey, words("HEY", "NUTS"))).exactSuffix)
    }

    @Test fun freeTextCanOnlyCorroborateTheCorrectOpening() {
        assertTrue(WakeOpening.corroborates(VoiceWakeAddress.HEY, "HEY NO"))
        assertTrue(WakeOpening.corroborates(VoiceWakeAddress.RIDER, "Right at notes."))
        for (text in listOf("NOT", "NUTS", "NOTES", "I HEARD HEY", "HEY NOT NOW", "HEY THERE NOTES", "HEYDAY")) {
            assertFalse(WakeOpening.corroborates(VoiceWakeAddress.HEY, text))
        }
    }

    @Test fun multiwordNamesAndNativeTokenTimingMustAgree() {
        val tik = hey.copy(name = VoiceWakeAddress.TIK_TIK)
        assertNotNull(WakeOpening.validate(tik, words("Tik", "Tick", "Notes")))
        assertNull(WakeOpening.validate(tik, words("Tick", "Notes")))
        val tokens = arrayOf("▁HE", "Y", "▁", "N", "U", "T", "S")
        val times = floatArrayOf(.1f, .16f, .33f, .39f, .44f, .5f, .6f)
        val decoded = TimedWakeWords.read(tokens, times, 12000L)
        val hit = requireNotNull(WakeSpan.read("hey_wake", times, 12000L))
        assertFalse(requireNotNull(WakeOpening.validate(hit, decoded)).exactSuffix)
        assertNull(WakeOpening.validate(hit, decoded.copy(words = decoded.words.reversed())))
    }

    @Test fun meanUsesActivePowerAndIsInsensitiveToTrailingSilence() {
        val x = FloatArray(6400) { i ->
            val v = when (i / 320) {
                in 4..8 -> .006f
                in 9..13 -> .003f
                else -> 0f
            }
            if (i % 2 == 0) v else -v
        }
        val p = WakeActiveLevel.plan(x)
        assertEquals(10, p.active)
        val mean = 10 * log10((.006 * .006 + .003 * .003) / 2)
        assertEquals(mean, p.mean!!, .0001)
        assertEquals(-36 - mean, p.gain, .0001)
        assertEquals(p.gain, WakeActiveLevel.plan(x + FloatArray(3200)).gain, .0001)
        assertEquals(0.0, WakeActiveLevel.plan(x, 0, 640).gain, .0)
        assertEquals("already_loud", WakeActiveLevel.plan(FloatArray(x.size) { x[it] * 8 }).reason)
        assertEquals("low_contrast", WakeActiveLevel.plan(FloatArray(6400) { x[1280 + it % 2] }).reason)
    }
}
