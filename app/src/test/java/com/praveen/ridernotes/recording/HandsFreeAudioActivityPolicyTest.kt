package com.praveen.ridernotes.recording

import android.media.session.MediaController
import android.media.session.PlaybackState
import com.praveen.ridernotes.media.MediaControlGateway
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeAudioActivityPolicyTest {
    private val address = "AA:BB:CC:DD:EE:01"
    private val otherAddress = "AA:BB:CC:DD:EE:02"
    private val phone = device(1, "", bluetooth = false, communication = false)
    private val media = device(8, address, communication = false)
    private val sco = device(7, address)
    private val le = device(26, address)

    private fun device(type: Int, address: String, bluetooth: Boolean = true, communication: Boolean = true) =
        HandsFreeAudioHeadsetPolicy.Device(type, address, bluetooth, communication)

    private fun select(
        selected: List<HandsFreeAudioHeadsetPolicy.Device>? = listOf(media),
        communication: HandsFreeAudioHeadsetPolicy.Device? = phone,
        inputs: List<HandsFreeAudioHeadsetPolicy.Device>? = listOf(sco),
        outputs: List<HandsFreeAudioHeadsetPolicy.Device>? = listOf(media, sco),
        available: List<HandsFreeAudioHeadsetPolicy.Device>? = listOf(sco)
    ) = HandsFreeAudioHeadsetPolicy.select(selected, communication, true, inputs, outputs, available)

    @Test fun pocketQueriesStartOnlyOnConfirmationAndStopOnRemoval() {
        assertFalse(HandsFreeAudioSchedule.observePocket(false, true, true))
        assertFalse(HandsFreeAudioSchedule.observePocket(true, null, false))
        assertFalse(HandsFreeAudioSchedule.observePocket(true, false, false))
        assertTrue(HandsFreeAudioSchedule.observePocket(true, true, false))
        assertTrue(HandsFreeAudioSchedule.observePocket(true, null, true))
        assertFalse(HandsFreeAudioSchedule.observePocket(true, false, true))
        assertNull(HandsFreeAudioSchedule.pollDelayMs(false, callCallbacksAvailable = true))
        assertEquals(1_000L, HandsFreeAudioSchedule.pollDelayMs(true, callCallbacksAvailable = true))
        assertEquals(500L, HandsFreeAudioSchedule.pollDelayMs(false, callCallbacksAvailable = false))
    }

    @Test fun aPausedConnectingOrRemoteSessionIsNotLocalPlayback() {
        val local = MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL
        val remote = MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE
        for (state in listOf(PlaybackState.STATE_PAUSED, PlaybackState.STATE_STOPPED, PlaybackState.STATE_NONE,
            PlaybackState.STATE_CONNECTING, PlaybackState.STATE_BUFFERING, null)) {
            assertFalse(MediaControlGateway.isLocalPlayback(state, local))
        }
        assertFalse(MediaControlGateway.isLocalPlayback(PlaybackState.STATE_PLAYING, remote))
        assertTrue(MediaControlGateway.isLocalPlayback(PlaybackState.STATE_PLAYING, local))
        // A paused session cannot obscure a different app playing without a session.
        assertEquals(true, playback(listOf(HandsFreePlaybackKind.MEDIA), session = false).mediaActive)
        assertEquals(true, playback(emptyList(), music = true, session = false).mediaActive)
    }

    @Test fun lateScoInputAllowsOnlyTheSelectedHeadsetToBeRequested() {
        val pending = select(inputs = emptyList())
        assertNull(pending.address)
        assertEquals(address, pending.requestAddress)
        assertEquals(address, select(inputs = listOf(sco)).address)
        assertNull(select(inputs = emptyList(), available = emptyList()).requestAddress)
        assertNull(select(selected = listOf(phone), inputs = emptyList()).requestAddress)
        assertNull(select(selected = null, inputs = emptyList()).requestAddress)
        assertNull(select(selected = listOf(media, phone), inputs = emptyList()).requestAddress)
        assertNull(select(selected = listOf(media.copy(address = otherAddress)), inputs = emptyList()).requestAddress)
        assertNull(select(selected = listOf(media.copy(address = "")), inputs = emptyList()).requestAddress)
    }

    @Test fun selectedMediaNeedsItsOwnMatchingCommunicationInputAndOutput() {
        assertEquals(address, select().address)
        assertNull(select(inputs = listOf(le)).address)
        assertNull(select(inputs = listOf(device(7, otherAddress))).address)
        assertNull(select(available = listOf(device(7, otherAddress))).address)
        assertNull(select(outputs = listOf(phone)).address)
        assertNull(select(inputs = null).address)
        assertNull(select(available = null).address)
    }

    @Test fun screenOffSelectionSurvivesPauseDuringPocketEntryWithoutAnySignalReader() {
        for (screenOnly in listOf(false, true)) for (alreadyLocked in listOf(false, true)) {
            val bridge = HandsFreePocketHeadsetSelection()
            val pocket = HandsFreePocketPolicy()
            if (!alreadyLocked) pocket.start(true, !screenOnly, true, 0L, screenOffOnly = screenOnly)
            val selected = checkNotNull(bridge.screenOff(
                listOf(HandsFreeBluetoothRoutePolicy.Output(true, address.lowercase())), 1_000L))
            val atLock = if (alreadyLocked) {
                pocket.start(true, !screenOnly, false, 1_000L, screenOffOnly = screenOnly)
            } else pocket.bluetoothSelected(selected, false, 1_000L)
            val pending = if (screenOnly) atLock else {
                if (alreadyLocked) pocket.bluetoothSelected(selected, false, 1_000L)
                // A sleeping light sensor takes the longer Bluetooth coverage path.
                pocket.proximity(0f, 5f, 1_100L, 1_100L)
            }
            assertTrue(pending.state.suppressSignal)
            val confirmedAt = if (screenOnly) 3_500L else 6_100L
            assertTrue(pocket.evaluate(confirmedAt).state.shouldSuspend)
            val firstScan = HandsFreeAudioHeadsetPolicy.select(emptyList(), phone, true, emptyList(),
                listOf(media, sco), listOf(sco), bridge.recent(confirmedAt))
            assertEquals(address, firstScan.requestAddress)
            assertNull(firstScan.address)
        }
    }

    @Test fun screenOffRequiresOneExactHeadsetAndCannotExtendTheBridgeOnAnEmptyRoute() {
        val bridge = HandsFreePocketHeadsetSelection()
        val headset = HandsFreeBluetoothRoutePolicy.Output(true, address)
        val speaker = HandsFreeBluetoothRoutePolicy.Output(false, "")
        assertEquals(true, bridge.screenOff(listOf(headset, headset), 1_000L))
        assertNull(bridge.screenOff(emptyList(), 15_000L))
        assertNull(bridge.screenOff(null, 15_500L))
        assertEquals(address, bridge.recent(16_000L))
        assertNull(bridge.recent(16_001L))
        for ((outputs, bluetooth) in listOf(
            listOf(speaker) to false,
            listOf(speaker, headset) to false,
            listOf(headset.copy(known = false)) to null,
            listOf(headset.copy(address = "02:00:00:00:00:00")) to true,
            listOf(headset, headset.copy(address = otherAddress)) to true
        )) {
            bridge.selected(address, 20_000L)
            assertEquals(bluetooth, bridge.screenOff(outputs, 20_100L))
            assertNull(bridge.recent(20_101L))
        }
    }

    @Test fun aPausedHeadsetCanBridgeEntryButDisconnectExpiryAndNewSessionsInvalidateIt() {
        val bridge = HandsFreePocketHeadsetSelection()
        assertNull(bridge.recent(1_000L))
        bridge.selected(address, 1_000L)
        assertNull(bridge.recent(999L))
        val prior = bridge.recent(6_000L)
        val selected = HandsFreeAudioHeadsetPolicy.select(emptyList(), phone, true, emptyList(),
            listOf(media, sco), listOf(sco), prior)
        assertEquals(address, selected.requestAddress)
        assertNull(bridge.recent(16_001L))
        bridge.selected(address, 18_000L)
        bridge.selected(null, 19_000L)
        assertNull(bridge.recent(20_000L))
        bridge.selected(otherAddress, 20_500L)
        bridge.clear()
        assertNull(bridge.recent(21_000L))
    }

    @Test fun pausedEmptyRouteCanRetainOnlyThePreviouslySelectedHeadsetStillPresent() {
        fun afterPause(selected: List<HandsFreeAudioHeadsetPolicy.Device>?,
                       prior: String? = address, present: Boolean = true) =
            HandsFreeAudioHeadsetPolicy.select(selected, phone, true, emptyList(),
                listOf(media, sco), if (present) listOf(sco) else emptyList(), prior).requestAddress
        assertEquals(address, afterPause(emptyList()))
        assertNull(afterPause(emptyList(), prior = null))
        assertNull(afterPause(emptyList(), prior = otherAddress))
        assertNull(afterPause(emptyList(), present = false))
        assertNull(afterPause(null))
        assertNull(afterPause(listOf(phone)))
        assertNull(afterPause(listOf(phone, media)))
    }

    @Test fun aSpeakerOrAnUnselectedHeadsetCannotEnablePocketBluetooth() {
        assertNull(select(inputs = emptyList(), available = emptyList()).address)
        assertTrue(select(inputs = emptyList(), available = emptyList()).routeKnown)
        assertNull(select(selected = listOf(phone)).address)
        assertNull(select(selected = null).address)
        assertNull(select(selected = emptyList()).address)
        assertNull(select(selected = listOf(phone, media)).address)
        assertNull(select(selected = listOf(media, device(8, otherAddress, communication = false))).address)
    }

    @Test fun communicationSelectionSurvivesItsTemporaryPhoneMediaRoute() {
        assertEquals(address, select(selected = listOf(phone), communication = sco).address)
        assertEquals(address, select(selected = null, communication = sco).address)
        assertEquals(address, select(selected = listOf(media), communication = le,
            inputs = listOf(le), outputs = listOf(media, le), available = listOf(le)).address)
    }

    @Test fun availableHeadsetsRequireMatchingPortsEvenWhenTheSelectedRouteIsUnknown() {
        assertEquals(setOf(address), select(selected = null).availableAddresses)
        assertEquals(setOf(address), select(selected = listOf(phone)).availableAddresses)
        assertTrue(select(inputs = listOf(le)).availableAddresses.isEmpty())
        assertTrue(select(inputs = null).availableAddresses.isEmpty())
        assertTrue(select(outputs = listOf(phone)).availableAddresses.isEmpty())
        assertTrue(select(available = emptyList()).availableAddresses.isEmpty())
        assertTrue(select(inputs = listOf(device(7, otherAddress))).availableAddresses.isEmpty())
        assertEquals(setOf(address), select(inputs = listOf(sco, le),
            available = listOf(sco, le), outputs = listOf(media, sco, le)).availableAddresses)
    }

    @Test fun aSelectedOtherBluetoothSpeakerRemainsVisibleToTheHandoffGuard() {
        val otherSpeaker = device(8, otherAddress, communication = false)
        val selected = select(selected = listOf(otherSpeaker), outputs = listOf(media, sco, otherSpeaker))
        assertNull(selected.address)
        assertEquals(otherAddress, selected.selectedAddress)
        assertEquals(setOf(address), selected.availableAddresses)
        assertEquals(address, select().selectedAddress)
    }

    @Test fun addressesMustBeExactAndUsableWithoutGuessingFromDeviceCount() {
        for (redacted in listOf("", "02:00:00:00:00:00", "00:00:00:00:00:00", "unknown")) {
            assertNull(select(selected = listOf(device(8, redacted, communication = false))).address)
            assertNull(select(inputs = listOf(device(7, redacted))).address)
        }
        assertEquals(address, select(selected = listOf(media.copy(address = address.lowercase()))).address)
        assertEquals(address, select(selected = listOf(media, media)).address)
        val unrelatedUnknown = phone.copy(known = false)
        assertEquals(address, select(outputs = listOf(media, sco, unrelatedUnknown)).address)
        assertNull(select(selected = listOf(media.copy(known = false))).address)
    }

    private fun playback(
        kinds: List<HandsFreePlaybackKind>?,
        music: Boolean? = false,
        session: Boolean = false,
        call: Boolean? = false,
        cues: Int = 0,
        tone: Boolean = false
    ) = HandsFreeAudioPlaybackPolicy.observe(music, kinds, session, call, cues, tone)

    @Test fun ordinaryOwnCuesNeverHideMediaGameOrUnknownPlayers() {
        for (external in listOf(HandsFreePlaybackKind.MEDIA, HandsFreePlaybackKind.GAME, HandsFreePlaybackKind.UNKNOWN)) {
            assertEquals(true, playback(listOf(HandsFreePlaybackKind.VOICE, external),
                music = true, cues = 1).mediaActive)
        }
        assertEquals(false, playback(listOf(HandsFreePlaybackKind.CUE), music = true, cues = 1).mediaActive)
        assertEquals(false, playback(listOf(HandsFreePlaybackKind.VOICE), music = true, cues = 1).mediaActive)
        assertEquals(true, playback(listOf(HandsFreePlaybackKind.CUE), music = true).mediaActive)
    }

    @Test fun aShortMusicToneCannotHideAPlayingSessionOrASecondMediaPlayer() {
        assertEquals(false, playback(listOf(HandsFreePlaybackKind.MEDIA), music = true, tone = true).mediaActive)
        assertEquals(true, playback(listOf(HandsFreePlaybackKind.MEDIA), music = true,
            session = true, tone = true).mediaActive)
        assertEquals(true, playback(listOf(HandsFreePlaybackKind.MEDIA, HandsFreePlaybackKind.UNKNOWN),
            music = true, tone = true).mediaActive)
        assertEquals(true, playback(listOf(HandsFreePlaybackKind.GAME), music = true, tone = true).mediaActive)
    }

    @Test fun modeNotificationRingingAndAdditionalVoicePlaybackStillWinDuringCues() {
        assertEquals(true, playback(emptyList(), call = true, cues = 1, tone = true).callActive)
        assertEquals(true, playback(listOf(HandsFreePlaybackKind.RINGTONE), cues = 1).callActive)
        assertEquals(true, playback(listOf(HandsFreePlaybackKind.VOICE)).callActive)
        assertEquals(false, playback(listOf(HandsFreePlaybackKind.VOICE), cues = 1).callActive)
        assertEquals(true, playback(listOf(HandsFreePlaybackKind.VOICE, HandsFreePlaybackKind.VOICE),
            cues = 1).callActive)
    }

    @Test fun missingQueriesNeverInventConfirmedQuietOrNoCall() {
        assertNull(playback(null).mediaActive)
        assertNull(playback(emptyList(), music = null).mediaActive)
        assertNull(playback(null, music = false, cues = 1).mediaActive)
        assertNull(playback(null).callActive)
        assertNull(playback(emptyList(), call = null).callActive)
        assertEquals(true, playback(null, music = true).mediaActive)
        assertEquals(true, playback(null, session = true).mediaActive)
        assertEquals(true, playback(null, call = true).callActive)
        assertEquals(true, playback(listOf(HandsFreePlaybackKind.MEDIA), music = null).mediaActive)
    }

    @Test fun continuousQuietKeepsOneTimestampIncludingAnOwnCue() {
        val quiet = HandsFreeMediaQuietPeriod()
        assertEquals(100L, quiet.observe(false, 100L))
        assertEquals(100L, quiet.observe(false, 600L))
        val ownCue = playback(listOf(HandsFreePlaybackKind.VOICE), music = false, cues = 1)
        assertEquals(100L, quiet.observe(ownCue.mediaActive, 1_100L))
        assertEquals(100L, quiet.observe(false, 1_600L))
        assertNull(quiet.observe(true, 1_700L))
        // Even a player that stops between normal polls leaves a new interval.
        assertEquals(1_800L, quiet.observe(false, 1_800L))
    }

    @Test fun unknownLongGapsAndClockReversalRestartTheQuietInterval() {
        val quiet = HandsFreeMediaQuietPeriod()
        quiet.observe(false, 100L)
        assertNull(quiet.observe(null, 600L))
        assertEquals(1_100L, quiet.observe(false, 1_100L))
        assertEquals(4_000L, quiet.observe(false, 4_000L))
        assertEquals(3_900L, quiet.observe(false, 3_900L))
        quiet.clear()
        assertNull(quiet.sinceMs)
        assertEquals(4_100L, quiet.observe(false, 4_100L))
    }

    @Test fun ownAudioHasHardDeadlinesAndCompletionCannotExtendThem() {
        val windows = HandsFreeInternalAudioWindows()
        val cue = windows.begin(100L, 500L)
        assertEquals(1, windows.active(599L).cueCount)
        windows.end(cue, 590L)
        assertEquals(0, windows.active(600L).cueCount)
        val tone = windows.beginMusicTone(700L, 300L)
        assertTrue(windows.active(999L).musicTone)
        windows.end(tone, 990L)
        assertFalse(windows.active(1_000L).musicTone)
    }

    @Test fun oldAudioCallbacksCannotClearOrExtendANewSessionWindow() {
        val windows = HandsFreeInternalAudioWindows()
        val old = windows.begin(0L)
        windows.clear()
        val current = windows.begin(500L)
        assertTrue(current != old)
        windows.end(old, 500L)
        assertEquals(1, windows.active(1_000L).cueCount)
        windows.end(current, 1_000L)
        assertEquals(1, windows.active(1_149L).cueCount)
        assertEquals(0, windows.active(1_150L).cueCount)
    }

    @Test(expected = IllegalArgumentException::class)
    fun aMusicToneMayNotSuppressForAWholeSecond() {
        HandsFreeInternalAudioWindows().beginMusicTone(0L, 1_000L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun anOwnCueMayNotSuppressIndefinitely() {
        HandsFreeInternalAudioWindows().begin(0L, 12_001L)
    }
}
