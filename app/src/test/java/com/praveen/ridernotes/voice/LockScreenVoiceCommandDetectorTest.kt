package com.praveen.ridernotes.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LockScreenVoiceCommandDetectorTest {
    @Test
    fun onlyConfiguredCommandMatchesAreConverted() {
        assertEquals(VoiceCommand.Record, commandForHandsFreeKeyword("record"))
        assertEquals(VoiceCommand.Stop, commandForHandsFreeKeyword("stop"))
        assertEquals(VoiceCommand.Pause, commandForHandsFreeKeyword("pause"))
        assertEquals(VoiceCommand.Play, commandForHandsFreeKeyword("play"))
        for (seconds in 10..60 step 10) {
            assertEquals(VoiceCommand.Rewind(seconds), commandForHandsFreeKeyword("rewind_$seconds"))
        }
        assertNull(commandForHandsFreeKeyword("rewind"))
        assertNull(commandForHandsFreeKeyword("rewind_15"))
        assertNull(commandForHandsFreeKeyword("reject"))
    }

    @Test
    fun recentSamplesPreserveOrderAcrossWrapAndDiscardOldAudio() {
        val history = RecentVoiceSamples(5)
        history.append(floatArrayOf(1f, 2f, 3f))
        history.append(floatArrayOf(4f, 5f, 6f, 7f))

        assertEquals(7L, history.sampleCount)
        assertArrayEquals(floatArrayOf(3f, 4f, 5f, 6f, 7f), history.since(0L), 0f)
        assertArrayEquals(floatArrayOf(6f, 7f), history.since(5L), 0f)

        history.clear()
        assertArrayEquals(floatArrayOf(), history.since(0L), 0f)
        history.append(floatArrayOf(8f, 9f, 10f, 11f, 12f, 13f))
        assertArrayEquals(floatArrayOf(9f, 10f, 11f, 12f, 13f), history.since(0L), 0f)
    }

    @Test
    fun unsupportedAndMismatchedDurationsDoNotSeek() {
        assertEquals(VoiceCommand.Rewind(20), confirmedHandsFreeRewind(20, "Rider Notes rewind twenty seconds"))
        assertNull(confirmedHandsFreeRewind(30, "Rider Notes rewind forty seconds"))
        assertNull(confirmedHandsFreeRewind(20, "Rider Notes rewind twenty five seconds"))
        assertNull(confirmedHandsFreeRewind(50, "Rider Notes rewind fifteen seconds"))
        assertNull(confirmedHandsFreeRewind(10, "Rider Notes rewind one hundred ten seconds"))
    }

    @Test
    fun bareRewindDefaultsOnlyWithoutCluesOfASpokenDuration() {
        assertEquals(VoiceCommand.Rewind(10), confirmedHandsFreeRewind(null, "Rider Notes rewind"))
        assertNull(confirmedHandsFreeRewind(null, "Rider Notes rewind twenty"))
        assertNull(confirmedHandsFreeRewind(null, "Rider Notes rewind seconds"))
        assertNull(confirmedHandsFreeRewind(null, "Rider Notes rewind 20"))
        assertNull(confirmedHandsFreeRewind(null, ""))
    }
}
