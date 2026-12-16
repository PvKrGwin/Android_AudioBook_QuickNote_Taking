package com.praveen.ridernotes.recording

import android.os.BatteryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class HandsFreeSessionTest {
    @Test
    fun enableCueNeedsTheCurrentReadyMicrophoneAndMayPlayOnlyOncePerSession() {
        val cue = HandsFreeEnableCue()
        val lease = ControlLease("enable", ControlOwner.HANDS_FREE)
        cue.arm(10L)
        cue.openingMicrophone()
        assertNull(cue.take(10L) { error("Input reserved before microphone ready") })
        cue.microphoneReady()
        assertNull(cue.take(9L) { error("Stale session") })
        assertEquals(lease, cue.take(10L) { lease })
        assertFalse(cue.pending(10L))
        cue.openingMicrophone()
        cue.microphoneReady()
        assertNull(cue.take(10L) { error("Repeated after route change or note") })
        cue.arm(20L)
        assertNull(cue.take(20L) { error("New start inherited old readiness") })
        cue.microphoneReady()
        assertEquals(lease, cue.take(20L) { lease })
    }

    @Test
    fun deferredEnableSurvivesContentionButCannotUseAClosedMicrophone() {
        val cue = HandsFreeEnableCue()
        val lease = ControlLease("enable", ControlOwner.HANDS_FREE)
        cue.arm(10L)
        cue.microphoneReady()
        assertNull(cue.take(10L) { null })
        assertTrue(cue.pending(10L))
        cue.openingMicrophone()
        assertNull(cue.take(10L) { error("Replacement microphone still starting") })
        cue.microphoneReady()
        assertEquals(lease, cue.take(10L) { lease })
    }

    @Test
    fun stoppingBeforeReadinessDiscardsTheEnableCue() {
        val cue = HandsFreeEnableCue()
        cue.arm(10L)
        cue.clear()
        cue.microphoneReady()
        assertNull(cue.take(10L) { error("Late callback after stop") })
        assertFalse(cue.pending(0L))
    }

    @Test
    fun onlyTheLiveBannerStopChimes() {
        for (reason in HandsFreeEndReason.entries) {
            assertEquals(reason == HandsFreeEndReason.BANNER, reason.shouldChime(17L, 17L))
            assertFalse(reason.shouldChime(17L, 0L))
            assertFalse(reason.shouldChime(17L, 18L))
            assertFalse(reason.shouldChime(0L, 0L))
        }
    }

    @Test
    fun commandVerdictSurvivesIdleStatusButNeverAppearsUnderANewWake() {
        val state = HandsFreeSession.State(lastWakePhrase = "Panda Notes", lastCommand = "Stop.",
            lastCommandEngine = "Scrib fallback", lastCommandDecodeMs = 2676L, lastCommandDecision = "Rejected")
        assertEquals("Rejected", state.ended("Stopped").lastCommandDecision)
        val next = state.newWake("Hey Notes")
        assertEquals("Hey Notes", next.lastWakePhrase)
        assertNull(next.lastCommand)
        assertNull(next.lastCommandEngine)
        assertNull(next.lastCommandDecodeMs)
        assertNull(next.lastCommandDecision)
    }

    @Test
    fun reminderIsScheduledThirtyMinutesAfterArming() {
        val idle = HandsFreeSession.State()
        assertFalse(idle.isActive)
        assertEquals(0L, idle.reminderAtElapsedMs)

        val armed = HandsFreeSession.State(startedAtElapsedMs = 5_000L)
        assertTrue(armed.isActive)
        assertEquals(1_805_000L, armed.reminderAtElapsedMs)
    }

    @Test
    fun stopThresholdIsStrictlyBelowFifteenPercent() {
        assertTrue(HandsFreeSession.batteryTooLow(14))
        assertFalse(HandsFreeSession.batteryTooLow(15))
        assertFalse(HandsFreeSession.batteryTooLow(null))
    }

    @Test
    fun everyExternalPowerSourceAllowsHandsFreeBelowFifteenPercent() {
        val sources = listOf(
            BatteryManager.BATTERY_PLUGGED_AC,
            BatteryManager.BATTERY_PLUGGED_USB,
            BatteryManager.BATTERY_PLUGGED_WIRELESS,
            BatteryManager.BATTERY_PLUGGED_DOCK
        )
        for (source in sources) {
            for (level in listOf(0, 4, 14)) {
                assertFalse("level=$level, power=$source", blocked(level, source))
            }
        }
        assertTrue(blocked(14, plugged = 0))
        assertFalse(blocked(15, plugged = 0))
    }

    @Test
    fun connectingAndDisconnectingPowerReevaluatesTheCurrentBatterySample() {
        assertTrue(blocked(10, plugged = 0))
        assertFalse(blocked(10, plugged = BatteryManager.BATTERY_PLUGGED_USB))
        assertTrue(blocked(10, plugged = 0))
        assertFalse(blocked(15, plugged = 0))
        // The unplugged-only reader has always treated an unknown source as
        // unavailable, rather than inventing a low-battery stop.
        assertFalse(blocked(10, plugged = -1))
        assertFalse(blocked(-1, plugged = 0))
    }

    private fun blocked(level: Int, plugged: Int): Boolean = HandsFreeSession.batteryTooLow(
        PhoneBattery.decodePercent(level, scale = 100, present = true,
            plugged = plugged, onlyWhenUnplugged = true)
    )

    @Test
    fun endingKeepsRecognizedWordsButClearsActiveOwnership() {
        val latestAvailability = "Bluetooth LE signal: -68 dBm (selected audio route).\n" +
            "Spoken status unavailable · check this status or the notification."
        val listening = HandsFreeSession.State(
            startedAtElapsedMs = 5_000L,
            diagnostics = "Phone microphone · wake cue completed",
            lastWakePhrase = "PANDA NODES",
            lastCommand = "record",
            lastCommandEngine = "Local streaming",
            lastCommandDecodeMs = 12L,
            lastMediaCommandDiagnostic = "seekTo · requested=40s · target=120000ms · observed=120000ms · confirmed",
            lastVoiceStopSource = "Local keyword detector",
            controlOwner = ControlOwner.BLUETOOTH,
            controlPhase = ControlPhase.ACTIVE,
            suspendedForOwner = true,
            suspendedForEnvironment = true,
            suspensionReasons = setOf(HandsFreeSuspensionReason.WEAK_BLUETOOTH),
            availabilityDetails = latestAvailability,
            lastAvailabilityDetails = "Earlier Bluetooth LE signal: -48 dBm."
        )
        val ended = listening.ended(HandsFreeEndReason.APP_OPEN.message)
        assertFalse(ended.isActive)
        assertEquals(0L, ended.expiresAtElapsedMs)
        assertNull(ended.controlOwner)
        assertNull(ended.controlPhase)
        assertFalse(ended.suspendedForOwner)
        assertFalse(ended.suspendedForEnvironment)
        assertTrue(ended.suspensionReasons.isEmpty())
        assertNull(ended.availabilityDetails)
        assertEquals(latestAvailability, ended.lastAvailabilityDetails)
        assertEquals(listening.diagnostics, ended.diagnostics)
        assertEquals("PANDA NODES", ended.lastWakePhrase)
        assertEquals("record", ended.lastCommand)
        assertEquals("Local streaming", ended.lastCommandEngine)
        assertEquals(12L, ended.lastCommandDecodeMs)
        assertEquals(listening.lastMediaCommandDiagnostic, ended.lastMediaCommandDiagnostic)
        assertEquals(listening.lastVoiceStopSource, ended.lastVoiceStopSource)
        assertEquals(HandsFreeEndReason.APP_OPEN.message, ended.message)
        assertEquals(latestAvailability, ended.ended("Already stopped").lastAvailabilityDetails)
    }

    @Test
    fun emptyAvailabilityDoesNotEraseSavedStatusAndANewSessionStartsWithoutIt() {
        val saved = "Bluetooth signal is unavailable on this headset."
        for (emptyDetails in listOf<String?>(null, "", " \n ")) {
            val previous = HandsFreeSession.State(
                availabilityDetails = emptyDetails,
                lastAvailabilityDetails = saved
            )
            assertEquals(saved, previous.ended("Stopped").lastAvailabilityDetails)
        }

        // start() creates a fresh State; prior RSSI must not look like a current reading.
        val restarted = HandsFreeSession.State(startedAtElapsedMs = 10_000L)
        assertTrue(restarted.isActive)
        assertNull(restarted.availabilityDetails)
        assertNull(restarted.lastAvailabilityDetails)
    }
}

