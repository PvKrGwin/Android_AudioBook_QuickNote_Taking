package com.praveen.ridernotes.voice

import com.praveen.ridernotes.recording.WakeReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class WakeTrajectoryProfileTest {
    private val id = "hey notes"
    private val vector = floatArrayOf(1f, 0f)
    private val short = WakeTrajectory(List(WakeTrajectory.MIN_FRAMES) { List(WakeTrajectory.WIDTH) { 0 } })
    private val long = WakeTrajectory(List(WakeTrajectory.MAX_FRAMES) { List(WakeTrajectory.WIDTH) { 255 } })

    private fun roundTrip(p: VoiceSignatureProfile) =
        VoiceSignatureProfileCodec.decode(VoiceSignatureProfileCodec.encode(p))

    @Test fun timingIsCollectedOnlyForPhoneWakeEnrollment() {
        for (phrase in VoiceSignatureCatalog.phrases) {
            assertEquals(phrase.isWake, phrase.collectsWakeTiming(VoiceSignatureRoute.PHONE, testing = false))
            assertTrue(!phrase.collectsWakeTiming(VoiceSignatureRoute.HEADSET, testing = false))
            for (route in VoiceSignatureRoute.entries) {
                assertTrue(!phrase.collectsWakeTiming(route, testing = true))
            }
        }
    }

    @Test fun previousObservationsAndPartialDraftsKeepTheirSpeakerChecks() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeUTF(VOICE_SIGNATURE_MODEL_ID)
            for (count in listOf(5, 1)) {
                out.writeInt(1)
                out.writeUTF(id)
                out.writeInt(count)
                repeat(count) {
                    out.writeInt(2)
                    out.writeFloat(1f)
                    out.writeFloat(0f)
                }
            }
            out.writeUTF("voice-observations-v1")
            for (count in listOf(5, 1)) {
                out.writeInt(1)
                out.writeUTF(id)
                out.writeInt(count)
                repeat(count) {
                    out.writeBoolean(true)
                    out.writeUTF("hey nuts")
                    out.writeBoolean(false)
                    out.writeBoolean(false)
                }
            }
        }
        var old = VoiceSignatureProfileCodec.decode(bytes.toByteArray())
        assertEquals("hey nuts", old.savedObservations.getValue(id).first().local)
        assertTrue(old.savedWakeTrajectories(id).isEmpty())
        repeat(4) { old = old.withSample(id, vector, VoiceSignatureObservation(trajectory = short)) }
        val mixed = roundTrip(old.saveCompleted())
        assertEquals(4, mixed.savedObservations.getValue(id).count { it.trajectory != null })
        assertTrue(mixed.savedWakeTrajectories(id).isEmpty())
        assertTrue(VoiceSignatureMatch.verify(mixed, "hey_wake", id, vector, 65).accepted)
    }

    @Test fun profilesKeepFiveSavedPatternsSeparateFromDraftsAndOutOfExports() {
        var p = VoiceSignatureProfile()
        repeat(5) { p = p.withSample(id, vector, VoiceSignatureObservation(trajectory = long)) }
        assertTrue(p.savedWakeTrajectories(id).isEmpty())
        val saved = roundTrip(p.saveCompleted().retry(id).withSample(id, vector, VoiceSignatureObservation(trajectory = short)))
        assertEquals(List(5) { long }, saved.saveCompleted().savedWakeTrajectories(id))
        assertEquals(short, saved.draftObservations.getValue(id).single().trajectory)
        assertTrue(saved.savedWakeTrajectories("panda notes").isEmpty())
        assertEquals(5, saved.refreshAll().savedWakeTrajectories(id).size)
        val without = saved.copy(savedObservations = emptyMap(), draftObservations = emptyMap())
        assertEquals(WakeReference.summarize { without }.toString(), WakeReference.summarize { saved }.toString())
    }

    @Test fun malformedOrMisplacedPatternsAreRejected() {
        fun enroll(pattern: WakeTrajectory, phrase: String = id) =
            VoiceSignatureProfile().withSample(phrase, vector, VoiceSignatureObservation(trajectory = pattern))
        assertTrue(runCatching { enroll(short, "pause") }.isFailure)
        assertTrue(runCatching { enroll(short.copy(frames = short.frames.drop(1))) }.isFailure)
        assertTrue(runCatching { enroll(long.copy(frames = long.frames + short.frames)) }.isFailure)
        assertTrue(runCatching { enroll(short.copy(frames = short.frames.map { it.drop(1) })) }.isFailure)
        assertTrue(runCatching { enroll(short.copy(frames = short.frames.map { it.map { 256 } })) }.isFailure)
        val bytes = VoiceSignatureProfileCodec.encode(enroll(short))
        val lengthIndex = bytes.size - short.frames.size * WakeTrajectory.WIDTH - 1
        assertTrue(runCatching { VoiceSignatureProfileCodec.decode(bytes.copyOf(bytes.size - 1)) }.isFailure)
        bytes[lengthIndex] = 1
        assertTrue(runCatching { VoiceSignatureProfileCodec.decode(bytes) }.isFailure)
    }
}
