package com.praveen.ridernotes.voice

import com.praveen.ridernotes.voice.LockScreenVoiceCommandDetector.Result
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LockScreenVoiceCommandDetectorTest {
    @Test
    fun onlyConfiguredCommandMatchesAreConverted() {
        val commands = mapOf(
            "record" to VoiceCommand.Record,
            "stop" to VoiceCommand.Stop,
            "pause" to VoiceCommand.Pause,
            "play" to VoiceCommand.Play,
            "exit" to VoiceCommand.ExitHandsFree
        )
        for ((keyword, command) in commands) {
            assertEquals(Result.Command(command), resultForHandsFreeKeyword(keyword) { error("No rewind to verify") })
        }
        for (seconds in 10..60 step 10) {
            val result = resultForHandsFreeKeyword("rewind_$seconds") { verified ->
                assertEquals(seconds, verified)
                VoiceCommand.Rewind(seconds)
            }
            assertEquals(Result.Command(VoiceCommand.Rewind(seconds)), result)
        }
        assertNull(resultForHandsFreeKeyword("") { error("No rewind to verify") })
        assertNull(resultForHandsFreeKeyword("rewind_15") { error("No rewind to verify") })
        assertNull(resultForHandsFreeKeyword("recording_exit_command") { error("No rewind to verify") })
        assertNull(resultForHandsFreeKeyword("panda_notes_exit") { error("No rewind to verify") })
    }

    @Test
    fun rejectedAddressedCommandsOrUnconfirmedRewindsRequestFeedback() {
        assertEquals(Result.Unclear, resultForHandsFreeKeyword("reject") { error("No rewind to verify") })
        assertEquals(Result.Unclear, resultForHandsFreeKeyword("rewind_20") { null })
        assertEquals(Result.Unclear, resultForHandsFreeKeyword("rewind") { null })
        val bareRewind = resultForHandsFreeKeyword("rewind") { seconds ->
            assertNull(seconds)
            VoiceCommand.RequestRewindDuration
        }
        assertEquals(Result.Command(VoiceCommand.RequestRewindDuration), bareRewind)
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
        assertEquals(VoiceCommand.Rewind(20), confirmedHandsFreeRewind(20, "Chit-Chat Notes rewind twenty seconds"))
        assertNull(confirmedHandsFreeRewind(30, "Chit-Chat Notes rewind forty seconds"))
        assertNull(confirmedHandsFreeRewind(20, "Chit-Chat Notes rewind twenty five seconds"))
        assertNull(confirmedHandsFreeRewind(50, "Chit-Chat Notes rewind fifteen seconds"))
        assertNull(confirmedHandsFreeRewind(10, "Chit-Chat Notes rewind one hundred ten seconds"))
    }

    @Test
    fun bareRewindRequestsAnAmountOnlyWithoutCluesOfASpokenDuration() {
        assertEquals(VoiceCommand.RequestRewindDuration, confirmedHandsFreeRewind(null, "Chit-Chat Notes rewind"))
        assertEquals(VoiceCommand.RequestRewindDuration, confirmedHandsFreeRewind(null, "Chit-Chat Back!"))
        assertEquals(VoiceCommand.RequestRewindDuration, confirmedHandsFreeRewind(null, "Back"))
        assertEquals(VoiceCommand.RequestRewindDuration, confirmedHandsFreeRewind(null, "Chit-Chat Nodes back"))
        assertNull(confirmedHandsFreeRewind(null, "Chit-Chat Notes rewind twenty"))
        assertNull(confirmedHandsFreeRewind(null, "Chit-Chat Notes rewind seconds"))
        assertNull(confirmedHandsFreeRewind(null, "Chit-Chat Notes rewind 20"))
        assertNull(confirmedHandsFreeRewind(null, "Chit-Chat Back 10"))
        assertNull(confirmedHandsFreeRewind(null, "Chit-Chat Back 20"))
        assertNull(confirmedHandsFreeRewind(null, "Chit-Chat Back twenty five"))
        assertNull(confirmedHandsFreeRewind(null, "Chit-Chat Back seconds"))
        assertNull(confirmedHandsFreeRewind(null, "unrelated speech"))
        assertNull(confirmedHandsFreeRewind(null, "Please Chit-Chat Back"))
        assertNull(confirmedHandsFreeRewind(null, "Chit-Chat Back and continue"))
        assertNull(confirmedHandsFreeRewind(null, ""))
    }

    @Test
    fun backAcceptsOnlyTheExplicitSupportedAmountConfirmedInTheWholeUtterance() {
        for (seconds in 10..60 step 10) {
            assertEquals(VoiceCommand.Rewind(seconds), confirmedHandsFreeRewind(seconds, "Chit-Chat Back $seconds"))
            assertEquals(VoiceCommand.Rewind(seconds), confirmedHandsFreeRewind(seconds, "Chitchat Back $seconds"))
            assertEquals(VoiceCommand.Rewind(seconds), confirmedHandsFreeRewind(seconds, "Chit Chat Nuts Back $seconds seconds"))
            assertEquals(VoiceCommand.Rewind(seconds), confirmedHandsFreeRewind(seconds, "Back $seconds"))
            assertEquals(VoiceCommand.Rewind(seconds), confirmedHandsFreeRewind(seconds, "Chit-Chat Notes rewind $seconds"))
        }
        assertEquals(VoiceCommand.Rewind(20), confirmedHandsFreeRewind(20, "Chit Chat Back twenty"))
        listOf(
            "Chit-Chat Back", "Chit-Chat Back 30", "Chit-Chat Back 15", "Chit-Chat Back 0",
            "Chit-Chat Back 70", "Chit-Chat Back twenty five", "Chit-Chat Back one hundred twenty",
            "Chit-Chat Back 20 and then play", "Please Chit-Chat Back 20", "arbitrary text twenty"
        ).forEach { transcript -> assertNull(transcript, confirmedHandsFreeRewind(20, transcript)) }
        assertNull(confirmedHandsFreeRewind(15, "Chit-Chat Back fifteen"))
        assertNull(confirmedHandsFreeRewind(10, "Chit-Chat Back"))
    }

    @Test
    fun bagAndPackReuseRewindVerificationWithoutInventingNativeLabels() {
        for (verb in listOf("Bag", "Pack")) {
            for (prefix in listOf("", "ChitChat ", "TickTic ", "Panda ", "Ponda ", "Pound ", "Pan ", "Hey ",
                "Chit-Chat Notes ", "Tik-Tik Nodes ", "Panda Nuts ", "Hey Note ")) {
                val phrase = "$prefix$verb"
                assertEquals(phrase, VoiceCommand.RequestRewindDuration, confirmedHandsFreeRewind(null, "$phrase!"))
                assertEquals(phrase, VoiceCommand.Rewind(40), confirmedHandsFreeRewind(40, "$phrase forty seconds"))
                assertEquals(phrase, VoiceCommand.Rewind(30), confirmedHandsFreeRewind(30, "$phrase thirsty"))
                assertNull(phrase, confirmedHandsFreeRewind(null, "$phrase 40"))
                assertNull(phrase, confirmedHandsFreeRewind(40, phrase))
                assertNull(phrase, confirmedHandsFreeRewind(40, "$phrase thirty"))
                assertNull(phrase, confirmedHandsFreeRewind(40, "$phrase forty five"))
                assertNull(phrase, confirmedHandsFreeRewind(40, "$phrase 40 and play"))
            }
        }
        for (phrase in listOf("Panda baggage forty", "Panda baggy", "Panda package forty", "Panda packed",
            "Panda Bag forest road", "Please Panda Pack forty")) {
            assertNull(phrase, confirmedHandsFreeRewind(null, phrase))
            assertNull(phrase, confirmedHandsFreeRewind(40, phrase))
        }
        for (label in listOf("bag", "pack", "bag_40", "pack_40", "panda_bag", "panda_pack")) {
            assertNull(label, resultForHandsFreeKeyword(label) { error("No new command label may bypass rewind verification") })
        }
    }
}

