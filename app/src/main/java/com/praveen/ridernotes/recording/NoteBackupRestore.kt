package com.praveen.ridernotes.recording

import com.praveen.ridernotes.common.DeviceStorage
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.ZipInputStream

internal object NoteBackupRestore {
    private val companionExtensions = setOf("json", "txt", "vtt", "srt")
    private val allowedExtensions = companionExtensions + SavedVoiceNoteRepository.audioExtensions

    data class Result(val notes: Int, val files: Int)

    fun stageZip(source: InputStream, staging: File) {
        ZipInputStream(source.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.substringAfterLast('/')
                val base = name.substringBeforeLast('.', "")
                val extension = name.substringAfterLast('.', "").lowercase()
                if (!entry.isDirectory && base.isNotBlank() && extension in allowedExtensions) {
                    DeviceStorage.writeAtomically(File(staging, "$base.$extension"), entry.size.takeIf { it >= 0L }) {
                        zip.copyTo(it)
                    }
                }
                zip.closeEntry()
            }
        }
    }

    fun install(staging: File, folder: File, evictedNotes: Set<String>): Result {
        val occupied = folder.listFiles().orEmpty()
            .filter { it.extension.lowercase() in allowedExtensions }
            .mapTo(evictedNotes.toMutableSet(), File::nameWithoutExtension)
        val notes = staging.listFiles().orEmpty().filter(File::isFile).groupBy(File::nameWithoutExtension)
        val written = mutableListOf<File>()
        var restoredNotes = 0

        try {
            for ((base, group) in notes) {
                val entries = group.associateBy(File::extension)
                val audio = SavedVoiceNoteRepository.audioExtensions.filter(entries::containsKey)
                if (audio.isEmpty()) continue
                val metadata = entries["json"]?.let { file ->
                    try {
                        JSONObject(file.readText())
                    } catch (_: JSONException) {
                        null
                    }
                }
                val oldAudioName = metadata?.optString("audioFile")
                val audioExtension = audio.firstOrNull { "$base.$it".equals(oldAudioName, ignoreCase = true) }
                    ?: audio.first()

                var restoredBase = base
                var copy = 2
                while (restoredBase in occupied) {
                    restoredBase = "${base}_imported_${copy++}"
                }
                occupied.add(restoredBase)
                val audioName = "$restoredBase.$audioExtension"

                if (metadata != null && metadata.has("audioFile") && oldAudioName != audioName) {
                    val remapped = metadata.put("audioFile", audioName).toString(2).toByteArray()
                    DeviceStorage.writeAtomically(entries.getValue("json"), remapped.size.toLong()) { it.write(remapped) }
                }
                for (extension in companionExtensions + audioExtension) {
                    val source = entries[extension] ?: continue
                    val target = File(folder, "$restoredBase.$extension")
                    Files.move(source.toPath(), target.toPath())
                    written.add(target)
                }
                restoredNotes += 1
            }
        } catch (error: Exception) {
            written.asReversed().forEach(File::delete)
            throw error
        }
        return Result(restoredNotes, written.size)
    }
}
