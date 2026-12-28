package com.praveen.ridernotes.recording

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.praveen.ridernotes.cloud.CloudDirectorySnapshot
import com.praveen.ridernotes.cloud.CloudFilePublication
import com.praveen.ridernotes.cloud.CloudSyncManager
import kotlinx.coroutines.CancellationException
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

/** Explicit operations only. The three destinations use the same ZIP writer.
 * Deletion is a separate, confirmed operation and never follows an export. */
internal object WakeLogExport {
    const val FOLDER = "RiderNotes-WakeLogs"
    const val STALE = "The wake log changed. Check your selection and try again."
    private const val MIME = "application/zip"
    data class Status(val busy: Boolean = false, val message: String = "")
    val status = MutableStateFlow(Status())
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private class StaleSelection : Exception()

    fun name(): String {
        val date = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return "WakeLog-" + date + "-" + UUID.randomUUID().toString().take(8) + ".zip"
    }

    @Synchronized private fun begin(message: String): Boolean {
        if (status.value.busy) return false
        status.value = Status(true, message)
        return true
    }

    private fun validate(selection: WakeLogSelection) {
        if (HandsFreeSession.state.value.isActive || !selection.current(WakeLogQueue.revision.value))
            throw StaleSelection()
    }

    private suspend fun export(
        app: Context, request: WakeZipRequest, failure: String,
        deliver: suspend (File, Int) -> String
    ) {
        if (!begin("Preparing ZIP for ${request.selection.ids.size} events…")) return
        var message = failure
        try {
            message = withContext(Dispatchers.IO) {
                val dir = File(app.cacheDir, "wake-exports")
                check(dir.isDirectory || dir.mkdirs())
                dir.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.delete() }
                val archive = File.createTempFile("wake-", ".tmp", dir)
                try {
                    val count = withContext(WakeLogQueue.dispatcher) {
                        validate(request.selection)
                        archive.outputStream().use { request.write(WakeLogQueue.files(app), it) }
                    }
                    check(count == request.selection.ids.size)
                    deliver(archive, count)
                } finally { archive.delete() }
            }
        } catch (_: StaleSelection) {
            message = STALE
        } catch (e: CancellationException) {
            message = "Export interrupted. Your local events are unchanged."
            throw e
        } catch (_: Exception) {
            message = failure
        } finally {
            status.value = Status(message = message)
        }
    }

    fun save(context: Context, request: WakeZipRequest, document: Uri) {
        val app = context.applicationContext
        worker.launch {
            export(app, request, "Could not verify the saved ZIP. Check the destination. Local events are unchanged.") { archive, count ->
                check(document.scheme == "content" && document.authority != app.packageName + ".files")
                val resolver = app.contentResolver
                copyWakeZip(archive,
                    write = { checkNotNull(resolver.openOutputStream(document, "wt")) },
                    read = { checkNotNull(resolver.openInputStream(document)) })
                val label = runCatching { DocumentFile.fromSingleUri(app, document)?.name }.getOrNull()
                "Saved and verified $count events · " + (label ?: "Selected document")
            }
        }
    }

    /** Called from a composable's coroutine scope. No background activity launch
     * and no reuse of the chooser when the user leaves this screen. */
    suspend fun share(context: Context, request: WakeZipRequest, open: (Intent) -> Unit) {
        val app = context.applicationContext
        export(app, request, "Could not share the ZIP. Try saving it to your phone. Local events are unchanged.") { archive, count ->
            val file = WakeShareCache.publish(app, archive, name())
            var opened = false
            try {
                val uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = MIME
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newUri(app.contentResolver, "Wake log", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                withContext(Dispatchers.Main.immediate) {
                    open(Intent.createChooser(send, "Share wake log ZIP"))
                    opened = true
                }
                "Opened sharing for $count events. Delivery depends on the app you choose."
            } finally {
                if (!opened) file.delete()
            }
        }
    }

    fun upload(context: Context, request: WakeZipRequest, customRoot: Uri? = null) {
        val app = context.applicationContext
        val parent = customRoot ?: CloudSyncManager.destinationUri(app)
        if (parent == null) {
            if (!status.value.busy) status.value = Status(message = "Choose an export folder or connect Cloud 1.")
            return
        }
        worker.launch {
            export(app, request, "Export could not be verified. Local events are still here. Check access, space and connectivity or choose another folder.") { archive, count ->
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
                val name = name()
                check(CloudDirectorySnapshot.query(app, folder.uri).file(name) == null)
                val source = CloudFilePublication.Source(name, MIME, archive.length()) { archive.inputStream() }
                CloudFilePublication.publish(app, folder, listOf(source)) {
                    if (customRoot == null) check(CloudSyncManager.destinationUri(app) == parent)
                }
                val location = if (customRoot == null) "Cloud 1" else "Selected folder"
                "Verified $count events · $location / $FOLDER / $name"
            }
        }
    }

    fun delete(context: Context, selection: WakeLogSelection) {
        val app = context.applicationContext
        if (!begin("Deleting ${selection.ids.size} local events…")) return
        worker.launch(WakeLogQueue.dispatcher) {
            val result = try {
                validate(selection)
                val count = WakeLogQueue.files(app).deleteSelected(selection.ids)
                selection.ids.forEach { WakeReviewNotice.dismiss(app, it) }
                if (WakeLogQueue.latest.value?.id?.let { it in selection.ids } == true) WakeLogQueue.latest.value = null
                if (WakeLogQueue.latestMissed.value?.id?.let { it in selection.ids } == true) WakeLogQueue.latestMissed.value = null
                WakeLogQueue.warning.value = null
                "Deleted $count local wake " + if (count == 1) "event." else "events."
            } catch (_: StaleSelection) {
                STALE
            } catch (_: Exception) {
                "Deletion could not be completed. Check the remaining events before retrying."
            } finally {
                WakeLogQueue.changed()
            }
            status.value = Status(message = result)
        }
    }
}
