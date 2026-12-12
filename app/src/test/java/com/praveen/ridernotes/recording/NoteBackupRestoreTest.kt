package com.praveen.ridernotes.recording

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NoteBackupRestoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun restoresM4aAndWavWithTheirSidecars() {
        val restored = temporary.newFolder()
        val backup = stage(
            "legacy.m4a" to "M4A audio",
            "legacy.json" to """{"audioFile":"legacy.m4a","title":"Legacy note"}""",
            "voice.wav" to "WAV audio",
            "voice.json" to """{"audioFile":"voice.wav","title":"Voice note"}""",
            "voice.txt" to "Transcript",
            "voice.vtt" to "WEBVTT",
            "orphan.txt" to "No audio"
        )

        assertEquals(NoteBackupRestore.Result(2, 6), NoteBackupRestore.install(backup, restored, emptySet()))
        assertEquals("M4A audio", File(restored, "legacy.m4a").readText())
        assertEquals("WAV audio", File(restored, "voice.wav").readText())
        assertEquals("voice.wav", JSONObject(File(restored, "voice.json").readText()).getString("audioFile"))
        assertEquals("Transcript", File(restored, "voice.txt").readText())
        assertEquals("WEBVTT", File(restored, "voice.vtt").readText())
        assertFalse(File(restored, "orphan.txt").exists())
    }

    @Test
    fun restoresToANewBaseWhenEitherFormatOrAnEvictedRecordingOccupiesTheName() {
        val restored = temporary.newFolder()
        File(restored, "voice.m4a").writeText("An existing M4A")
        File(restored, "voice.json").writeText("Existing metadata")
        val backup = stage(
            "voice.wav" to "Imported WAV",
            "voice.json" to """{"audioFile":"voice.wav","title":"Imported note"}""",
            "voice.srt" to "Subtitle sidecar"
        )

        assertEquals(NoteBackupRestore.Result(1, 3), NoteBackupRestore.install(backup, restored, setOf("voice_imported_2")))
        assertEquals("An existing M4A", File(restored, "voice.m4a").readText())
        assertEquals("Existing metadata", File(restored, "voice.json").readText())
        assertFalse(File(restored, "voice_imported_2.wav").exists())
        assertEquals("Imported WAV", File(restored, "voice_imported_3.wav").readText())
        assertEquals("Subtitle sidecar", File(restored, "voice_imported_3.srt").readText())
        val metadata = JSONObject(File(restored, "voice_imported_3.json").readText())
        assertEquals("voice_imported_3.wav", metadata.getString("audioFile"))
        assertEquals("Imported note", metadata.getString("title"))
    }

    private fun stage(vararg entries: Pair<String, String>): File {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        val staged = temporary.newFolder()
        NoteBackupRestore.stageZip(buffer.toByteArray().inputStream(), staged)
        return staged
    }
}
