package com.praveen.ridernotes.recording

import com.praveen.ridernotes.recording.RecordingStopCommandGate.Event
import com.praveen.ridernotes.recording.RecordingStopCommandGate.Keyword
import com.praveen.ridernotes.recording.RecordingStopCommandGate.Phase
import com.praveen.ridernotes.voice.VoiceCommand
import org.junit.Assert.*
import org.junit.Test

class RecordingStopCommandGateTest {
    @Test fun ordinaryDictationCannotStopWithoutWake() {
        val gate = RecordingStopCommandGate()
        assertNull(gate.match(Keyword.BARE_STOP, "STOP", 100L))
        assertNull(gate.match(Keyword.BARE_STOP, "END", 200L))
        assertEquals(Phase.WAITING_WAKE, gate.phase)
        assertEquals(Event.Stop("PANDA NOTES END"),
            gate.match(Keyword.ADDRESSED_STOP, "PANDA NOTES END", 300L))
    }

    @Test fun ordinaryExitDictationNeedsAWakeButAnAddressedExitKeepsItsIntent() {
        val gate = RecordingStopCommandGate()
        assertNull(gate.match(Keyword.BARE_EXIT, "EXIT", 100L))
        assertNull(gate.acceptCommand(VoiceCommand.ExitHandsFree, "exit", 0L, 200L))
        assertEquals(Phase.WAITING_WAKE, gate.phase)
        assertEquals(Event.Stop("PANDA NOTES EXIT", VoiceCommand.ExitHandsFree),
            gate.match(Keyword.ADDRESSED_EXIT, "PANDA NOTES EXIT", 300L))
        assertEquals(Phase.STOPPED, gate.phase)
        assertNull(gate.match(Keyword.ADDRESSED_EXIT, "PANDA NOTES EXIT", 301L))
    }

    @Test fun inlineBareExitCanFinishAnAcceptedWakeBeforeItsCue() {
        val gate = RecordingStopCommandGate()
        val wake = gate.match(Keyword.WAKE, "HEY NOTES", 100L) as Event.WakeDetected
        assertEquals(Event.Stop("EXIT", VoiceCommand.ExitHandsFree),
            gate.match(Keyword.BARE_EXIT, "EXIT", 300L))
        assertNull(gate.afterAudio(false, 8_000, 600L))
        assertFalse(gate.finishCue(wake.generation, 900L, 0L))
    }

    @Test fun exitRespectsCueTailAndExactCommandGeneration() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "PANDA NOTES", 100L)
        val cue = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        for (keyword in listOf(Keyword.BARE_EXIT, Keyword.ADDRESSED_EXIT)) {
            assertNull(gate.match(keyword, "EXIT", 700L))
        }
        assertNull(gate.acceptCommand(VoiceCommand.ExitHandsFree, "exit", cue.generation, 700L))
        assertTrue(gate.finishCue(cue.generation, 900L, 80L))
        assertNull(gate.match(Keyword.ADDRESSED_EXIT, "PANDA NOTES EXIT", 979L))
        assertNull(gate.acceptCommand(VoiceCommand.ExitHandsFree, "exit", cue.generation, 979L))
        assertNull(gate.acceptCommand(VoiceCommand.ExitHandsFree, "exit", cue.generation - 1L, 1_000L))
        assertEquals(Event.Stop("exit", VoiceCommand.ExitHandsFree, "Local command decoder"),
            gate.acceptCommand(VoiceCommand.ExitHandsFree, "exit", cue.generation, 1_000L))
        assertNull(gate.acceptCommand(VoiceCommand.ExitHandsFree, "exit", cue.generation, 1_001L))
        assertNull(gate.expire(20_000L))
    }

    @Test fun failedWakeCueNeverArmsBareCommandsAndRecordingCanWakeAgain() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "HEY NOTES", 100L)
        val cue = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        assertNull(gate.bareCommandGeneration(3_000L))
        assertTrue(gate.rejectWakeCue(cue.generation, 3_000L))
        assertEquals(Phase.WAITING_WAKE, gate.phase)
        assertFalse(gate.finishCue(cue.generation, 3_001L, 0L))
        assertNull(gate.match(Keyword.BARE_STOP, "STOP", 3_400L))
        assertTrue(gate.match(Keyword.WAKE, "HEY NOTES", 3_400L) is Event.WakeDetected)
        assertFalse(gate.rejectWakeCue(cue.generation, 3_500L))
    }

    @Test fun inlineStopWinsBeforeQueuedWakeCue() {
        val gate = RecordingStopCommandGate()
        assertTrue(gate.match(Keyword.WAKE, "PANDA NOTES", 100L) is Event.WakeDetected)
        assertNull(gate.afterAudio(speech = false, count = 7_360, nowMs = 560L))
        assertNull(gate.match(Keyword.WAKE, "PANDA NOTES", 570L))
        assertEquals(Event.Stop("STOP"), gate.match(Keyword.BARE_STOP, "STOP", 590L))
        assertNull(gate.afterAudio(speech = false, count = 640, nowMs = 600L))
        assertFalse(gate.isCurrentCue(gate.generation))
    }

    @Test fun cueAndAcousticTailCannotTriggerStop() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "HEY NOTES", 100L)
        val cue = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        assertTrue(gate.suppressesCueAudio(700L))
        assertNull(gate.bareCommandGeneration(700L))
        assertNull(gate.match(Keyword.BARE_STOP, "END", 700L))
        assertNull(gate.match(Keyword.ADDRESSED_STOP, "HEY NOTES END", 700L))
        assertTrue(gate.finishCue(cue.generation, nowMs = 900L, tailMs = 80L))
        assertNull(gate.bareCommandGeneration(979L))
        assertEquals(cue.generation, gate.bareCommandGeneration(980L))
        assertNull(gate.match(Keyword.BARE_STOP, "STOP", 979L))
        assertEquals(Event.Stop("END"), gate.match(Keyword.BARE_STOP, "END", 980L))
    }

    @Test fun postWakeCommandExpiresOnceFourSecondsAfterTheCueAndTail() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "TIK TIK NOTES", 100L)
        val cue = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        assertTrue(gate.finishCue(cue.generation, 900L, 80L))
        assertEquals(cue.generation, gate.bareCommandGeneration(4_979L))
        assertNull(gate.expire(4_979L))
        assertNull(gate.acceptCommand(VoiceCommand.Stop, "stop", cue.generation, 4_980L))
        assertNull(gate.match(Keyword.BARE_STOP, "STOP", 4_980L))
        val expired = gate.expire(4_980L) as Event.Expired
        assertTrue(expired.announceSuspended)
        assertEquals(Phase.SUSPENSION_CUE, gate.phase)
        assertNull(gate.expire(4_980L))
        assertNull(gate.expire(5_000L))
        assertFalse(gate.finishCue(cue.generation, 5_000L, 0L))
        assertNull(gate.bareCommandGeneration(5_000L))
        assertNull(gate.match(Keyword.BARE_STOP, "END", 5_000L))
        assertTrue(gate.finishSuspensionCue(expired.generation, 5_580L, 80L))
        assertEquals(Phase.WAITING_WAKE, gate.phase)
        assertTrue(gate.suppressesCueAudio(5_659L))
        assertFalse(gate.acceptsAudio(5_659L))
        assertTrue(gate.acceptsAudio(5_660L))
        assertNull(gate.expire(15_980L))
    }

    @Test fun commandAtLastMillisecondAfterDelayedWakeCueCancelsExpiry() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "HEY NOTES", 100L)
        val cue = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        assertNull(gate.expire(5_000L))
        assertTrue(gate.finishCue(cue.generation, 6_000L, 0L))
        assertEquals(Event.Stop("stop", VoiceCommand.Stop, "Local command decoder"),
            gate.acceptCommand(VoiceCommand.Stop, "stop", cue.generation, 9_999L))
        assertNull(gate.expire(10_000L))
        assertEquals(Phase.STOPPED, gate.phase)
    }

    @Test fun continuousSpeechCannotLeaveWakePendingForever() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "PONDA NUTS", 100L)
        assertNull(gate.match(Keyword.WAKE, "PONDA NUTS", 1_000L))
        assertNull(gate.match(Keyword.WAKE, "PONDA NUTS", 2_099L))
        assertNull(gate.afterAudio(true, 640, 2_099L))
        val cue = gate.afterAudio(true, 640, 2_100L) as Event.CueRequested
        assertNull(gate.expire(17_099L))
        assertFalse((gate.expire(17_100L) as Event.Expired).announceSuspended)
        assertEquals(Phase.WAITING_WAKE, gate.phase)
        assertFalse(gate.finishCue(cue.generation, 17_101L, 0L))
    }

    @Test fun duplicateWakeCannotRenewTheWindowButANewInteractionStillWorks() {
        val gate = RecordingStopCommandGate()
        val wake = gate.match(Keyword.WAKE, "POUND NOTES", 100L) as Event.WakeDetected
        assertNull(gate.match(Keyword.WAKE, "HEY NOTES", 200L))
        assertEquals(wake.generation, gate.generation)
        assertEquals(Phase.WAITING_CUE, gate.phase)
        val first = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        assertEquals(wake.generation, first.generation)
        assertEquals("POUND NOTES", first.words)
        assertTrue(gate.finishCue(first.generation, 900L, 80L))
        for (now in listOf(1_000L, 3_000L, 4_979L)) {
            assertNull(gate.match(Keyword.WAKE, "HEY NOTES", now))
            assertEquals(first.generation, gate.generation)
            assertEquals(Phase.COMMAND_WINDOW, gate.phase)
            assertNull(gate.afterAudio(false, 8_000, now))
        }
        assertNull(gate.expire(4_979L))
        val expired = gate.expire(4_980L) as Event.Expired
        assertTrue(expired.announceSuspended)
        assertTrue(gate.finishSuspensionCue(expired.generation, 5_580L, 80L))
        val next = gate.match(Keyword.WAKE, "HEY NOTES", 5_660L) as Event.WakeDetected
        assertTrue(next.generation > first.generation)
        assertFalse(gate.finishCue(first.generation, 5_660L, 0L))
        val second = gate.afterAudio(false, 8_000, 6_160L) as Event.CueRequested
        gate.close()
        assertFalse(gate.finishCue(second.generation, 6_260L, 0L))
        assertNull(gate.match(Keyword.ADDRESSED_STOP, "HEY NOTES STOP", 6_260L))
        assertFalse(gate.acceptsAudio(6_260L))
    }

    @Test fun ignoredDuplicateWakeStillAllowsAnAddressedStopInTheArmedWindow() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "PANDA NOTES", 100L)
        val cue = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        assertTrue(gate.finishCue(cue.generation, 900L, 80L))
        assertNull(gate.match(Keyword.WAKE, "PANDA NOTES", 1_000L))
        assertEquals(Event.Stop("PANDA NOTES STOP"),
            gate.match(Keyword.ADDRESSED_STOP, "PANDA NOTES STOP", 1_100L))
        assertEquals(Phase.STOPPED, gate.phase)
    }

    @Test fun completeMediaCommandEndsOnlyItsOwnOpenWindowOnce() {
        val gate = RecordingStopCommandGate()
        assertNull(gate.acceptCommand(VoiceCommand.Play, "play", 0L, 50L))
        gate.match(Keyword.WAKE, "PAN NOTES", 100L)
        val cue = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        assertNull(gate.acceptCommand(VoiceCommand.Play, "play", cue.generation, 700L))
        assertTrue(gate.finishCue(cue.generation, 900L, 80L))
        assertNull(gate.acceptCommand(VoiceCommand.Play, "play", cue.generation, 979L))
        assertNull(gate.match(Keyword.WAKE, "PAN NOTES", 1_000L))
        assertNull(gate.acceptCommand(VoiceCommand.Rewind(20), "back twenty", cue.generation - 1L, 1_100L))
        val accepted = gate.acceptCommand(VoiceCommand.Rewind(20), "back twenty", cue.generation, 1_100L)
        assertEquals(Event.Stop("back twenty", VoiceCommand.Rewind(20), "Local command decoder"), accepted)
        assertEquals(Phase.STOPPED, gate.phase)
        assertNull(gate.acceptCommand(VoiceCommand.Play, "play", cue.generation, 1_200L))
        assertNull(gate.match(Keyword.BARE_STOP, "STOP", 1_200L))
        assertNull(gate.expire(20_000L))
    }

    @Test fun volumeCommandsNeedTheCurrentWakeWindowAndCannotReuseAnExpiredOne() {
        for ((words, command) in mapOf("volume up" to VoiceCommand.VolumeUp,
            "sound down" to VoiceCommand.VolumeDown)) {
            val gate = RecordingStopCommandGate()
            assertNull(gate.acceptCommand(command, words, 0L, 50L))
            gate.match(Keyword.WAKE, "PANDA NOTES", 100L)
            val first = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
            assertNull(gate.acceptCommand(command, words, first.generation, 700L))
            assertTrue(gate.finishCue(first.generation, 900L, 80L))
            assertNull(gate.acceptCommand(command, words, first.generation, 979L))
            assertNull(gate.acceptCommand(command, words, first.generation - 1L, 1_000L))
            assertNull(gate.acceptCommand(command, words, first.generation, 15_980L))
            val expired = gate.expire(15_980L) as Event.Expired
            assertTrue(gate.finishSuspensionCue(expired.generation, 16_000L, 80L))
            gate.match(Keyword.WAKE, "TIK TIK NOTES", 16_100L)
            val current = gate.afterAudio(false, 8_000, 16_600L) as Event.CueRequested
            assertTrue(gate.finishCue(current.generation, 16_900L, 80L))
            assertNull(gate.acceptCommand(command, words, first.generation, 17_000L))
            assertEquals(Event.Stop(words, command, "Local command decoder"),
                gate.acceptCommand(command, words, current.generation, 17_000L))
            assertEquals(Phase.STOPPED, gate.phase)
            assertNull(gate.acceptCommand(command, words, current.generation, 17_001L))
            assertNull(gate.expire(40_000L))
        }
    }

    @Test fun recordNeverEndsNoteAndExpiredDecodeCannotGainNewWakeAuthority() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "PANDA NOTES", 100L)
        val first = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        gate.finishCue(first.generation, 900L, 80L)
        assertNull(gate.acceptCommand(VoiceCommand.Record, "record", first.generation, 1_000L))
        assertNull(gate.acceptCommand(VoiceCommand.RecordStandalone, "record a standalone note", first.generation, 1_100L))
        assertEquals(Phase.COMMAND_WINDOW, gate.phase)
        assertNull(gate.acceptCommand(VoiceCommand.Pause, "pause", first.generation, 15_980L))
        val expired = gate.expire(15_980L) as Event.Expired
        assertTrue(gate.finishSuspensionCue(expired.generation, 15_980L, 0L))
        gate.match(Keyword.WAKE, "TIK TIK NOTES", 16_000L)
        val next = gate.afterAudio(false, 8_000, 16_500L) as Event.CueRequested
        gate.finishCue(next.generation, 16_800L, 80L)
        assertNull(gate.acceptCommand(VoiceCommand.Play, "play", first.generation, 17_000L))
        gate.close()
        assertNull(gate.acceptCommand(VoiceCommand.Pause, "pause", next.generation, 17_100L))
    }

    @Test fun suspensionToneAndTailCannotWakeOrFinishTheRecording() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "PAN NOTES", 100L)
        val wake = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        gate.finishCue(wake.generation, 900L, 80L)
        val timeout = gate.expire(15_980L) as Event.Expired
        assertTrue(gate.isCurrentSuspensionCue(timeout.generation))
        assertTrue(gate.suppressesCueAudio(16_000L))
        assertNull(gate.match(Keyword.WAKE, "PANDA NOTES", 16_000L))
        assertNull(gate.match(Keyword.ADDRESSED_STOP, "PANDA NOTES STOP", 16_000L))
        assertNull(gate.acceptCommand(VoiceCommand.Play, "play", wake.generation, 16_000L))
        assertFalse(gate.finishSuspensionCue(wake.generation, 16_500L, 80L))
        assertTrue(gate.finishSuspensionCue(timeout.generation, 16_500L, 80L))
        assertFalse(gate.finishSuspensionCue(timeout.generation, 16_501L, 0L))
        assertNull(gate.match(Keyword.WAKE, "PANDA NOTES", 16_579L))
        assertTrue(gate.match(Keyword.WAKE, "PANDA NOTES", 16_580L) is Event.WakeDetected)
        assertFalse(gate.isCurrentSuspensionCue(timeout.generation))
    }

    @Test fun missingSuspensionCompletionReturnsToWakeOnceWithoutAnotherAnnouncement() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "HEY NOTES", 100L)
        val wake = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        gate.finishCue(wake.generation, 900L, 80L)
        val timeout = gate.expire(15_980L) as Event.Expired
        assertNull(gate.expire(20_979L))
        val watchdog = gate.expire(20_980L) as Event.Expired
        assertFalse(watchdog.announceSuspended)
        assertFalse(gate.finishSuspensionCue(timeout.generation, 21_000L, 0L))
        assertTrue(gate.suppressesCueAudio(21_329L))
        assertTrue(gate.acceptsAudio(21_330L))
        assertNull(gate.expire(30_000L))
    }

    @Test fun manualCloseCancelsPendingTimeoutOrSuspensionCue() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "HEY NOTES", 100L)
        val wake = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        gate.finishCue(wake.generation, 900L, 80L)
        gate.close()
        assertNull(gate.expire(15_980L))
        assertFalse(gate.finishSuspensionCue(gate.generation, 16_000L, 0L))
    }

    @Test fun backKeepsRecordingOpenThroughAmountCueAndFreshWindow() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "PANDA NOTES", 100L)
        val wake = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        gate.finishCue(wake.generation, 900L, 80L)
        val amount = gate.acceptCommand(VoiceCommand.RequestRewindDuration, "back",
            wake.generation, 1_100L) as Event.RewindAmountRequested
        assertTrue(gate.awaitingRewindDuration)
        assertEquals(Phase.CUE_PLAYING, gate.phase)
        assertTrue(amount.generation > wake.generation)
        assertTrue(gate.suppressesCueAudio(1_200L))
        assertNull(gate.bareCommandGeneration(1_200L))
        assertFalse(gate.finishCue(wake.generation, 1_300L, 0L))
        assertTrue(gate.finishCue(amount.generation, 2_500L, 80L))
        assertNull(gate.acceptCommand(VoiceCommand.Rewind(20), "twenty", amount.generation, 2_579L))
        assertNull(gate.acceptCommand(VoiceCommand.Rewind(20), "twenty", wake.generation, 2_600L))
        assertNull(gate.acceptCommand(VoiceCommand.Pause, "eight", amount.generation, 2_600L))
        assertNull(gate.acceptCommand(VoiceCommand.VolumeUp, "volume up", amount.generation, 2_600L))
        assertNull(gate.acceptCommand(VoiceCommand.VolumeDown, "sound down", amount.generation, 2_600L))
        assertNull(gate.match(Keyword.WAKE, "PANDA NOTES", 2_650L))
        assertTrue(gate.awaitingRewindDuration)
        assertEquals(amount.generation, gate.generation)
        assertEquals(Phase.COMMAND_WINDOW, gate.phase)
        assertEquals(Event.Stop("twenty", VoiceCommand.Rewind(20), "Local command decoder"),
            gate.acceptCommand(VoiceCommand.Rewind(20), "twenty", amount.generation, 2_700L))
        assertEquals(Phase.STOPPED, gate.phase)
    }

    @Test fun missingBackAmountEndsRecordingWithExactlyOneDefaultRewind() {
        val gate = RecordingStopCommandGate()
        val amount = gate.requestRewindDuration("Panda Back", 100L)!!
        assertTrue(gate.finishCue(amount.generation, 1_500L, 80L))
        assertNull(gate.expire(5_580L))
        assertEquals(amount.generation, gate.bareCommandGeneration(5_580L))
        assertNull(gate.expire(16_579L))
        val stopped = gate.expire(16_580L) as Event.Stop
        assertEquals(VoiceCommand.Rewind(VoiceCommand.DEFAULT_REWIND_SECONDS), stopped.command)
        assertEquals("Default Back amount", stopped.source)
        assertTrue(stopped.words.contains("after silence"))
        assertFalse(gate.awaitingRewindDuration)
        assertEquals(Phase.STOPPED, gate.phase)
        assertTrue(gate.generation > amount.generation)
        assertNull(gate.expire(16_580L))
        assertNull(gate.expire(30_000L))
        assertNull(gate.acceptCommand(VoiceCommand.Rewind(10), "ten", amount.generation, 16_600L))
        assertFalse(gate.finishCue(amount.generation, 18_000L, 0L))
        assertNull(gate.bareCommandGeneration(18_100L))
        assertNull(gate.requestRewindDuration("Panda Back", 18_200L))
        gate.close()
        assertNull(gate.expire(30_001L))
    }

    @Test fun unclearOrLongAmountSpeechNeverBecomesADefaultRewind() {
        for (decodedInvalidCommand in listOf(false, true)) {
            val gate = RecordingStopCommandGate()
            val amount = gate.requestRewindDuration("Panda Back", 100L)!!
            assertTrue(gate.finishCue(amount.generation, 1_500L, 80L))
            if (decodedInvalidCommand) {
                assertNull(gate.acceptCommand(VoiceCommand.Play, "eight", amount.generation, 1_600L))
            } else {
                // Speech evidence precedes decoder work and remains after an
                // unavailable, failed or overlong decoder utterance is reset.
                gate.observeCommandSpeech(true, amount.generation, 1_600L)
                gate.observeCommandSpeech(true, amount.generation, 5_000L)
            }
            gate.observeCommandSpeech(false, amount.generation, 6_000L)
            assertNull(gate.afterAudio(false, 16_000, 7_000L))
            val expired = gate.expire(16_580L) as Event.Expired
            assertTrue(expired.announceSuspended)
            assertEquals(Phase.SUSPENSION_CUE, gate.phase)
            assertTrue(gate.finishSuspensionCue(expired.generation, 18_000L, 80L))

            // A later independent Back amount gets its own silence decision.
            val next = gate.requestRewindDuration("Panda Back", 18_100L)!!
            assertTrue(gate.finishCue(next.generation, 19_000L, 80L))
            assertEquals(VoiceCommand.Rewind(VoiceCommand.DEFAULT_REWIND_SECONDS),
                (gate.expire(34_080L) as Event.Stop).command)
        }
    }

    @Test fun amountCueTailAndStaleSpeechCannotConsumeTheSilentDefault() {
        val gate = RecordingStopCommandGate()
        val amount = gate.requestRewindDuration("Panda Back", 100L)!!
        gate.observeCommandSpeech(true, amount.generation, 500L)
        assertTrue(gate.finishCue(amount.generation, 1_500L, 80L))
        gate.observeCommandSpeech(true, amount.generation, 1_579L)
        gate.observeCommandSpeech(true, amount.generation - 1L, 1_600L)
        gate.observeCommandSpeech(true, amount.generation, 16_580L)
        assertEquals(VoiceCommand.Rewind(VoiceCommand.DEFAULT_REWIND_SECONDS),
            (gate.expire(16_580L) as Event.Stop).command)
    }

    @Test fun uncompletedAmountCueAndClosedAmountNeverSupplyADefault() {
        val gate = RecordingStopCommandGate()
        val amount = gate.requestRewindDuration("Panda Back", 100L)!!
        val watchdog = gate.expire(5_100L) as Event.Expired
        assertFalse(watchdog.announceSuspended)
        assertEquals(Phase.WAITING_WAKE, gate.phase)
        assertFalse(gate.finishCue(amount.generation, 5_200L, 0L))
        assertNull(gate.expire(30_000L))

        val next = gate.requestRewindDuration("Panda Back", 30_100L)!!
        assertTrue(gate.finishCue(next.generation, 31_000L, 80L))
        gate.close()
        assertNull(gate.expire(46_080L))
    }

    @Test fun explicitStopCancelsAnAmountWithoutALaterDefault() {
        for (native in listOf(false, true)) {
            val gate = RecordingStopCommandGate()
            val amount = gate.requestRewindDuration("Panda Back", 100L)!!
            assertTrue(gate.finishCue(amount.generation, 1_500L, 80L))
            val event = if (native) gate.match(Keyword.BARE_STOP, "STOP", 1_600L)
                else gate.acceptCommand(VoiceCommand.Stop, "stop", amount.generation, 1_600L)
            assertEquals(VoiceCommand.Stop, (event as Event.Stop).command)
            assertEquals(Phase.STOPPED, gate.phase)
            assertNull(gate.expire(16_580L))
        }
    }

    @Test fun nativeOrDecodedExitCancelsAPendingBackAmountWithoutBecomingASeek() {
        for (native in listOf(false, true)) {
            val gate = RecordingStopCommandGate()
            val amount = gate.requestRewindDuration("Panda Back", 100L)!!
            assertNull(gate.match(Keyword.ADDRESSED_EXIT, "PANDA NOTES EXIT", 500L))
            assertTrue(gate.finishCue(amount.generation, 1_500L, 80L))
            assertNull(gate.acceptCommand(VoiceCommand.ExitHandsFree, "exit", amount.generation - 1L, 1_600L))
            val event = if (native) gate.match(Keyword.BARE_EXIT, "EXIT", 1_600L)
                else gate.acceptCommand(VoiceCommand.ExitHandsFree, "exit", amount.generation, 1_600L)
            assertEquals(VoiceCommand.ExitHandsFree, (event as Event.Stop).command)
            assertEquals(Phase.STOPPED, gate.phase)
            assertFalse(gate.awaitingRewindDuration)
            assertNull(gate.acceptCommand(VoiceCommand.Rewind(20), "twenty", amount.generation, 1_700L))
            assertNull(gate.expire(16_580L))
        }
    }

    @Test fun continuationQuestionAndBeepAreExcludedBeforeBoundedAnswerWindow() {
        val gate = RecordingStopCommandGate()
        val question = gate.requestContinuation(360_000L, 330_000L)!!
        assertEquals(Phase.CONTINUATION_CUE, gate.phase)
        assertTrue(gate.awaitingContinuation)
        assertTrue(gate.suppressesCueAudio(335_510L))
        assertNull(gate.expire(335_510L)) // The 5.51-second question must not hit the old 5-second guard.
        assertNull(gate.bareCommandGeneration(335_510L))
        assertNull(gate.acceptContinuationReply(RecordingContinuationReply.YES, "yes", question.generation, 335_510L))
        assertTrue(gate.finishContinuationCue(question.generation, 336_000L, 80L))
        assertNull(gate.bareCommandGeneration(336_079L))
        assertEquals(question.generation, gate.bareCommandGeneration(336_080L))
        assertNull(gate.match(Keyword.WAKE, "PANDA NOTES", 337_000L))
        assertNull(gate.acceptCommand(VoiceCommand.Play, "play", question.generation, 337_000L))
        val yes = gate.acceptContinuationReply(RecordingContinuationReply.YES, "yes", question.generation, 338_000L)!!
        assertEquals(360_000L, yes.deadlineMs)
        assertEquals(338_000L, yes.acceptedAtMs)
        assertEquals(Phase.CONTINUED_CUE, gate.phase)
        assertFalse(gate.awaitingContinuation)
        assertTrue(gate.suppressesCueAudio(338_500L))
        assertNull(gate.acceptContinuationReply(RecordingContinuationReply.YES, "yes", question.generation, 338_600L))
        assertTrue(gate.finishContinuedCue(yes.generation, 340_000L, 80L))
        assertTrue(gate.suppressesCueAudio(340_079L))
        assertTrue(gate.acceptsAudio(340_080L))
        assertEquals(Phase.WAITING_WAKE, gate.phase)
    }

    @Test fun volumeCommandsAreUnclearContinuationRepliesAndCannotExtendTheDeadline() {
        for ((words, command) in mapOf("sound up" to VoiceCommand.VolumeUp,
            "volume down" to VoiceCommand.VolumeDown)) {
            assertEquals(RecordingContinuationReply.UNCLEAR, parseRecordingContinuationReply(words))
            assertEquals(RecordingContinuationReply.UNCLEAR, parseRecordingContinuationReply("Panda Notes $words"))
            val gate = RecordingStopCommandGate()
            val question = gate.requestContinuation(360_000L, 330_000L)!!
            assertTrue(gate.finishContinuationCue(question.generation, 336_000L, 80L))
            assertNull(gate.acceptCommand(command, words, question.generation, 337_000L))
            val retry = gate.acceptContinuationReply(parseRecordingContinuationReply(words), words,
                question.generation, 337_000L)!!
            assertEquals(RecordingContinuationReply.UNCLEAR, retry.reply)
            assertEquals(360_000L, retry.deadlineMs)
            assertEquals(Phase.CONTINUATION_CUE, gate.phase)
            assertTrue(gate.finishContinuationCue(retry.generation, 340_000L, 80L))
            assertNull(gate.acceptCommand(command, words, retry.generation, 341_000L))
            assertNull(gate.acceptContinuationReply(parseRecordingContinuationReply(words), words,
                retry.generation, 341_000L))
            assertEquals(Phase.CONTINUATION_WINDOW, gate.phase)
            assertTrue(gate.expire(360_000L) is Event.ContinuationTimedOut)
            assertEquals(Phase.STOPPED, gate.phase)
        }
    }

    @Test fun continuationNativeExitRequiresTheOpenAnswerWindowAndKeepsItsIntent() {
        for (keyword in listOf(Keyword.BARE_EXIT, Keyword.ADDRESSED_EXIT)) {
            val gate = RecordingStopCommandGate()
            val question = gate.requestContinuation(360_000L, 330_000L)!!
            assertNull(gate.match(keyword, "EXIT", 335_000L))
            assertNull(gate.acceptContinuationReply(RecordingContinuationReply.EXIT, "exit", question.generation, 335_000L))
            assertTrue(gate.finishContinuationCue(question.generation, 336_000L, 80L))
            assertNull(gate.match(keyword, "EXIT", 336_079L))
            val answer = gate.match(keyword, "EXIT", 337_000L) as Event.ContinuationAnswered
            assertEquals(RecordingContinuationReply.EXIT, answer.reply)
            assertEquals(360_000L, answer.deadlineMs)
            assertEquals(337_000L, answer.acceptedAtMs)
            assertEquals(Phase.STOPPED, gate.phase)
            assertNull(gate.match(keyword, "EXIT", 337_001L))
        }
    }

    @Test fun staleOrExpiredContinuationExitCannotOverrideTheCurrentQuestion() {
        val gate = RecordingStopCommandGate()
        val question = gate.requestContinuation(360_000L, 330_000L)!!
        assertTrue(gate.finishContinuationCue(question.generation, 336_000L, 80L))
        val retry = gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, "maybe", question.generation, 340_000L)!!
        assertNull(gate.acceptContinuationReply(RecordingContinuationReply.EXIT, "exit", question.generation, 340_001L))
        assertNull(gate.match(Keyword.ADDRESSED_EXIT, "PANDA NOTES EXIT", 340_001L))
        assertTrue(gate.finishContinuationCue(retry.generation, 344_000L, 80L))
        assertNull(gate.acceptContinuationReply(RecordingContinuationReply.EXIT, "exit", question.generation, 345_000L))
        assertNull(gate.acceptContinuationReply(RecordingContinuationReply.EXIT, "exit", retry.generation, 360_000L))
        assertNull(gate.match(Keyword.BARE_EXIT, "EXIT", 360_000L))
        assertTrue(gate.expire(360_000L) is Event.ContinuationTimedOut)
        gate.close()
        assertNull(gate.match(Keyword.ADDRESSED_EXIT, "PANDA NOTES EXIT", 360_001L))
    }

    @Test fun unclearContinuationRepliesNeverResetTheOriginalDeadline() {
        val gate = RecordingStopCommandGate()
        val question = gate.requestContinuation(360_000L, 330_000L)!!
        gate.finishContinuationCue(question.generation, 336_000L, 80L)
        val retry = gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, "maybe",
            question.generation, 340_000L)!!
        assertTrue(retry.generation > question.generation)
        assertEquals(Phase.CONTINUATION_CUE, gate.phase)
        assertFalse(gate.finishContinuationCue(question.generation, 341_000L, 0L))
        assertTrue(gate.finishContinuationCue(retry.generation, 344_000L, 80L))
        assertNull(gate.acceptContinuationReply(RecordingContinuationReply.YES, "yes", question.generation, 345_000L))
        for (now in listOf(345_000L, 350_000L, 359_999L)) {
            assertNull(gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, "maybe",
                retry.generation, now))
            assertEquals(retry.generation, gate.generation)
            assertEquals(Phase.CONTINUATION_WINDOW, gate.phase)
            assertEquals(retry.generation, gate.bareCommandGeneration(now))
        }
        assertNull(gate.expire(359_999L))
        assertTrue(gate.expire(360_000L) is Event.ContinuationTimedOut)
        assertEquals(Phase.STOPPED, gate.phase)
        assertNull(gate.acceptContinuationReply(RecordingContinuationReply.YES, "yes", retry.generation, 360_000L))
        assertNull(gate.expire(360_100L))
    }

    @Test fun blankContinuationResultsStaySilentWithoutUsingTheOneSpokenRetry() {
        val gate = RecordingStopCommandGate()
        val question = gate.requestContinuation(360_000L, 330_000L)!!
        assertTrue(gate.finishContinuationCue(question.generation, 336_000L, 80L))
        for ((index, words) in listOf("", "   ", "...", "[ ]").withIndex()) {
            assertNull(gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, words,
                question.generation, 337_000L + index * 100L))
            assertEquals(question.generation, gate.generation)
            assertEquals(Phase.CONTINUATION_WINDOW, gate.phase)
        }
        val retry = gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, "maybe",
            question.generation, 340_000L)!!
        assertEquals(RecordingContinuationReply.UNCLEAR, retry.reply)
        assertEquals(360_000L, retry.deadlineMs)
        assertEquals(Phase.CONTINUATION_CUE, gate.phase)
    }

    @Test fun clearYesNoStopAndExitRemainAvailableAfterTheSpokenRetryIsUsed() {
        for ((words, expected) in mapOf(
            "yes" to RecordingContinuationReply.YES,
            "no" to RecordingContinuationReply.NO,
            "stop" to RecordingContinuationReply.NO,
            "Panda Notes stop" to RecordingContinuationReply.NO,
            "exit" to RecordingContinuationReply.EXIT,
            "Panda Notes exit" to RecordingContinuationReply.EXIT
        )) {
            val gate = RecordingStopCommandGate()
            val question = gate.requestContinuation(360_000L, 330_000L)!!
            assertTrue(gate.finishContinuationCue(question.generation, 336_000L, 80L))
            val retry = gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, "maybe",
                question.generation, 340_000L)!!
            assertTrue(gate.finishContinuationCue(retry.generation, 344_000L, 80L))
            assertNull(gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, "not sure",
                retry.generation, 345_000L))
            val answer = gate.acceptContinuationReply(parseRecordingContinuationReply(words), words,
                retry.generation, 350_000L)!!
            assertEquals(expected, answer.reply)
            assertEquals(360_000L, answer.deadlineMs)
            assertEquals(if (expected == RecordingContinuationReply.YES) Phase.CONTINUED_CUE else Phase.STOPPED,
                gate.phase)
        }
    }

    @Test fun duplicateContinuationRequestCannotRestartItsDeadlineOrRetryBudget() {
        val gate = RecordingStopCommandGate()
        val question = gate.requestContinuation(360_000L, 330_000L)!!
        assertNull(gate.requestContinuation(360_000L, 331_000L))
        assertEquals(question.generation, gate.generation)
        assertTrue(gate.finishContinuationCue(question.generation, 336_000L, 80L))
        val retry = gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, "maybe",
            question.generation, 340_000L)!!
        assertNull(gate.requestContinuation(720_000L, 341_000L))
        assertTrue(gate.finishContinuationCue(retry.generation, 344_000L, 80L))
        assertNull(gate.requestContinuation(720_000L, 345_000L))
        assertNull(gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, "maybe again",
            retry.generation, 346_000L))
        assertEquals(retry.generation, gate.generation)
        assertTrue(gate.expire(360_000L) is Event.ContinuationTimedOut)
    }

    @Test fun aLaterRecordingContinuationQuestionGetsItsOwnOneSpokenRetry() {
        val gate = RecordingStopCommandGate()
        val first = gate.requestContinuation(360_000L, 330_000L)!!
        assertTrue(gate.finishContinuationCue(first.generation, 336_000L, 80L))
        val retry = gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, "maybe",
            first.generation, 340_000L)!!
        assertTrue(gate.finishContinuationCue(retry.generation, 344_000L, 80L))
        val yes = gate.acceptContinuationReply(RecordingContinuationReply.YES, "yes",
            retry.generation, 350_000L)!!
        assertNull(gate.requestContinuation(710_000L, 351_000L))
        assertTrue(gate.finishContinuedCue(yes.generation, 352_000L, 80L))

        val next = gate.requestContinuation(710_000L, 680_000L)!!
        assertTrue(gate.finishContinuationCue(next.generation, 686_000L, 80L))
        val nextRetry = gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, "maybe",
            next.generation, 690_000L)!!
        assertEquals(RecordingContinuationReply.UNCLEAR, nextRetry.reply)
        assertEquals(710_000L, nextRetry.deadlineMs)
        assertTrue(gate.finishContinuationCue(nextRetry.generation, 694_000L, 80L))
        assertNull(gate.acceptContinuationReply(RecordingContinuationReply.UNCLEAR, "maybe again",
            nextRetry.generation, 695_000L))
    }

    @Test fun noManualCloseAndCueWatchdogsKeepContinuationBounded() {
        val gate = RecordingStopCommandGate()
        val question = gate.requestContinuation(360_000L, 330_000L)!!
        assertNull(gate.expire(341_999L))
        val watchdog = gate.expire(342_000L) as Event.Expired
        assertFalse(watchdog.announceSuspended)
        assertEquals(Phase.CONTINUATION_WINDOW, gate.phase)
        assertFalse(gate.finishContinuationCue(question.generation, 342_100L, 0L))
        assertFalse(gate.acceptsAudio(342_349L))
        val no = gate.acceptContinuationReply(RecordingContinuationReply.NO, "no", watchdog.generation, 342_500L)!!
        assertEquals(RecordingContinuationReply.NO, no.reply)
        assertEquals(Phase.STOPPED, gate.phase)
        assertNull(gate.requestContinuation(700_000L, 343_000L))
        gate.close()
        assertNull(gate.requestContinuation(700_000L, 343_100L))
        assertFalse(gate.finishContinuedCue(no.generation, 344_000L, 0L))
    }

    @Test fun queuedSilenceStopCannotConsumeANewWakeOrContinuationQuestion() {
        val gate = RecordingStopCommandGate()
        gate.match(Keyword.WAKE, "PANDA NOTES", 100L)
        assertFalse(gate.claimInactivityStop(101L))
        val wake = gate.afterAudio(false, 8_000, 600L) as Event.CueRequested
        gate.finishCue(wake.generation, 900L, 80L)
        assertFalse(gate.claimInactivityStop(1_000L))
        val continuation = gate.requestContinuation(360_000L, 330_000L)!!
        assertFalse(gate.claimInactivityStop(331_000L))
        gate.finishContinuationCue(continuation.generation, 336_000L, 80L)
        assertFalse(gate.claimInactivityStop(337_000L))
        gate.close()
        assertFalse(gate.claimInactivityStop(338_000L))
    }

    @Test fun admittedSilenceStopAndActualVoiceStopAreEachOneWay() {
        val silence = RecordingStopCommandGate()
        assertTrue(silence.claimInactivityStop(5_000L))
        assertEquals(Phase.STOPPED, silence.phase)
        assertFalse(silence.claimInactivityStop(5_001L))
        assertNull(silence.match(Keyword.WAKE, "PANDA NOTES", 5_002L))
        assertNull(silence.requestContinuation(360_000L, 330_000L))

        val voice = RecordingStopCommandGate()
        assertNotNull(voice.match(Keyword.ADDRESSED_STOP, "PANDA NOTES STOP", 100L))
        assertFalse(voice.claimInactivityStop(101L))
        assertEquals(Phase.STOPPED, voice.phase)
    }
}
