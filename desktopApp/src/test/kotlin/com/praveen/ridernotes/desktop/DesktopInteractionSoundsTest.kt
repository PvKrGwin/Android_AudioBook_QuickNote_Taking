package com.praveen.ridernotes.desktop

import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopInteractionSoundsTest {
    @Test
    fun bundledSoundsDecodeAsShortPcmCuesWithoutAnAudioDevice() {
        val cues = mapOf(
            "ui_tap_tick.wav" to 100.0,
            "ui_delete_shatter.wav" to 250.0,
            "ui_sync_complete_chime.wav" to 600.0
        )
        for ((filename, maximumMillis) in cues) {
            val resource = assertNotNull(javaClass.getResource("/interaction-sounds/$filename"), filename)
            AudioSystem.getAudioInputStream(resource).use { audio ->
                assertEquals(AudioFormat.Encoding.PCM_SIGNED, audio.format.encoding, filename)
                val durationMillis = audio.frameLength * 1000.0 / audio.format.frameRate
                assertTrue(durationMillis > 0 && durationMillis <= maximumMillis, "$filename: $durationMillis ms")
                assertTrue(audio.readBytes().any { it != 0.toByte() }, filename)
            }
        }
    }
}
