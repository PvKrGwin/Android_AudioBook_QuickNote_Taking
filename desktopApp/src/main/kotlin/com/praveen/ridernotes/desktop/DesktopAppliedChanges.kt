package com.praveen.ridernotes.desktop

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

internal data class DesktopAppliedChange(
    val summary: DesktopChangeSummary,
    val recent: Boolean
)

internal class DesktopAppliedChanges(
    private val file: File = File(System.getProperty("user.home"), "RiderNotesPC/last-applied-changes.json")
) {
    fun afterAccept(
        previous: BackupSnapshot?,
        accepted: BackupSnapshot,
        current: DesktopAppliedChange?
    ): DesktopAppliedChange? {
        if (previous == null || sourcePath(previous) != sourcePath(accepted)) return read(accepted)
        if (revisionKey(previous) == revisionKey(accepted)) return current

        val changes = DesktopChangeSummaryBuilder.build(previous, accepted, includeNavigation = true)
        if (changes.isEmpty) {
            // A metadata-only sync can change the revision while the prior detail still applies.
            if (current?.recent == true) save(accepted, current)
            return current
        }
        return DesktopAppliedChange(changes, recent = true).also { save(accepted, it) }
    }

    fun read(snapshot: BackupSnapshot): DesktopAppliedChange? = runCatching {
        val json = JSONObject(file.readText())
        if (json.has("source") && json.getString("source") != sourcePath(snapshot)) return@runCatching null
        val summary = DesktopChangeSummary(readRows(json, "notes"), readRows(json, "topics"))
        if (summary.isEmpty) return@runCatching null
        DesktopAppliedChange(summary, json.optBoolean("recent") && json.optString("revision") == revisionKey(snapshot))
    }.getOrNull()

    fun save(snapshot: BackupSnapshot, change: DesktopAppliedChange) {
        runCatching {
            val json = JSONObject()
                .put("source", sourcePath(snapshot))
                .put("revision", revisionKey(snapshot))
                .put("recent", change.recent)
                .put("notes", encodeRows(change.summary.noteRows))
                .put("topics", encodeRows(change.summary.topicRows))
            val target = file.absoluteFile
            Files.createDirectories(target.parentFile.toPath())
            val staging = File.createTempFile("applied-", ".tmp", target.parentFile)
            try {
                staging.writeText(json.toString())
                try {
                    Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                staging.delete()
            }
        }
    }

    private fun readRows(json: JSONObject, key: String): List<DesktopPendingChangeRow> = buildList {
        val array = json.getJSONArray(key)
        for (index in 0 until array.length()) {
            val row = array.optJSONObject(index)
            if (row == null) {
                // Older versions saved display strings without a navigation target.
                add(DesktopPendingChangeRow("last-applied:$key:$index", array.getString(index)))
                continue
            }
            val target = when (row.optString("type")) {
                "note" -> runCatching {
                    DesktopPendingChangeTarget.Note(
                        row.getString("target"), DesktopPendingChangeTarget.NoteArea.valueOf(row.getString("area"))
                    )
                }.getOrNull()
                "point" -> DesktopPendingChangeTarget.TopicPoint(row.getString("target"))
                else -> null
            }
            add(DesktopPendingChangeRow(row.getString("id"), row.getString("label"), target))
        }
    }

    private fun encodeRows(rows: List<DesktopPendingChangeRow>): JSONArray = JSONArray(rows.map { row ->
        JSONObject().put("id", row.entityId).put("label", row.label).apply {
            when (val target = row.target) {
                is DesktopPendingChangeTarget.Note -> put("type", "note").put("target", target.noteId).put("area", target.area.name)
                is DesktopPendingChangeTarget.TopicPoint -> put("type", "point").put("target", target.placementId)
                null -> Unit
            }
        }
    })

    private fun sourcePath(snapshot: BackupSnapshot): String = snapshot.sourceZip.absoluteFile.normalize().path

    private fun revisionKey(snapshot: BackupSnapshot): String = snapshot.syncManifest?.revisionId
        ?: "zip:${snapshot.sourceZipLastModified}:${snapshot.sourceZipLength}"
}
