package com.praveen.ridernotes.recording

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.praveen.ridernotes.cloud.CloudDirectorySnapshot
import com.praveen.ridernotes.cloud.CloudFilePublication
import com.praveen.ridernotes.cloud.CloudSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Explicit export only. Never creates a note revision, media link, mirror job
 * or WorkManager retry. A fresh ZIP keeps prior user exports intact. */
internal object WakeLogExport {
    const val FOLDER = "RiderNotes-WakeLogs"
    data class Status(val busy: Boolean = false, val message: String = "")
    val status = MutableStateFlow(Status())
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Synchronized fun start(context: Context, customRoot: Uri?, includeClips: Boolean) {
        if (status.value.busy) return
        val app = context.applicationContext
        // Resolve the destination selected at the time of confirmation, never
        // redirect a pending upload to a newly configured primary cloud.
        val parent = customRoot ?: CloudSyncManager.destinationUri(app)
        if (parent == null) {
            status.value = Status(message = "Choose an export folder or connect Cloud 1.")
            return
        }
        status.value = Status(true, "Preparing wake log…")
        worker.launch {
            var temp: File? = null
            val result = try {
                val dir = File(app.cacheDir, "wake-exports")
                check(dir.isDirectory || dir.mkdirs())
                dir.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.delete() }
                val archive = File.createTempFile("wake-", ".tmp", dir)
                temp = archive
                val count = withContext(WakeLogQueue.dispatcher) {
                    check(!HandsFreeSession.state.value.isActive)
                    val files = WakeLogQueue.files(app)
                    archive.outputStream().use { files.export(it, includeClips) }
                }
                status.value = Status(true, "Sending $count events and verifying the ZIP…")
                val root = checkNotNull(DocumentFile.fromTreeUri(app, parent))
                val matches = CloudDirectorySnapshot.query(app, root.uri).entries.filter { it.name == FOLDER }
                val folder = if (matches.isEmpty()) {
                    checkNotNull(root.createDirectory(FOLDER))
                } else {
                    check(matches.single().mimeType == DocumentsContract.Document.MIME_TYPE_DIR)
                    checkNotNull(root.findFile(FOLDER))
                }
                check(folder.isDirectory && folder.name == FOLDER && folder.uri != root.uri)
                val date = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val name = "WakeLog-" + date + "-" + UUID.randomUUID().toString().take(8) + ".zip"
                check(CloudDirectorySnapshot.query(app, folder.uri).file(name) == null)
                val source = CloudFilePublication.Source(name, "application/zip", archive.length()) {
                    archive.inputStream()
                }
                CloudFilePublication.publish(app, folder, listOf(source)) {
                    if (customRoot == null) check(CloudSyncManager.destinationUri(app) == parent)
                }
                val location = if (customRoot == null) "Cloud 1" else "Selected folder"
                "Verified $count events · $location / $FOLDER / $name"
            } catch (_: Exception) {
                "Export could not be verified. Local events are still here. Check access, space and connectivity or choose another folder."
            } finally { temp?.delete() }
            status.value = Status(message = result)
        }
    }
}
