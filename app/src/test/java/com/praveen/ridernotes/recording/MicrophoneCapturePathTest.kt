package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceSignatureRoute
import org.junit.Assert.*
import org.junit.Test

class MicrophoneCapturePathTest {
    @Test fun activeCaptureSourceAndDeviceFormatStaySeparateFromTheClientRequest() {
        val path = MicrophoneCapturePath(VoiceSignatureRoute.PHONE, "UNPROCESSED", "VOICE_RECOGNITION",
            2, 16000, 4, 48000, "AEC, NS")
        val wake = path.fields("wake").toMap()
        assertEquals("UNPROCESSED", wake["wakeClientSource"])
        assertEquals("VOICE_RECOGNITION", wake["wakeAudioSource"])
        assertEquals(true, wake["wakeSourceConfirmed"])
        assertEquals(2, wake["wakeChannels"])
        assertEquals(4, wake["wakeDeviceChannels"])
        assertEquals(16000, wake["wakeRateHz"])
        assertEquals(48000, wake["wakeDeviceRateHz"])
        assertEquals("AEC, NS", wake["wakeFilters"])

        val command = path.copy(activeSource = null, clientSource = "VOICE_RECOGNITION",
            deviceChannels = null, deviceRateHz = null, channels = 1).fields("command").toMap()
        assertEquals("VOICE_RECOGNITION", command["commandAudioSource"])
        assertEquals(false, command["commandSourceConfirmed"])
        assertEquals(1, command["commandChannels"])
        assertNull(command["commandDeviceChannels"])
        assertTrue(command.keys.intersect(wake.keys).isEmpty())
    }

    @Test fun comparisonUsesStrongestCompleteFrameWithoutDcOrPartialTail() {
        assertNull(clipPeak20Dbfs(FloatArray(319)))
        assertNull(clipPeak20Dbfs(FloatArray(320) { Float.NaN }))
        assertEquals(-120.0, checkNotNull(clipPeak20Dbfs(FloatArray(320) { .5f })), 1e-6)
        val weak = FloatArray(320) { if (it % 2 == 0) .001f else -.001f }
        val strong = FloatArray(320) { if (it % 2 == 0) .12f else -.08f }
        val mixed = weak + strong + FloatArray(319) { if (it % 2 == 0) 1f else -1f }
        assertEquals(-60.0, checkNotNull(clipPeak20Dbfs(weak)), 1e-4)
        assertEquals(-20.0, checkNotNull(clipPeak20Dbfs(mixed)), 1e-4)
    }

    @Test fun silenceAfterRejectionCannotReplaceACompletedCommandReading() {
        val turns = WakeLogTurn<Any>()
        val first = Any()
        val second = Any()
        turns.start(ControlLease("a", ControlOwner.HANDS_FREE), first)
        assertSame(first, turns.captureReadout(false))
        assertSame(first, turns.captureReadout(true))
        assertNull(turns.captureReadout(false))
        assertSame(first, turns.captureReadout(true))
        assertNull(turns.captureReadout(false))
        turns.start(ControlLease("b", ControlOwner.HANDS_FREE), second)
        assertSame(second, turns.captureReadout(false))
    }
}
