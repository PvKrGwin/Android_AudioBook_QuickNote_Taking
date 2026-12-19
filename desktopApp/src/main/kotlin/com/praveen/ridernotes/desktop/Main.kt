package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.appearance.NoteGrouping
import com.praveen.ridernotes.appearance.ReadingTextScale
import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.common.LocalDialogScrollColumn
import com.praveen.ridernotes.common.DeviceStorageAlerts
import com.praveen.ridernotes.common.DeviceStorageDialog
import com.praveen.ridernotes.common.DeviceStorageWarning
import com.praveen.ridernotes.common.PendingDeviceNotice
import com.praveen.ridernotes.common.UploadMailOverlay
import com.praveen.ridernotes.common.UploadMailState
import com.praveen.ridernotes.common.uploadMailOrigin

import com.praveen.ridernotes.common.CloudStorageFailure
import com.praveen.ridernotes.common.TopicLink
import com.praveen.ridernotes.common.topic.TopicAttachmentFiles
import com.praveen.ridernotes.desktop.DesktopButton as Button
import com.praveen.ridernotes.desktop.DesktopCheckbox as Checkbox
import com.praveen.ridernotes.desktop.DesktopDropdownMenuItem as DropdownMenuItem
import com.praveen.ridernotes.desktop.DesktopOutlinedButton as OutlinedButton
import com.praveen.ridernotes.desktop.DesktopTextButton as TextButton

import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image as ComposeImage
import androidx.compose.foundation.background
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import com.praveen.ridernotes.common.ChangeDetails
import com.praveen.ridernotes.common.ChangeDetailRows
import com.praveen.ridernotes.common.MediaStorageDialog
import com.praveen.ridernotes.desktop.DesktopPendingChangeTarget.NoteArea
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import com.praveen.ridernotes.common.TranscriptEditor
import com.praveen.ridernotes.common.TranscriptEdits
import org.json.JSONObject
import java.awt.Desktop
import java.awt.Frame
import java.awt.Image
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.imageio.ImageIO
import javax.swing.ImageIcon
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.SwingConstants
import javax.swing.filechooser.FileNameExtensionFilter

internal enum class DesktopCloudDestination(val label: String) {
    PRIMARY("Cloud 1 (primary)"),
    SECONDARY("Cloud 2 (secondary mirror)")
}

fun main() = application {
    var windowVisible by remember { mutableStateOf(true) }
    var mediaNoteRequest by remember { mutableStateOf(0) }
    var trayAvailable by remember { mutableStateOf(false) }
    var globalHotkeyAvailable by remember { mutableStateOf(false) }
    val tray = remember {
        DesktopTrayController(
            onOpen = { windowVisible = true },
            onAddMediaNote = {
                windowVisible = true
                mediaNoteRequest += 1
            },
            onExit = ::exitApplication
        )
    }
    DisposableEffect(Unit) {
        trayAvailable = runCatching { tray.install() }.getOrDefault(false)
        onDispose { tray.close() }
    }
    val globalHotkey = remember {
        WindowsGlobalHotkey {
            windowVisible = true
            mediaNoteRequest += 1
        }
    }
    DisposableEffect(Unit) {
        globalHotkeyAvailable = runCatching { globalHotkey.install() }.getOrDefault(false)
        onDispose { globalHotkey.close() }
    }
    val appIcon = remember {
        requireNotNull(object {}.javaClass.getResourceAsStream("/rider_notes_logo.png")).use {
            ImageIO.read(it)
        }
    }
    val windowState = rememberWindowState()
    val uploadMail = remember { UploadMailState() }
    // Cancel even while the tray-hidden window has stopped drawing frames.
    if (!windowVisible || windowState.isMinimized) SideEffect { uploadMail.cancel() }
    Window(
        onCloseRequest = {
            if (trayAvailable) windowVisible = false else exitApplication()
        },
        visible = windowVisible,
        state = windowState,
        title = "Rider Notes PC"
    ) {
        LaunchedEffect(windowVisible, mediaNoteRequest) {
            if (windowVisible && mediaNoteRequest > 0) {
                // Showing a hidden Compose window does not necessarily activate it on
                // Windows. Restore it first, then briefly use always-on-top while
                // requesting focus so a global-hotkey note appears above the current
                // media application instead of silently opening behind it.
                window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
                window.isAlwaysOnTop = true
                window.toFront()
                window.requestFocus()
                window.isAlwaysOnTop = false
            }
        }
        LaunchedEffect(window, appIcon) {
            // AWT safely decodes this icon for the title bar/taskbar. Using Compose's
            // painterResource here caused Skia to reject the same packaged artwork.
            window.iconImage = appIcon
        }
        DesktopAppearance {
            CompositionLocalProvider(LocalDialogScrollColumn provides { label, modifier, arrangement, body ->
                DesktopScrollColumn(label, modifier, verticalArrangement = arrangement, content = body)
            }) {
                Box(Modifier.fillMaxSize()) {
                    RiderNotesDesktopApp(mediaNoteRequest, tray, appIcon, globalHotkeyAvailable, uploadMail) {
                        windowVisible && !windowState.isMinimized
                    }
                    UploadMailOverlay(uploadMail, Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
private fun RiderNotesDesktopApp(
    externalMediaNoteRequest: Int,
    tray: DesktopTrayController,
    appIcon: BufferedImage,
    globalHotkeyAvailable: Boolean,
    uploadMail: UploadMailState,
    windowIsVisible: () -> Boolean
) {
    val readingPreferences = LocalPcReading.current
    var showAppearance by remember { mutableStateOf(false) }
    var showInteractionSettings by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var showHeaderMenu by remember { mutableStateOf(false) }
    if (showAppearance) PcAppearanceDialog { showAppearance = false }
    if (showInteractionSettings) DesktopInteractionSettingsDialog { showInteractionSettings = false }
    var snapshot by remember { mutableStateOf<BackupSnapshot?>(null) }
    var baseSnapshot by remember { mutableStateOf<BackupSnapshot?>(null) }
    var status by remember { mutableStateOf("Open RiderNotes_Full_Backup.zip to begin.") }
    var lowBattery by remember { mutableStateOf(DesktopBattery.lowPercent()) }
    val appDataRoot = remember { File(System.getProperty("user.home"), "RiderNotesPC") }
    val tempRoot = remember { File(System.getProperty("java.io.tmpdir")) }
    fun storageIsLow() = DeviceStorage.almostFull(appDataRoot) || DeviceStorage.almostFull(tempRoot) ||
        snapshot?.extractedRoot?.let(DeviceStorage::almostFull) == true
    var lowDeviceStorage by remember { mutableStateOf(storageIsLow()) }
    LaunchedEffect(Unit) {
        while (true) {
            lowBattery = DesktopBattery.lowPercent()
            lowDeviceStorage = storageIsLow()
            delay(3_000)
        }
    }
    var selectedTab by remember { mutableStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var requestedNote by remember { mutableStateOf<DesktopNoteJump?>(null) }
    var requestedTopicPointId by remember { mutableStateOf<String?>(null) }
    var showBackupStatus by remember { mutableStateOf(false) }
    var showCloudSyncReminder by remember { mutableStateOf(true) }
    var dirty by remember { mutableStateOf(false) }
    var localChangedAt by remember { mutableStateOf<Long?>(null) }
    var syncSucceeded by remember { mutableStateOf(false) }
    if (dirty || !syncSucceeded) SideEffect { uploadMail.cancel() }
    var undoReturnsDirty by remember { mutableStateOf(false) }
    var undoReturnsSecondaryOnly by remember { mutableStateOf(false) }
    val pendingChanges = remember { DesktopPendingChanges() }
    val appliedChanges = remember { DesktopAppliedChanges() }
    var lastAppliedChanges by remember { mutableStateOf<DesktopAppliedChange?>(null) }
    var showReceivedChanges by remember { mutableStateOf(false) }
    var showSyncPrompt by remember { mutableStateOf(false) }
    var showPendingChanges by remember { mutableStateOf(false) }
    var showLastApplied by remember { mutableStateOf(false) }
    val mediaScope = rememberCoroutineScope()
    var showMediaStorage by remember { mutableStateOf(false) }
    var showRecordingResend by remember { mutableStateOf(false) }
    var recordingToResend by remember { mutableStateOf("") }
    var recordingResendStatus by remember { mutableStateOf<String?>(null) }
    var showCloudDownloadVerification by remember { mutableStateOf(false) }
    var storageSettings by remember { mutableStateOf(DesktopMediaStorage.settings()) }
    var storageStatus by remember { mutableStateOf("No cleanup has run.") }
    var storageBusy by remember { mutableStateOf(false) }
    var storageStats by remember { mutableStateOf(emptyList<String>()) }
    var lastCleanupDate by remember { mutableStateOf<LocalDate?>(null) }
    var retryCleanupAt by remember { mutableStateOf(0L) }
    var showMediaNoteDialog by remember { mutableStateOf(false) }
    var mediaDraft by remember { mutableStateOf<CapturedMedia?>(null) }
    var mediaNoteText by remember { mutableStateOf("") }
    var mediaTitle by remember { mutableStateOf("") }
    var mediaSource by remember { mutableStateOf("") }
    var mediaAuthor by remember { mutableStateOf("") }
    var mediaModule by remember { mutableStateOf("") }
    var mediaChapter by remember { mutableStateOf("") }
    var mediaPosition by remember { mutableStateOf("") }
    var mediaSourceUrl by remember { mutableStateOf("") }
    val noteRecorder = remember { DesktopAudioRecorder() }
    var recordingMediaNote by remember { mutableStateOf(false) }
    var capturedAudio by remember { mutableStateOf<File?>(null) }
    var pendingTopicRecordings by remember { mutableStateOf(emptyMap<String, Pair<String, File>>()) }
    var mediaNoteError by remember { mutableStateOf<String?>(null) }
    var lastSavedNoteLocation by remember { mutableStateOf<String?>(null) }
    var deferredMediaNoteRequest by remember { mutableStateOf(false) }
    var syncObservation by remember { mutableStateOf<DesktopSyncObservation?>(null) }
    var showCloudChangeDialog by remember { mutableStateOf(false) }
    val revisionNotifications = remember { DesktopRevisionNotificationGate() }
    var showOfflineEditWarning by remember { mutableStateOf(false) }
    var pendingOfflineSnapshot by remember { mutableStateOf<BackupSnapshot?>(null) }
    var offlineEditAcknowledged by remember { mutableStateOf(false) }
    var startupEnabled by remember { mutableStateOf(WindowsStartupManager.isEnabled()) }
    var secondaryZipPath by remember {
        mutableStateOf(DesktopDeviceIdentity.secondaryBackupPath())
    }
    var automaticCloud2MirrorEnabled by remember {
        mutableStateOf(DesktopDeviceIdentity.automaticCloud2MirrorEnabled())
    }
    var primaryUploadStatus by remember {
        mutableStateOf(DesktopDeviceIdentity.primaryCloudStatus())
    }
    var secondaryUploadStatus by remember {
        mutableStateOf(DesktopDeviceIdentity.secondaryCloudStatus())
    }
    fun fullCloudNames() = listOf("Cloud 1" to primaryUploadStatus, "Cloud 2" to secondaryUploadStatus)
        .filter { (_, upload) -> upload.state == DesktopDestinationSyncState.STORAGE_FULL }
        .joinToString(" and ") { (label, _) -> label }
    val fullClouds = fullCloudNames()
    var secondaryRetryOnly by remember { mutableStateOf(false) }
    val pendingDeviceSignals = remember { DesktopPendingDeviceSignals() }
    var otherDeviceNotices by remember(snapshot?.sourceZip?.absolutePath) {
        mutableStateOf(emptyList<PendingDeviceNotice>())
    }
    var otherDeviceStatuses by remember(snapshot?.sourceZip?.absolutePath) {
        mutableStateOf(emptyList<PendingDeviceNotice>())
    }
    var showDeviceStatuses by remember { mutableStateOf(false) }
    var deviceStatusClock by remember { mutableStateOf(System.currentTimeMillis()) }
    var pendingCloudZip by remember {
        mutableStateOf<Pair<DesktopCloudDestination, File>?>(null)
    }
    var showRestoreSourceDialog by remember { mutableStateOf(false) }
    var pendingRestoreSource by remember { mutableStateOf<DesktopCloudDestination?>(null) }
    val audioPlayer = remember { DesktopAudioPlayer() }
    DisposableEffect(audioPlayer) { onDispose { audioPlayer.close() } }
    DisposableEffect(noteRecorder) { onDispose { noteRecorder.stop() } }
    val cloudWriteLocked = syncObservation?.health == DesktopSyncHealth.NEW_CLOUD_VERSION
    SideEffect { DesktopWriteGate.readOnly = cloudWriteLocked }
    DisposableEffect(Unit) { onDispose { DesktopWriteGate.readOnly = false } }

    fun rememberAppliedCloud(previous: BackupSnapshot?, accepted: BackupSnapshot) {
        val applied = appliedChanges.afterAccept(previous, accepted, lastAppliedChanges)
        if (applied !== lastAppliedChanges) showReceivedChanges = false
        lastAppliedChanges = applied
    }

    fun dismissReceivedChanges(current: BackupSnapshot) {
        val recent = lastAppliedChanges?.takeIf { it.recent } ?: return
        val history = recent.copy(recent = false)
        appliedChanges.save(current, history)
        lastAppliedChanges = history
        showReceivedChanges = false
    }

    fun navigateToChange(target: DesktopPendingChangeTarget) {
        searchQuery = ""
        showPendingChanges = false
        showReceivedChanges = false
        when (target) {
            is DesktopPendingChangeTarget.Note -> {
                requestedTopicPointId = null
                requestedNote = DesktopNoteJump(target.noteId, target.area)
                selectedTab = 0
            }
            is DesktopPendingChangeTarget.TopicPoint -> {
                requestedNote = null
                requestedTopicPointId = target.placementId
                selectedTab = 1
            }
        }
    }

    fun runStorageCleanup() {
        val starting = snapshot ?: return
        if (storageBusy || !storageSettings.enabled) return
        val fullDestinations = fullCloudNames()
        if (DesktopBattery.lowPercent() != null || fullDestinations.isNotEmpty()) {
            storageStatus = if (fullDestinations.isNotEmpty()) {
                "$fullDestinations storage is full. Free space and retry sync before cleanup."
            } else "Cleanup paused for low battery. Local copies are safe."
            retryCleanupAt = System.currentTimeMillis() + 60_000
            return
        }
        if (DesktopWriteGate.readOnly) {
            storageStatus = "Review the newer cloud version to continue. Local copies are safe."
            retryCleanupAt = System.currentTimeMillis() + 60_000
            return
        }
        if (dirty || pendingOfflineSnapshot != null) {
            storageStatus = "Upload pending changes before freeing up media. Local copies are safe."
            return
        }
        storageBusy = true
        mediaScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    DesktopMediaStorage.cleanup(
                        starting,
                        mayRemove = {
                            storageSettings.enabled && snapshot?.extractedRoot == starting.extractedRoot && !dirty &&
                                pendingOfflineSnapshot == null && fullCloudNames().isEmpty() &&
                                !DesktopWriteGate.readOnly && DesktopBattery.lowPercent() == null
                        },
                        activeFile = { audioPlayer.state.file.takeIf { audioPlayer.state.playing } },
                        status = { storageStatus = it }
                    )
                }
            }
            if (result.getOrDefault(false)) lastCleanupDate = LocalDate.now()
            else retryCleanupAt = System.currentTimeMillis() + 60_000
            result.exceptionOrNull()?.let { storageStatus = it.message ?: "Cleanup paused. Local copies are safe." }
            if (snapshot === starting) snapshot = BackupImporter.reload(starting)
            storageBusy = false
        }
    }

    LaunchedEffect(storageSettings.enabled, storageSettings.dailyTime) {
        while (true) {
            val playback = audioPlayer.state
            withContext(Dispatchers.IO) { DesktopMediaStorage.pruneCache(playback.file.takeIf { playback.playing }) }
            if (storageSettings.enabled && !dirty && lastCleanupDate != LocalDate.now() &&
                LocalTime.now() >= storageSettings.dailyTime && System.currentTimeMillis() >= retryCleanupAt) {
                runStorageCleanup()
            }
            delay(60_000)
        }
    }
    LaunchedEffect(showMediaStorage) {
        if (!showMediaStorage) return@LaunchedEffect
        while (true) {
            val current = snapshot
            storageStats = if (current == null) emptyList() else withContext(Dispatchers.IO) {
                DesktopMediaStorage.statistics(current)
            }
            delay(2_000)
        }
    }
    if (showMediaStorage) {
        MediaStorageDialog(
            settings = storageSettings,
            statistics = storageStats,
            status = storageStatus,
            busy = storageBusy,
            unmeteredLabel = "Unmetered connections only",
            anyNetworkLabel = "Any connection",
            onSave = {
                storageSettings = it
                DesktopMediaStorage.saveSettings(it)
                if (it.enabled) runStorageCleanup() else storageStatus = "Automatic cleanup is off."
            },
            onRun = ::runStorageCleanup,
            onDownloadAll = {
                snapshot?.let { current ->
                    storageBusy = true
                    mediaScope.launch {
                        withContext(Dispatchers.IO) {
                            runCatching { DesktopMediaStorage.restoreAll(current) { storageStatus = it } }
                        }.onFailure {
                            DeviceStorageAlerts.report(it)
                            storageStatus = it.message ?: "Download paused. Try again to continue."
                        }
                        if (snapshot === current) snapshot = BackupImporter.reload(current)
                        storageBusy = false
                    }
                }
            },
            onDismiss = { showMediaStorage = false },
            onVerifyCloudDownload = { showCloudDownloadVerification = true },
            scrollSecondaryActions = true
        )
    }
    if (showCloudDownloadVerification) {
        DesktopFormDialog(
            onDismissRequest = { showCloudDownloadVerification = false },
            title = { Text("Verify a Cloud 1 download") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val cloudFolder = snapshot?.sourceZip?.absoluteFile?.parentFile?.name ?: "Rider Notes"
                    Text("In Google Drive on the web, download the $cloudFolder folder as a ZIP and save it to Downloads.")
                    Text("Choose that browser download here. Rider Notes checks its contents against Cloud 1 before freeing eligible local media.")
                    TextButton(onClick = { openUrl("https://drive.google.com/") }) { Text("Open Google Drive") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showCloudDownloadVerification = false
                    val current = snapshot ?: return@TextButton
                    val chooser = JFileChooser(File(System.getProperty("user.home"), "Downloads")).apply {
                        dialogTitle = "Choose the ZIP downloaded from Google Drive"
                        fileFilter = javax.swing.filechooser.FileNameExtensionFilter("ZIP archive", "zip")
                    }
                    if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return@TextButton
                    val download = chooser.selectedFile
                    storageBusy = true
                    storageStatus = "Verifying the Cloud 1 download…"
                    mediaScope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { DesktopMediaStorage.verifyCloud1Download(current, download) }
                        }
                        storageBusy = false
                        result.onSuccess {
                            storageStatus = it
                            if (snapshot === current && storageSettings.enabled) runStorageCleanup()
                        }.onFailure { storageStatus = it.message ?: "The Cloud 1 download could not be verified." }
                    }
                }) { Text("Choose downloaded ZIP…") }
            },
            dismissButton = { TextButton(onClick = { showCloudDownloadVerification = false }) { Text("Cancel") } }
        )
    }

    if (showRecordingResend) {
        val primaryZip = snapshot?.sourceZip ?: DesktopDeviceIdentity.lastBackupPath()?.let(::File)
        val fileName = recordingToResend.trim()
        DesktopFormDialog(
            onDismissRequest = { if (!storageBusy) showRecordingResend = false },
            title = { Text("Resend a cloud file") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter the original filename shown in the Android sync error (audio, JSON, transcript or attachment). If a name is ambiguous, enter its relative path. Only an exact checksum-matching copy is resent; the cloud revision is not changed.")
                    OutlinedTextField(
                        value = recordingToResend,
                        onValueChange = { recordingToResend = it; recordingResendStatus = null },
                        enabled = !storageBusy,
                        label = { Text("File name or relative path") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    recordingResendStatus?.let { Text(it) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !storageBusy && primaryZip != null &&
                        fileName.isNotBlank() && !fileName.contains('\n') && !fileName.contains('\r'),
                    onClick = {
                        val zip = primaryZip ?: return@TextButton
                        val currentRoot = snapshot?.extractedRoot
                        val secondaryZip = secondaryZipPath?.let(::File)
                        storageBusy = true
                        recordingResendStatus = "Checking the PC copy and resending the file…"
                        mediaScope.launch {
                            try {
                                recordingResendStatus = withContext(Dispatchers.IO) {
                                    val roots = listOfNotNull(currentRoot).asSequence() +
                                        BackupImporter.importsDirectory().listFiles().orEmpty()
                                            .asSequence().filter(File::isDirectory)
                                    runCatching {
                                        DesktopDeltaCloudTransport.resendPublishedObject(
                                            zip, secondaryZip, fileName, roots
                                        )
                                    }.getOrElse { CloudStorageFailure.message(it) }
                                }
                            } finally {
                                storageBusy = false
                            }
                        }
                    }
                ) { Text("Resend file") }
            },
            dismissButton = {
                TextButton(enabled = !storageBusy, onClick = { showRecordingResend = false }) { Text("Close") }
            }
        )
    }

    fun loadBackup(zip: File, discardPending: Boolean = false): Boolean {
        val previous = baseSnapshot
        var loaded = false
        runCatching { BackupImporter.import(zip) }
            .onSuccess {
                loaded = true
                audioPlayer.stop()
                snapshot = it
                baseSnapshot = runCatching { BackupImporter.import(zip) }.getOrDefault(it)
                rememberAppliedCloud(previous, it)
                selectedTab = 0
                secondaryRetryOnly = secondaryZipPath != null && (
                    secondaryUploadStatus.state.failed ||
                        secondaryUploadStatus.state == DesktopDestinationSyncState.PENDING
                    )
                dirty = secondaryRetryOnly
                localChangedAt = null
                syncSucceeded = false
                undoReturnsDirty = false
                undoReturnsSecondaryOnly = false
                DesktopUndoStore.clear()
                offlineEditAcknowledged = false
                showCloudChangeDialog = false
                showSyncPrompt = false
                showMediaNoteDialog = false
                syncObservation = DesktopSyncMonitor.inspect(it)
                revisionNotifications.acknowledge(it.syncManifest?.revisionId)
                DesktopDeviceIdentity.rememberBackupPath(zip.absolutePath)
                status = "Loaded ${it.notes.size} notes and ${it.groups.size} topic folders from ${zip.name}"
                if (discardPending) {
                    runCatching { pendingChanges.clear(zip) }.onFailure { error ->
                        status = "Cloud copy loaded, but the previous pending marker could not be cleared: ${error.message}"
                    }
                }
            }
            .onFailure { error ->
                DeviceStorageAlerts.report(error)
                status = "Import failed: ${error.message ?: error.javaClass.simpleName}"
            }
        return loaded
    }

    fun loadCloudOneAndMirror(zip: File, discardPending: Boolean = false) {
        if (!loadBackup(zip, discardPending)) return
        val accepted = snapshot ?: return
        DesktopDeviceIdentity.rememberPrimaryCloudStatus(
            DesktopDestinationSyncState.COMPLETED,
            "Accepted the current Cloud 1 revision; verify the provider client reports Up to date"
        )
        primaryUploadStatus = DesktopDeviceIdentity.primaryCloudStatus()
        if (secondaryZipPath.isNullOrBlank()) return
        if (!automaticCloud2MirrorEnabled) {
            secondaryRetryOnly = false
            dirty = false
            localChangedAt = null
            status = "Cloud 1 loaded. Automatic Cloud 2 mirroring is off; Cloud 2 remains independently managed."
            return
        }
        if (DesktopBattery.lowPercent() != null) {
            dirty = true
            secondaryRetryOnly = true
            syncSucceeded = false
            if (secondaryUploadStatus.state != DesktopDestinationSyncState.STORAGE_FULL) {
                DesktopDeviceIdentity.rememberSecondaryCloudStatus(
                    DesktopDestinationSyncState.FAILED,
                    "Mirror paused for low battery. Connect a charger, then retry."
                )
                secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
            }
            status = "Cloud 1 loaded. Connect a charger to update Cloud 2."
            return
        }

        DesktopDeviceIdentity.rememberSecondaryCloudStatus(
            DesktopDestinationSyncState.SYNCING,
            "Comparing Cloud 2 with the accepted Cloud 1 revision…"
        )
        secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
        runCatching { BackupPublisher.mirrorSecondaryFromPrimary(accepted) }
            .onSuccess { result ->
                val mirrored = result.snapshot
                snapshot = mirrored
                baseSnapshot = runCatching {
                    BackupImporter.import(mirrored.sourceZip)
                }.getOrDefault(mirrored)
                dirty = result.secondaryError != null
                secondaryRetryOnly = result.secondaryError != null
                localChangedAt = if (dirty) System.currentTimeMillis() else null
                syncSucceeded = result.secondaryError == null
                if (result.secondaryError == null && result.secondaryMirrored) {
                    DesktopDeviceIdentity.rememberSecondaryCloudStatus(
                        DesktopDestinationSyncState.COMPLETED,
                        if (result.secondaryRepaired) {
                            "Cloud 2 deviation repaired from the accepted Cloud 1 revision; " +
                                "verify the provider client reports Up to date"
                        } else {
                            "Cloud 2 matches the accepted Cloud 1 revision; " +
                                "verify the provider client reports Up to date"
                        }
                    )
                } else {
                    DesktopDeviceIdentity.rememberSecondaryCloudStatus(
                        desktopUploadFailureState(result.secondaryStorageFull),
                        result.secondaryError ?: "Cloud 2 mirror was not written"
                    )
                }
                secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
                if (result.secondaryError != null) showBackupStatus = true
                status = when {
                    result.secondaryStorageFull -> "Cloud 2 storage is full. ${CloudStorageFailure.resolution}"
                    result.secondaryError != null ->
                        "Cloud 1 was loaded, but Cloud 2 mirror failed: ${result.secondaryError}"
                    result.secondaryRepaired ->
                        "Cloud 1 was loaded and its newer revision repaired Cloud 2; " +
                            "verify both provider clients report Up to date"
                    else ->
                        "Cloud 1 was loaded and Cloud 2 already matches it; " +
                            "verify both provider clients report Up to date"
                }
                revisionNotifications.acknowledge(mirrored.syncManifest?.revisionId)
                syncObservation = DesktopSyncMonitor.inspect(mirrored)
                tray.notify(
                    if (result.secondaryError == null) {
                        "Rider Notes cloud mirror checked"
                    } else {
                        "Rider Notes Cloud 2 incomplete"
                    },
                    status
                )
            }
            .onFailure { error ->
                val message = CloudStorageFailure.message(error)
                dirty = true
                secondaryRetryOnly = true
                localChangedAt = System.currentTimeMillis()
                syncSucceeded = false
                DesktopDeviceIdentity.rememberSecondaryCloudStatus(
                    desktopUploadFailureState(CloudStorageFailure.isQuotaExceeded(error)),
                    message
                )
                secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
                showBackupStatus = true
                status = "Cloud 1 was loaded and remains authoritative, but Cloud 2 could not be checked: $message"
                tray.notify("Rider Notes Cloud 2 incomplete", status)
            }
    }

    fun openBackup(zip: File) {
        val sameBackup = DesktopDeviceIdentity.lastBackupPath()?.let(::File)?.absoluteFile == zip.absoluteFile
        val saved = runCatching { pendingChanges.recover(zip) }.getOrElse { error ->
            status = "Pending PC changes could not be reopened: ${error.message}. The local files were kept."
            showBackupStatus = true
            return
        }
        if (saved == null) {
            if (zip.isFile) loadCloudOneAndMirror(zip)
            return
        }

        audioPlayer.stop()
        snapshot = saved.working
        baseSnapshot = saved.base
        lastAppliedChanges = appliedChanges.read(saved.working)
        showReceivedChanges = false
        selectedTab = 0
        dirty = true
        secondaryRetryOnly = false
        localChangedAt = saved.changedAt
        syncSucceeded = false
        undoReturnsDirty = false
        undoReturnsSecondaryOnly = false
        DesktopUndoStore.clear()
        offlineEditAcknowledged = false
        pendingOfflineSnapshot = null
        showOfflineEditWarning = false
        showMediaNoteDialog = false
        DesktopDeviceIdentity.rememberBackupPath(zip.absolutePath)
        if (!sameBackup || !primaryUploadStatus.state.failed) {
            val interrupted = sameBackup && primaryUploadStatus.state == DesktopDestinationSyncState.SYNCING
            DesktopDeviceIdentity.rememberPrimaryCloudStatus(
                if (interrupted) DesktopDestinationSyncState.FAILED else DesktopDestinationSyncState.PENDING,
                if (interrupted) "An interrupted upload will be retried from the recovered PC changes"
                else "Recovered local PC changes are waiting for Sync now"
            )
        }
        primaryUploadStatus = DesktopDeviceIdentity.primaryCloudStatus()
        if (secondaryZipPath != null && (!sameBackup || !secondaryUploadStatus.state.failed)) {
            DesktopDeviceIdentity.rememberSecondaryCloudStatus(
                DesktopDestinationSyncState.PENDING, "Waiting for recovered PC changes to sync to Cloud 1"
            )
            secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
        }
        val observation = DesktopSyncMonitor.inspect(saved.working)
        syncObservation = observation
        showCloudChangeDialog = observation.health == DesktopSyncHealth.NEW_CLOUD_VERSION
        showSyncPrompt = observation.health == DesktopSyncHealth.CURRENT
        status = if (showCloudChangeDialog) {
            "Unsynced PC changes recovered. Review the newer cloud version before syncing."
        } else {
            "Unsynced PC changes recovered — Sync now is recommended"
        }
    }

    fun rememberPending(working: BackupSnapshot, changedAt: Long): String? =
        runCatching { pendingChanges.remember(working, baseSnapshot, changedAt) }
            .exceptionOrNull()?.let { "Could not save restart recovery: ${it.message ?: it.javaClass.simpleName}" }

    fun restoreUndo(current: BackupSnapshot, discardOfflineEdit: Boolean = false) {
        runCatching { DesktopUndoStore.restore(current) }.onSuccess { restored ->
            val working = restored.copy(
                syncManifest = current.syncManifest,
                sourceZipLastModified = current.sourceZipLastModified,
                sourceZipLength = current.sourceZipLength
            )
            snapshot = working
            if (!discardOfflineEdit) dismissReceivedChanges(working)
            dirty = undoReturnsDirty
            secondaryRetryOnly = undoReturnsSecondaryOnly
            syncSucceeded = false
            localChangedAt = if (dirty) localChangedAt ?: System.currentTimeMillis() else null
            val persistenceError = if (dirty && !secondaryRetryOnly) {
                rememberPending(working, requireNotNull(localChangedAt))
            } else {
                runCatching { pendingChanges.clear(working.sourceZip) }.exceptionOrNull()?.message
            }
            pendingOfflineSnapshot = null
            showOfflineEditWarning = false
            val action = if (discardOfflineEdit) "Offline edit discarded" else "Previous edit undone"
            status = persistenceError ?: if (dirty) {
                "$action — earlier changes still need Sync now"
            } else {
                "$action — no local changes remain"
            }
        }.onFailure { status = "Could not restore the previous local copy: ${it.message}" }
    }

    fun commitChanges(updated: BackupSnapshot, promptToSync: Boolean) {
        if (DesktopWriteGate.readOnly) {
            showCloudChangeDialog = true
            status = "Read-only until the newer Cloud 1 revision is resolved"
            return
        }
        val previous = snapshot ?: return
        if (updated === previous) return
        val working = updated.copy(
            syncManifest = previous.syncManifest,
            sourceZipLastModified = previous.sourceZipLastModified,
            sourceZipLength = previous.sourceZipLength
        )
        val changedAt = System.currentTimeMillis()
        undoReturnsDirty = dirty
        undoReturnsSecondaryOnly = secondaryRetryOnly
        secondaryRetryOnly = false
        syncSucceeded = false
        val persistenceError = rememberPending(working, changedAt)
        if (!primaryUploadStatus.state.failed) {
            DesktopDeviceIdentity.rememberPrimaryCloudStatus(
                DesktopDestinationSyncState.PENDING,
                "Local PC changes are waiting for Sync now"
            )
            primaryUploadStatus = DesktopDeviceIdentity.primaryCloudStatus()
        }
        if (secondaryZipPath != null && !secondaryUploadStatus.state.failed) {
            DesktopDeviceIdentity.rememberSecondaryCloudStatus(
                DesktopDestinationSyncState.PENDING,
                "Local PC changes are waiting for Sync now"
            )
            secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
        }
        // Re-check at the exact moment an edit is committed. The background watcher is useful
        // for passive viewing, but this closes the small gap between two polling cycles.
        val immediateObservation = DesktopSyncMonitor.inspect(previous)
        syncObservation = immediateObservation
        if (DesktopSyncMonitor.isOnline() &&
            immediateObservation.health == DesktopSyncHealth.NEW_CLOUD_VERSION
        ) {
            snapshot = working
            dismissReceivedChanges(working)
            dirty = true
            localChangedAt = changedAt
            showCloudChangeDialog = true
            status = persistenceError ?: "A newer Drive version was found before this edit was synchronized"
            return
        }
        val health = immediateObservation.health
        if (!offlineEditAcknowledged &&
            (health == DesktopSyncHealth.OFFLINE_UNVERIFIED || health == DesktopSyncHealth.DRIVE_UNVERIFIED)
        ) {
            pendingOfflineSnapshot = working
            if (persistenceError != null) status = persistenceError
            showOfflineEditWarning = true
            return
        }
        snapshot = working
        dismissReceivedChanges(working)
        dirty = true
        localChangedAt = changedAt
        status = persistenceError ?: "Local changes are ready — Sync now is recommended"
        if (promptToSync) showSyncPrompt = true
    }

    fun markChanged(updated: BackupSnapshot) = commitChanges(updated, promptToSync = true)

    fun publishNow(
        forceAgainstRemote: SyncManifest? = null,
        reviewedCloudVersion: Boolean = false,
        backgroundRetry: Boolean = false
    ) {
        val current = snapshot ?: return
        if (DesktopBattery.lowPercent() != null) {
            status = "Sync paused for low battery. Your changes are saved locally. Connect a charger, then retry."
            if (!backgroundRetry) tray.notify("Rider Notes low battery", status)
            return
        }
        if (!reviewedCloudVersion) {
            val observation = DesktopSyncMonitor.inspect(current)
            syncObservation = observation
            if (observation.health == DesktopSyncHealth.NEW_CLOUD_VERSION) {
                showSyncPrompt = false
                showCloudChangeDialog = true
                return
            }
        }
        val retryingSecondaryOnly = secondaryRetryOnly && forceAgainstRemote == null
        val disconnected = when {
            !current.sourceZip.isFile -> "Reconnect the backup folder to sync."
            !DesktopSyncMonitor.isOnline() -> "The PC is offline. Reconnect to sync."
            else -> null
        }
        if (disconnected != null) {
            if (retryingSecondaryOnly) {
                if (secondaryUploadStatus.state != DesktopDestinationSyncState.STORAGE_FULL) {
                    DesktopDeviceIdentity.rememberSecondaryCloudStatus(DesktopDestinationSyncState.FAILED, disconnected)
                    secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
                }
            } else if (primaryUploadStatus.state != DesktopDestinationSyncState.STORAGE_FULL) {
                DesktopDeviceIdentity.rememberPrimaryCloudStatus(DesktopDestinationSyncState.FAILED, disconnected)
                primaryUploadStatus = DesktopDeviceIdentity.primaryCloudStatus()
            }
            showBackupStatus = true
            status = "$disconnected Your local changes are still available."
            return
        }
        DesktopDeviceIdentity.rememberPrimaryCloudStatus(
            if (retryingSecondaryOnly) {
                DesktopDestinationSyncState.COMPLETED
            } else {
                DesktopDestinationSyncState.SYNCING
            },
            if (retryingSecondaryOnly) {
                "Cloud 1 is already current; rebuilding Cloud 2 from it"
            } else {
                "Writing Cloud 1 synchronized folder…"
            }
        )
        primaryUploadStatus = DesktopDeviceIdentity.primaryCloudStatus()
        runCatching {
            BackupPublisher.publishDetailed(
                snapshot = current,
                forceAgainstRemote = forceAgainstRemote,
                secondaryOnly = retryingSecondaryOnly
            )
        }
            .onSuccess { result ->
                val published = result.snapshot
                val markerError = runCatching { pendingChanges.clear(current.sourceZip) }.exceptionOrNull()
                snapshot = published
                lastAppliedChanges?.takeIf { it.recent }?.let { appliedChanges.save(published, it) }
                baseSnapshot = runCatching {
                    BackupImporter.import(published.sourceZip)
                }.getOrDefault(published)
                dirty = result.secondaryError != null
                secondaryRetryOnly = result.secondaryError != null
                localChangedAt = if (dirty) System.currentTimeMillis() else null
                syncSucceeded = result.secondaryError == null
                undoReturnsDirty = false
                undoReturnsSecondaryOnly = false
                DesktopUndoStore.clear()
                showSyncPrompt = false
                showCloudChangeDialog = false
                revisionNotifications.acknowledge(published.syncManifest?.revisionId)
                DesktopDeviceIdentity.rememberPrimaryCloudStatus(
                    DesktopDestinationSyncState.COMPLETED,
                    if (!result.primaryUpdated) {
                        "Cloud 1 remained current while Cloud 2 was retried"
                    } else {
                        "Local Cloud 1 folder updated; verify the provider client reports Up to date"
                    }
                )
                primaryUploadStatus = DesktopDeviceIdentity.primaryCloudStatus()
                if (secondaryZipPath != null) {
                    if (result.secondaryError == null && result.secondaryMirrored) {
                        DesktopDeviceIdentity.rememberSecondaryCloudStatus(
                            DesktopDestinationSyncState.COMPLETED,
                            if (result.secondaryRepaired) {
                                "Deviation repaired from Cloud 1; verify the provider client reports Up to date"
                            } else {
                                "Local Cloud 2 folder updated; verify the provider client reports Up to date"
                            }
                        )
                    } else {
                        DesktopDeviceIdentity.rememberSecondaryCloudStatus(
                            desktopUploadFailureState(result.secondaryStorageFull),
                            result.secondaryError ?: "Cloud 2 mirror was not written"
                        )
                    }
                    secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
                }
                if (result.secondaryError != null) showBackupStatus = true
                status = when {
                    result.secondaryStorageFull -> "Cloud 2 storage is full. ${CloudStorageFailure.resolution}"
                    !result.primaryUpdated && result.secondaryError != null ->
                        "Cloud 1 remains current, but Cloud 2 repair failed: ${result.secondaryError}"
                    result.secondaryError != null ->
                        "Cloud 1 updated, but Cloud 2 mirror failed: ${result.secondaryError}"
                    secondaryZipPath != null && result.secondaryRepaired ->
                        "Cloud 2 was behind or incomplete and was repaired from Cloud 1; " +
                            "verify both provider clients report Up to date"
                    secondaryZipPath != null && result.secondaryMirrored ->
                        "Cloud 1 and Cloud 2 updated by ${DesktopDeviceIdentity.name()} at " +
                            formatTime(System.currentTimeMillis())
                    else ->
                        "Cloud delta updated by ${DesktopDeviceIdentity.name()} at " +
                            formatTime(System.currentTimeMillis())
                }
                if (markerError != null) {
                    status += ". The old pending marker could not be cleared: ${markerError.message}"
                }
                syncObservation = DesktopSyncMonitor.inspect(published)
                if (!backgroundRetry || result.secondaryError == null || result.primaryUpdated) {
                    tray.notify(
                        if (result.secondaryError == null) "Rider Notes cloud folder updated"
                        else "Rider Notes sync incomplete",
                        status
                    )
                }
                if (syncSucceeded && markerError == null) {
                    DesktopInteractionSounds.playSyncComplete()
                    // A cloud load can also turn the button green. Only a publish earns a flight.
                    val uploaded = if (secondaryZipPath == null) result.primaryUpdated else result.secondaryMirrored
                    if (uploaded && !dirty && windowIsVisible()) {
                        uploadMail.show()
                    }
                }
                if (deferredMediaNoteRequest) {
                    deferredMediaNoteRequest = false
                    showMediaNoteDialog = true
                    status = "Cloud conflict resolved — continue the note for the paused media"
                }
            }
            .onFailure { error ->
                val storageFull = CloudStorageFailure.isQuotaExceeded(error)
                if (retryingSecondaryOnly) {
                    DesktopDeviceIdentity.rememberSecondaryCloudStatus(
                        desktopUploadFailureState(storageFull), CloudStorageFailure.message(error)
                    )
                    secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
                } else {
                    DesktopDeviceIdentity.rememberPrimaryCloudStatus(
                        desktopUploadFailureState(storageFull), CloudStorageFailure.message(error)
                    )
                    primaryUploadStatus = DesktopDeviceIdentity.primaryCloudStatus()
                    if (secondaryZipPath != null && !secondaryUploadStatus.state.failed) {
                        DesktopDeviceIdentity.rememberSecondaryCloudStatus(
                            DesktopDestinationSyncState.PENDING,
                            "Waiting for Cloud 1 to complete"
                        )
                        secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
                    }
                }
                showBackupStatus = true
                status = when {
                    retryingSecondaryOnly && storageFull -> "Cloud 2 storage is full. ${CloudStorageFailure.resolution}"
                    storageFull -> "Cloud 1 storage is full. ${CloudStorageFailure.resolution}"
                    retryingSecondaryOnly -> "Cloud 2 could not be updated: ${CloudStorageFailure.message(error)}"
                    else -> "Sync stopped safely: ${CloudStorageFailure.message(error)}"
                }
                if (!backgroundRetry) tray.notify("Rider Notes sync incomplete", status)
            }
    }


    fun configureCloudZip(destination: DesktopCloudDestination, file: File) {
        val absolute = file.absoluteFile
        val otherPath = when (destination) {
            DesktopCloudDestination.PRIMARY -> secondaryZipPath
            DesktopCloudDestination.SECONDARY -> snapshot?.sourceZip?.absolutePath
                ?: DesktopDeviceIdentity.lastBackupPath()
        }
        val duplicatesOtherCloud = runCatching {
            otherPath?.let(::File)?.canonicalFile?.parentFile == absolute.canonicalFile.parentFile
        }.getOrDefault(false)
        if (duplicatesOtherCloud) {
            status = "Cloud 1 and Cloud 2 must use separate folders."
            return
        }
        if (destination == DesktopCloudDestination.SECONDARY) {
            DesktopDeviceIdentity.rememberSecondaryBackupPath(absolute.path)
            secondaryZipPath = absolute.path
            if (snapshot != null) {
                secondaryRetryOnly = !dirty && snapshot?.syncManifest != null
                dirty = true
                localChangedAt = System.currentTimeMillis()
                syncSucceeded = false
            }
            DesktopDeviceIdentity.rememberSecondaryCloudStatus(
                DesktopDestinationSyncState.PENDING,
                "Initial mirror upload required"
            )
            secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
        } else {
            DesktopDeviceIdentity.rememberPrimaryCloudStatus(
                DesktopDestinationSyncState.PENDING,
                "Cloud 1 selected; write status not yet verified"
            )
            primaryUploadStatus = DesktopDeviceIdentity.primaryCloudStatus()
        }
        if (absolute.isFile && runCatching { BackupImporter.import(absolute) }.isSuccess) {
            pendingCloudZip = destination to absolute
        } else if (destination == DesktopCloudDestination.PRIMARY) {
            status = "The selected Cloud 1 ZIP is not a valid Rider Notes full backup."
        } else {
            status = "Cloud 2 mirror location saved. It will be created during the next Sync now."
        }
    }

    fun replaceLocalFrom(destination: DesktopCloudDestination) {
        val primary = snapshot?.sourceZip?.absoluteFile
            ?: DesktopDeviceIdentity.lastBackupPath()?.let(::File)?.absoluteFile
        when (destination) {
            DesktopCloudDestination.PRIMARY -> {
                if (primary?.isFile == true) loadCloudOneAndMirror(primary, discardPending = true)
                else status = "Cloud 1 does not contain RiderNotes_Full_Backup.zip yet."
            }
            DesktopCloudDestination.SECONDARY -> {
                val secondary = secondaryZipPath?.let(::File)?.absoluteFile
                when {
                    secondary?.isFile != true ->
                        status = "Cloud 2 does not contain RiderNotes_Full_Backup.zip yet."
                    primary == null ->
                        status = "Choose Cloud 1 first, then restore the Cloud 2 copy into it."
                    else -> runCatching {
                        replacePrimaryBackup(primary, secondary)
                        loadBackup(primary, discardPending = true)
                        status = "Local copy replaced from Cloud 2. Cloud 1 remains the active source."
                    }.onFailure {
                        status = "Cloud 2 restore failed safely: ${it.message ?: it.javaClass.simpleName}"
                    }
                }
            }
        }
    }

    fun requestMediaNote() {
        if (showMediaNoteDialog) return
        if (deferredMediaNoteRequest) {
            showCloudChangeDialog = true
            status = "The paused media-note request is still waiting for cloud resolution"
            return
        }
        val captured = WindowsMediaBridge.captureAndPause()?.let {
            DesktopMediaClassifier.resolve(it, snapshot?.notes.orEmpty())
        }
        mediaDraft = captured
        mediaTitle = captured?.title.orEmpty()
        mediaSource = captured?.sourceApp.orEmpty()
        mediaAuthor = captured?.author.orEmpty()
        mediaModule = captured?.module.orEmpty()
        mediaChapter = captured?.chapter.orEmpty()
        mediaPosition = captured?.playbackPositionMs?.let(::formatPositionInput).orEmpty()
        mediaSourceUrl = captured?.sourceUrl.orEmpty()
        val immediateObservation = snapshot?.let(DesktopSyncMonitor::inspect)
        if (DesktopSyncMonitor.isOnline() &&
            immediateObservation?.health == DesktopSyncHealth.NEW_CLOUD_VERSION
        ) {
            syncObservation = immediateObservation
            deferredMediaNoteRequest = true
            showCloudChangeDialog = true
            status = "Media paused — resolve the newer cloud version, then this note will resume"
            return
        }
        showMediaNoteDialog = true
    }

    fun finishMediaRecording() {
        val result = noteRecorder.stop()
        recordingMediaNote = false
        result.audio?.let { audio ->
            capturedAudio?.takeIf { it != audio }?.delete()
            capturedAudio = audio
        }
        mediaNoteError = result.notice()
    }

    fun holdMediaDraft() {
        if (!showMediaNoteDialog) return
        if (recordingMediaNote) finishMediaRecording()
        deferredMediaNoteRequest = true
        showMediaNoteDialog = false
    }

    fun closeMediaNote() {
        val stopped = noteRecorder.stop()
        stopped.audio?.delete()
        recordingMediaNote = false
        capturedAudio?.delete()
        capturedAudio = null
        mediaNoteError = null
        mediaNoteText = ""
        showMediaNoteDialog = false
        val source = mediaDraft
        mediaDraft = null
        if (source?.pausedSessionTitle != null) {
            mediaScope.launch { withContext(Dispatchers.IO) { WindowsMediaBridge.resumePausedMedia(source) } }
        }
    }

    fun saveMediaNote() {
        val current = snapshot ?: return
        if (cloudWriteLocked || recordingMediaNote) return
        val beforeSave = DesktopSyncMonitor.inspect(current)
        if (beforeSave.health == DesktopSyncHealth.NEW_CLOUD_VERSION) {
            syncObservation = beforeSave
            holdMediaDraft()
            showCloudChangeDialog = true
            return
        }
        val audio = capturedAudio
        val media = CapturedMedia(
            sourceApp = mediaSource.ifBlank { if (audio == null) "Windows media" else "Standalone" },
            sourcePackage = mediaDraft?.sourcePackage,
            title = mediaTitle.ifBlank { if (audio == null) "Typed media note" else "Voice note" },
            author = mediaAuthor.takeIf(String::isNotBlank),
            module = mediaModule.takeIf(String::isNotBlank),
            chapter = mediaChapter.takeIf(String::isNotBlank),
            sourceUrl = mediaSourceUrl.trim().takeIf(String::isNotBlank),
            playbackPositionMs = parsePositionInput(mediaPosition)
        )
        runCatching {
            val knownIds = current.notes.mapTo(mutableSetOf()) { it.id }
            val updated = if (audio == null) BackupEditor.addTypedMediaNote(current, media, mediaNoteText)
            else BackupEditor.addRecordedMediaNote(current, media, audio, mediaNoteText)
            val note = updated.notes.singleOrNull { it.id !in knownIds }
                ?: error("The new note could not be found.")
            markChanged(updated)
            val savedToWorkingCopy = snapshot?.notes?.any { it.id == note.id } == true
            val awaitingOfflineConfirmation = pendingOfflineSnapshot?.notes?.any { it.id == note.id } == true
            if (!savedToWorkingCopy && !awaitingOfflineConfirmation) {
                mediaNoteError = audio?.let { "$status Audio is still at ${it.absolutePath}" } ?: status
                return@runCatching
            }
            if (audio != null && status.startsWith("Could not save restart recovery")) {
                // Keep the original in case the working copy cannot be reopened after a restart.
                capturedAudio = null
                status += " Original audio is still at ${audio.absolutePath}"
            }
            lastSavedNoteLocation = "${note.sourceApp} › ${note.title}"
            if (snapshot?.notes?.any { it.id == note.id } == true && dirty && !showCloudChangeDialog &&
                !status.startsWith("Could not save restart recovery")
            ) {
                status = "Saved locally in ${lastSavedNoteLocation}. Sync now is recommended."
            }
            searchQuery = ""
            requestedTopicPointId = null
            requestedNote = DesktopNoteJump(note.id)
            selectedTab = 0
            closeMediaNote()
        }.onFailure {
            DeviceStorageAlerts.report(it)
            val problem = it.message ?: "Could not save this note."
            mediaNoteError = audio?.let { "$problem Audio is still at ${it.absolutePath}" } ?: problem
        }
    }

    LaunchedEffect(recordingMediaNote) {
        while (recordingMediaNote) {
            if (noteRecorder.shouldStop()) {
                finishMediaRecording()
                break
            }
            delay(500)
        }
    }

    LaunchedEffect(Unit) {
        DesktopDeviceIdentity.lastBackupPath()
            ?.let { File(it) }
            ?.let(::openBackup)
    }

    LaunchedEffect(externalMediaNoteRequest) {
        if (externalMediaNoteRequest > 0) requestMediaNote()
    }

    LaunchedEffect(snapshot?.sourceZip?.absolutePath) {
        val retries = DesktopSyncRetry()
        while (true) {
            delay(4_000)
            val current = snapshot ?: continue
            val observation = DesktopSyncMonitor.inspect(current)
            syncObservation = observation
            val revisionKey = DesktopRevisionNotificationGate.revisionKey(observation, current)
            if (revisionNotifications.shouldNotify(observation.health, revisionKey)) {
                holdMediaDraft()
                showCloudChangeDialog = true
                tray.notify("New Rider Notes backup", observation.message)
            }
            val retryDestination = when {
                !dirty -> null
                !secondaryRetryOnly && primaryUploadStatus.state.failed -> DesktopCloudDestination.PRIMARY
                secondaryRetryOnly && secondaryZipPath != null && automaticCloud2MirrorEnabled &&
                    secondaryUploadStatus.state.failed -> DesktopCloudDestination.SECONDARY
                else -> null
            }
            val canRetry = observation.health != DesktopSyncHealth.OFFLINE_UNVERIFIED &&
                observation.health != DesktopSyncHealth.NEW_CLOUD_VERSION && current.sourceZip.isFile &&
                !showCloudChangeDialog && !showOfflineEditWarning && !showMediaNoteDialog &&
                !recordingMediaNote && !storageBusy && DesktopBattery.lowPercent() == null
            if (retries.ready(retryDestination, canRetry, System.nanoTime() / 1_000_000L)) {
                publishNow(backgroundRetry = true)
                continue
            }
            if (observation.health != DesktopSyncHealth.OFFLINE_UNVERIFIED && !storageBusy) {
                val secondary = secondaryZipPath?.let(::File)
                val repaired = withContext(Dispatchers.IO) {
                    runCatching {
                        val roots = sequence {
                            yield(current.extractedRoot)
                            yieldAll(BackupImporter.importsDirectory().listFiles().orEmpty().filter(File::isDirectory))
                        }
                        val modern = DesktopDeltaCloudTransport.processRepairRequests(current.sourceZip, secondary, roots)
                        val legacy = DesktopDeltaCloudTransport.processRepairRequest(current.sourceZip, secondary, roots)
                        (modern + listOfNotNull(legacy)).joinToString("\n").takeIf { it.isNotBlank() }
                    }.getOrNull()
                }
                if (repaired != null) {
                    if (!dirty) status = repaired
                    tray.notify("Rider Notes cloud repair", repaired)
                }
            }
        }
    }

    // Advisory exchange runs independently of the actual revision watcher and write gate.
    LaunchedEffect(snapshot?.sourceZip?.absolutePath) {
        while (true) {
            val current = snapshot ?: break
            val pendingLocal = (dirty && !secondaryRetryOnly) || pendingOfflineSnapshot != null
            val mirrorEnabled = automaticCloud2MirrorEnabled
            val secondary = secondaryZipPath?.let(::File)
            val localState = PendingDeviceNotice.statusFor(
                localPending = pendingLocal,
                uploading = primaryUploadStatus.state == DesktopDestinationSyncState.SYNCING ||
                    secondaryUploadStatus.state == DesktopDestinationSyncState.SYNCING,
                storageFull = primaryUploadStatus.state == DesktopDestinationSyncState.STORAGE_FULL ||
                    (secondary != null && secondaryRetryOnly &&
                        secondaryUploadStatus.state == DesktopDestinationSyncState.STORAGE_FULL),
                mirrorPending = secondary != null && secondaryRetryOnly,
                uploadFailed = pendingLocal && primaryUploadStatus.state == DesktopDestinationSyncState.FAILED
            )
            val report = withContext(Dispatchers.IO) {
                runCatching {
                    pendingDeviceSignals.exchange(current.sourceZip, pendingLocal, secondary, mirrorEnabled, localState)
                }.getOrNull()
            }
            if (report != null) {
                otherDeviceNotices = report.notices
                otherDeviceStatuses = report.devices
                deviceStatusClock = System.currentTimeMillis()
                report.newEpisodes.forEach { notice ->
                    runCatching {
                        tray.notify(
                            "Rider Notes — changes on another device",
                            "${notice.displayName}: ${notice.statusLabel()}. You can continue editing."
                        )
                    }
                }
            }
            delay(4_000)
        }
    }

    pendingCloudZip?.let { (destination, file) ->
        DesktopFormDialog(
            onDismissRequest = { pendingCloudZip = null },
            title = { Text("Existing Rider Notes backup found") },
            text = {
                Text(
                    "${destination.label} already contains ${file.name}. " +
                        "Download and use it as the starting copy on this PC?"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingCloudZip = null
                    if (destination == DesktopCloudDestination.PRIMARY) {
                        openBackup(file)
                    } else {
                        pendingRestoreSource = DesktopCloudDestination.SECONDARY
                    }
                }) { Text("Yes, use cloud copy") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingCloudZip = null
                    status = if (destination == DesktopCloudDestination.PRIMARY) {
                        "Cloud 1 was not changed; the current local copy remains active."
                    } else {
                        "Cloud 2 saved without replacing the current local copy."
                    }
                }) { Text("No") }
            }
        )
    }

    if (showRestoreSourceDialog) {
        DesktopFormDialog(
            onDismissRequest = { showRestoreSourceDialog = false },
            title = { Text("Replace entire local copy") },
            text = { Text("Which cloud copy should replace the local Rider Notes data?") },
            confirmButton = {
                Column {
                    TextButton(
                        enabled = DesktopDeviceIdentity.lastBackupPath()?.let(::File)?.isFile == true,
                        onClick = {
                            showRestoreSourceDialog = false
                            pendingRestoreSource = DesktopCloudDestination.PRIMARY
                        }
                    ) { Text("Cloud 1") }
                    TextButton(
                        enabled = secondaryZipPath?.let(::File)?.isFile == true,
                        onClick = {
                            showRestoreSourceDialog = false
                            pendingRestoreSource = DesktopCloudDestination.SECONDARY
                        }
                    ) { Text("Cloud 2") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreSourceDialog = false }) { Text("Cancel") }
            }
        )
    }

    pendingRestoreSource?.let { destination ->
        DesktopFormDialog(
            onDismissRequest = { pendingRestoreSource = null },
            title = { Text("Confirm full replacement") },
            text = {
                Text(
                    "Replace the complete local working copy with ${destination.label}? " +
                        "Unsynchronized local edits will be discarded. A safety copy of the current ZIP " +
                        "is retained before Cloud 2 overwrites Cloud 1."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRestoreSource = null
                    replaceLocalFrom(destination)
                }) { Text("Yes, replace local") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestoreSource = null }) { Text("No") }
            }
        )
    }

    if (showOfflineEditWarning) {
        DesktopFormDialog(
            onDismissRequest = {},
            title = { Text("Cloud version cannot be verified") },
            text = {
                Text(
                    "This PC appears offline, or the Drive revision marker is unavailable. " +
                        "You can keep editing, but another device may have newer changes."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    offlineEditAcknowledged = true
                    snapshot = pendingOfflineSnapshot
                    pendingOfflineSnapshot?.let(::dismissReceivedChanges)
                    pendingOfflineSnapshot = null
                    dirty = true
                    val changedAt = System.currentTimeMillis()
                    localChangedAt = changedAt
                    showOfflineEditWarning = false
                    status = snapshot?.let { rememberPending(it, changedAt) }
                        ?: "Offline changes are pending — verify Drive before syncing"
                }) { Text("Continue editing") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingOfflineSnapshot?.let { restoreUndo(it, discardOfflineEdit = true) }
                }) { Text("Discard this edit") }
            }
        )
    }

    if (showCloudChangeDialog) {
        val hasLocalChanges = dirty && !secondaryRetryOnly
        val observation = syncObservation
        val localRevision = snapshot?.syncManifest
        val localDevice = if (hasLocalChanges) DesktopDeviceIdentity.name()
            else localRevision?.deviceName ?: DesktopDeviceIdentity.name()
        val localTime = localChangedAt?.takeIf { hasLocalChanges } ?: localRevision?.modifiedAtEpochMs
        val cloudRevision = observation?.remoteRevision
        var showIncoming by remember(cloudRevision?.revisionId) { mutableStateOf(false) }
        var incoming by remember(cloudRevision?.revisionId) { mutableStateOf<DesktopChangeSummary?>(null) }
        var incomingError by remember(cloudRevision?.revisionId) { mutableStateOf<String?>(null) }
        LaunchedEffect(showIncoming, cloudRevision?.revisionId) {
            val base = baseSnapshot ?: return@LaunchedEffect
            if (!showIncoming) return@LaunchedEffect
            incomingError = null
            withContext(Dispatchers.IO) {
                runCatching {
                    val cloud = BackupImporter.import(base.sourceZip)
                    try {
                        check(cloudRevision == null || cloud.syncManifest?.revisionId == cloudRevision.revisionId) {
                            "The cloud version changed while loading the preview."
                        }
                        DesktopChangeSummaryBuilder.build(base, cloud)
                    } finally {
                        cloud.extractedRoot.deleteRecursively()
                    }
                }
            }.onSuccess { incoming = it }.onFailure { incomingError = it.message ?: "Preview unavailable." }
        }
        DesktopFormDialog(
            onDismissRequest = {
                if (!deferredMediaNoteRequest) {
                    revisionNotifications.acknowledge(
                        observation?.let { current ->
                            snapshot?.let { DesktopRevisionNotificationGate.revisionKey(current, it) }
                        }
                    )
                    showCloudChangeDialog = false
                }
            },
            title = { Text("A newer cloud version is available") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "PC copy: $localDevice · " +
                            (localTime?.let(::formatTime) ?: "timestamp unavailable")
                    )
                    Text(
                        cloudRevision?.let {
                            "Cloud copy: ${it.deviceName} · ${formatTime(it.modifiedAtEpochMs)}"
                        } ?: "Cloud copy: timestamp unavailable",
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (hasLocalChanges && baseSnapshot != null) {
                            "This PC and the cloud both contain changes. Merge both is recommended and keeps independently created notes and Topic points."
                        } else if (hasLocalChanges) {
                            "Your local changes were recovered. The original comparison copy is unavailable. You can explicitly choose which version to use."
                        } else {
                            "${observation?.message.orEmpty()}. Reload it before continuing so this PC shows the latest notes."
                        }
                    )
                    if (deferredMediaNoteRequest) {
                        Text(
                            "The media-note request is paused. It will reopen automatically after " +
                                "you resolve this cloud version.",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    TextButton(onClick = { showIncoming = !showIncoming }) {
                        Text(if (showIncoming) "Hide incoming changes" else "View incoming changes")
                    }
                    if (showIncoming) {
                        incoming?.let { ChangeDetailRows(it.notes, it.topics) }
                            ?: Text(incomingError ?: "Loading change details…")
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !hasLocalChanges || baseSnapshot != null, onClick = {
                    val current = snapshot
                    val base = baseSnapshot
                    if (hasLocalChanges && current != null && base != null) {
                        runCatching {
                            val cloud = BackupImporter.import(current.sourceZip)
                            check(cloudRevision == null || cloud.syncManifest?.revisionId == cloudRevision.revisionId) {
                                "The cloud changed again. Review the latest version before merging."
                            }
                            val cloudBase = BackupImporter.import(current.sourceZip)
                            check(cloudBase.syncManifest?.revisionId == cloud.syncManifest?.revisionId &&
                                cloudBase.sourceZipLastModified == cloud.sourceZipLastModified &&
                                cloudBase.sourceZipLength == cloud.sourceZipLength) {
                                "The cloud changed again while opening the comparison copy."
                            }
                            BackupMerger.keepBoth(base, current, cloud) to cloudBase
                        }.onSuccess { (merged, cloudBase) ->
                            snapshot = merged
                            baseSnapshot = cloudBase
                            rememberAppliedCloud(current, merged)
                            dirty = true
                            val changedAt = localChangedAt ?: System.currentTimeMillis()
                            localChangedAt = changedAt
                            rememberPending(merged, changedAt)?.let { status = it }
                            showCloudChangeDialog = false
                            publishNow(observation?.remoteRevision, reviewedCloudVersion = true)
                        }.onFailure { status = "Merge stopped safely: ${it.message}" }
                    } else {
                        current?.sourceZip?.takeIf(File::isFile)?.let { loadCloudOneAndMirror(it) }
                        showCloudChangeDialog = false
                        if (deferredMediaNoteRequest) {
                            deferredMediaNoteRequest = false
                            showMediaNoteDialog = true
                            status = "Cloud copy loaded — continue the note for the paused media"
                        }
                    }
                }) { Text(if (hasLocalChanges) "Merge both (recommended)" else "Reload cloud version") }
            },
            dismissButton = {
                Row {
                    if (hasLocalChanges) {
                        TextButton(onClick = {
                            snapshot?.sourceZip?.takeIf(File::isFile)?.let { loadCloudOneAndMirror(it, discardPending = true) }
                            showCloudChangeDialog = false
                            if (deferredMediaNoteRequest) {
                                deferredMediaNoteRequest = false
                                showMediaNoteDialog = true
                                status = "Cloud copy loaded — continue the note for the paused media"
                            }
                        }) { Text("Use cloud") }
                        TextButton(onClick = {
                            showCloudChangeDialog = false
                            publishNow(observation?.remoteRevision, reviewedCloudVersion = true)
                        }) { Text("Keep PC as base") }
                    } else if (!deferredMediaNoteRequest) {
                        TextButton(onClick = {
                            revisionNotifications.acknowledge(
                                observation?.let { current ->
                                    snapshot?.let {
                                        DesktopRevisionNotificationGate.revisionKey(current, it)
                                    }
                                }
                            )
                            showCloudChangeDialog = false
                        }) { Text("Later") }
                    }
                }
            }
        )
    }

    if (showLastApplied) {
        val last = lastAppliedChanges?.summary
        AlertDialog(onDismissRequest = { showLastApplied = false },
            title = { Text("Last applied cloud update") },
            text = { if (last == null) Text("No update has been recorded yet.") else ChangeDetails(last.notes, last.topics) },
            confirmButton = { TextButton(onClick = { showLastApplied = false }) { Text("Close") } })
    }

    if (showCloudSyncReminder) {
        DesktopFormDialog(
            onDismissRequest = { showCloudSyncReminder = false },
            title = { Text("Before opening a cloud backup") },
            text = {
                Text(
                    "Ensure that all recent phone changes have been successfully synchronized. " +
                        "Rider Notes PC needs the recovery ZIP together with its delta index and " +
                        "objects; the ZIP alone may be an older checkpoint."
                )
            },
            confirmButton = {
                TextButton(onClick = { showCloudSyncReminder = false }) {
                    Text("I understand")
                }
            }
        )
    }

    if (showSyncPrompt && dirty) {
        DesktopFormDialog(
            onDismissRequest = { showSyncPrompt = false },
            title = { Text("Sync these changes?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    lastSavedNoteLocation?.let { Text("Saved locally in $it", fontWeight = FontWeight.SemiBold) }
                    Text("Sync new and changed files to your Google Drive for Desktop folder.")
                }
            },
            confirmButton = { TextButton(onClick = { publishNow() }) { Text("Sync now") } },
            dismissButton = { TextButton(onClick = { showSyncPrompt = false }) { Text("Later") } }
        )
    }

    if (showMediaNoteDialog) {
        var showMediaDetails by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!recordingMediaNote && capturedAudio == null) closeMediaNote() },
            title = { Text("Add media note") },
            text = {
                DesktopScrollColumn(
                    label = "Media note scrollbar",
                    modifier = Modifier.heightIn(max = 510.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    mediaNoteError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (cloudWriteLocked) Text("Resolve the newer cloud version to save. Your draft is still here.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = !cloudWriteLocked || recordingMediaNote, playSound = false, onClick = {
                            if (recordingMediaNote) {
                                finishMediaRecording()
                                Toolkit.getDefaultToolkit().beep()
                            } else {
                                runCatching {
                                    noteRecorder.start(topic = false) { Toolkit.getDefaultToolkit().beep() }
                                }.onSuccess {
                                    recordingMediaNote = true
                                    mediaNoteError = null
                                }.onFailure {
                                    DeviceStorageAlerts.report(it)
                                    mediaNoteError = it.message ?: "Microphone unavailable."
                                }
                            }
                        }) {
                            Text(if (recordingMediaNote) "Stop recording" else if (capturedAudio != null) "Record again" else "Record audio")
                        }
                    }
                    if (recordingMediaNote) Text("Recording microphone…", color = MaterialTheme.colorScheme.error)
                    if (capturedAudio != null && !recordingMediaNote) Text("Audio captured. Save note to add it to your Notes.")
                    OutlinedTextField(mediaTitle, { mediaTitle = it }, Modifier.fillMaxWidth(),
                        label = { Text("Book, course or video title") })
                    OutlinedTextField(mediaNoteText, { mediaNoteText = it }, Modifier.fillMaxWidth(),
                        label = { Text(if (capturedAudio == null) "Your note" else "Written note (optional)") },
                        minLines = 2)
                    val capturedContext = listOf(mediaSource, mediaPosition).filter(String::isNotBlank).joinToString(" · ")
                    if (capturedContext.isNotEmpty()) Text(capturedContext, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { showMediaDetails = !showMediaDetails }) {
                        Text(if (showMediaDetails) "Hide media details" else "Edit media details")
                    }
                    if (showMediaDetails) {
                        OutlinedTextField(mediaSource, { mediaSource = it }, label = { Text("Source app") })
                        OutlinedTextField(mediaAuthor, { mediaAuthor = it }, label = { Text("Author / channel") })
                        OutlinedTextField(mediaModule, { mediaModule = it }, label = { Text("Module (optional)") })
                        OutlinedTextField(mediaChapter, { mediaChapter = it }, label = { Text("Chapter / episode (optional)") })
                        OutlinedTextField(mediaPosition, { mediaPosition = it },
                            label = { Text("Media position (mm:ss or hh:mm:ss)") })
                        OutlinedTextField(mediaSourceUrl, { mediaSourceUrl = it },
                            label = { Text("Source link (optional)") })
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !cloudWriteLocked && !recordingMediaNote &&
                        (mediaNoteText.isNotBlank() || capturedAudio != null) && snapshot != null,
                    onClick = ::saveMediaNote
                ) { Text("Save note") }
            },
            dismissButton = { TextButton(onClick = ::closeMediaNote) { Text("Cancel") } }
        )
    }

    DeviceStorageDialog { message ->
        DesktopScrollColumn("Storage warning scrollbar", Modifier.heightIn(max = 360.dp)) { Text(message) }
    }
    val receivedChanges = lastAppliedChanges?.takeIf { it.recent }?.summary
    Surface(Modifier.fillMaxSize(), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
        Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp)) {
            // The title and credit are outside every tab and scrolling content area.
            DesktopScrollRow("Window actions scrollbar", minimumWidth = 640.dp,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Rider Notes", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    Text("Designed by Praveen Kumar V",
                        fontSize = 10.sp, lineHeight = 12.sp, color = MaterialTheme.colorScheme.onBackground)
                }
                PcAction("Themes", { showAppearance = true })
                PcAction("✎ Add note", ::requestMediaNote, enabled = snapshot != null)
                val syncFeedback = when {
                    dirty -> setOf("pending")
                    syncSucceeded -> setOf("complete")
                    else -> emptySet()
                }
                Button(enabled = dirty, onClick = { publishNow() },
                    modifier = Modifier.uploadMailOrigin(uploadMail, green = !dirty && syncSucceeded).desktopStatusShimmer(
                        syncFeedback,
                        tint = if (dirty) Color(0xFFFFB8C2) else Color(0xFFC2FFD0),
                        cornerRadius = 100.dp
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFC62828), contentColor = Color.White,
                        disabledContainerColor = if (syncSucceeded) Color(0xFF2E7D32) else MaterialTheme.colorScheme.surfaceVariant,
                        disabledContentColor = if (syncSucceeded) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                    )) {
                    Text(when {
                        fullClouds.isNotEmpty() -> "$fullClouds full · free space, retry"
                        dirty && (primaryUploadStatus.state.failed || secondaryUploadStatus.state.failed) -> "Retry upload"
                        dirty -> "Sync now — recommended"
                        syncSucceeded -> "✓ Delta saved · verify Drive"
                        else -> "No local changes"
                    }, fontSize = 12.sp)
                }
                if (dirty) {
                    PcAction(
                        if (showPendingChanges) "▴" else "▾",
                        { showPendingChanges = !showPendingChanges },
                        modifier = Modifier.semantics {
                            contentDescription = if (showPendingChanges) "Hide pending changes" else "View pending changes"
                        }
                    )
                }
                if (receivedChanges != null) {
                    PcAction(
                        if (showReceivedChanges) "Synced changes ▴" else "Synced changes ▾",
                        { showReceivedChanges = !showReceivedChanges },
                        modifier = Modifier.semantics {
                            contentDescription = if (showReceivedChanges) "Hide synced changes" else "View synced changes"
                        }
                    )
                }
                Box {
                    PcAction("More ⋮", { showHeaderMenu = true })
                    DesktopOverflowMenu(showHeaderMenu, { showHeaderMenu = false },
                        itemCount = (if (WindowsStartupManager.isSupported()) 8 else 7) + if (receivedChanges != null) 1 else 0) {
                        DropdownMenuItem(text = { Text("Add media note · " +
                            if (globalHotkeyAvailable) WindowsGlobalHotkey.DISPLAY_SHORTCUT else "Shortcut unavailable") },
                            enabled = snapshot != null, onClick = { showHeaderMenu = false; requestMediaNote() })
                        DropdownMenuItem(text = { Text("Undo") }, enabled = DesktopUndoStore.canUndo(snapshot),
                            onClick = { showHeaderMenu = false; snapshot?.let { restoreUndo(it) } })
                        DropdownMenuItem(text = { Text(if (showPendingChanges) "Hide pending changes" else "View pending changes") },
                            enabled = dirty, onClick = { showHeaderMenu = false; showPendingChanges = !showPendingChanges })
                        if (receivedChanges != null) {
                            DropdownMenuItem(text = { Text(if (showReceivedChanges) "Hide synced changes" else "View synced changes") },
                                onClick = { showHeaderMenu = false; showReceivedChanges = !showReceivedChanges })
                        }
                        DropdownMenuItem(text = { Text("Other devices (${otherDeviceStatuses.size})") },
                            enabled = otherDeviceStatuses.isNotEmpty(), onClick = { showHeaderMenu = false; showDeviceStatuses = true })
                        if (WindowsStartupManager.isSupported()) {
                            DropdownMenuItem(text = { Text(if (startupEnabled) "Startup: On" else "Startup: Off") },
                                onClick = {
                                    showHeaderMenu = false
                                    val target = !startupEnabled
                                    WindowsStartupManager.setEnabled(target).onSuccess {
                                        startupEnabled = target
                                        status = if (target) "Rider Notes will start with Windows" else "Windows startup disabled"
                                    }.onFailure { status = it.message ?: "Could not change Windows startup" }
                                })
                        }
                        DropdownMenuItem(text = { Text("Backup & cloud") },
                            onClick = { showHeaderMenu = false; showBackupStatus = !showBackupStatus })
                        DropdownMenuItem(text = { Text("Interaction feedback") }, onClick = {
                            showHeaderMenu = false
                            showInteractionSettings = true
                        })
                        DropdownMenuItem(text = { Text("Powered by ChatGPT") }, enabled = false, onClick = {})
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                DesktopScrollColumn("Backup and cloud scrollbar", Modifier.heightIn(max = maxHeight * .45f)) {
                    Spacer(Modifier.height(6.dp))
                    if (lowDeviceStorage) DeviceStorageWarning(Modifier.padding(bottom = 6.dp))
                    lowBattery?.let { percent ->
                        Card(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                        ) {
                            Text(
                                "Low battery ($percent%). Connect a charger before syncing or adding media. " +
                                    "Recording and new attachments are paused. Ctrl+Alt+N still opens a text note.",
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                    if (otherDeviceNotices.isNotEmpty()) {
                        Card(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp).desktopStatusShimmer(
                                otherDeviceNotices.mapTo(hashSetOf()) { it.episodeId },
                                tint = pcStatusColor(Color(0xFF94601A), Color(0xFFFFDE8B)),
                                cornerRadius = 12.dp
                            ),
                            colors = CardDefaults.cardColors(containerColor = pcStatusColor(Color(0xFFFFF3D0), Color(0xFF493A1D)), contentColor = pcStatusColor(Color(0xFF795300), Color(0xFFFFE3A2)))
                        ) {
                            Column(Modifier.fillMaxWidth().padding(10.dp)) {
                                Text(
                                    "Other devices: local changes reported",
                                    fontWeight = FontWeight.SemiBold,
                                    color = pcStatusColor(Color(0xFF795300), Color(0xFFFFE3A2))
                                )
                                Text(
                                    otherDeviceNotices.joinToString("\n", limit = 3, truncated = "and others") {
                                        "${it.displayName}: ${it.statusLabel(deviceStatusClock)}"
                                    } + "\nYou can continue editing.",
                                    fontSize = 12.sp,
                                    color = pcStatusColor(Color(0xFF795300), Color(0xFFFFE3A2))
                                )
                            }
                        }
                    }
                    if (showDeviceStatuses) {
                        AlertDialog(onDismissRequest = { showDeviceStatuses = false },
                            title = { Text("Other devices") },
                            text = {
                                DesktopScrollColumn(label = "Device status scrollbar", modifier = Modifier.heightIn(max = 350.dp)) {
                                    otherDeviceStatuses.forEach { notice ->
                                        Text("${notice.displayName}: ${notice.statusLabel(deviceStatusClock)}", fontSize = 12.sp)
                                    }
                                    Text("These notices are informational. You can continue editing.")
                                }
                            },
                            confirmButton = { TextButton(onClick = { showDeviceStatuses = false }) { Text("Close") } })
                    }
                    if (showPendingChanges && dirty) {
                        val changes = remember(baseSnapshot, snapshot) {
                            DesktopChangeSummaryBuilder.build(baseSnapshot, snapshot, includeNavigation = true)
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("Changes waiting for synchronization", fontWeight = FontWeight.Bold)
                                if (changes.isEmpty) {
                                    Text(
                                        if (secondaryRetryOnly) {
                                            "No content changes — Cloud 2 mirror repair is waiting."
                                        } else {
                                            "The local revision metadata changed; no visible Note or Topic difference was found."
                                        },
                                        fontSize = 12.sp
                                    )
                                }
                                if (!changes.isEmpty) {
                                    DesktopPendingChangeRows(changes, ::navigateToChange)
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    if (showReceivedChanges && receivedChanges != null) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                            ),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                        ) {
                            Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Changes received from the cloud", fontWeight = FontWeight.Bold)
                                DesktopPendingChangeRows(receivedChanges, ::navigateToChange)
                            }
                        }
                    }
                    if (snapshot == null) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    "⚠ Cloud 1 is not configured on this PC yet. Choose the primary " +
                                        "RiderNotes_Full_Backup.zip to begin.",
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(onClick = {
                                    chooseBackup()?.let {
                                        configureCloudZip(DesktopCloudDestination.PRIMARY, it)
                                    }
                                }) { Text("Add Cloud 1") }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    Card(Modifier.fillMaxWidth()) {
                        DesktopScrollRow(
                            "Backup toolbar scrollbar", Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            minimumWidth = if (showSearch || searchQuery.isNotBlank()) 530.dp else 375.dp,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            TextButton(onClick = { showBackupStatus = !showBackupStatus }) {
                                Text(if (showBackupStatus) "▾ Backup & cloud" else "▸ Backup & cloud")
                            }
                            Text(
                                snapshot?.let { loaded ->
                                    loaded.syncManifest?.let { revision ->
                                        "${loaded.sourceZip.name} · ${revision.deviceName} · ${formatTime(revision.modifiedAtEpochMs)}"
                                    } ?: loaded.sourceZip.name
                                } ?: "No backup selected",
                                modifier = Modifier.weight(1f),
                                fontSize = 12.sp
                            )
                            if (showSearch || searchQuery.isNotBlank()) {
                                OutlinedTextField(value = searchQuery, onValueChange = { searchQuery = it },
                                    singleLine = true, label = { Text(if (selectedTab == 1) "Search Topics (* wildcard)" else "Search Notes (* wildcard)") },
                                    modifier = Modifier.weight(1f))
                                PcAction("Clear", { searchQuery = ""; showSearch = false })
                            } else PcAction("Search", { showSearch = true })
                            Button(onClick = {
                                chooseBackup()?.let {
                                    configureCloudZip(DesktopCloudDestination.PRIMARY, it)
                                }
                            }) {
                                Text(if (snapshot == null) "Open ZIP" else "Change ZIP")
                            }
                        }
                    }
                    if (showBackupStatus) {
                        DesktopScrollRow("Backup actions scrollbar", horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { showMediaStorage = true }) { Text("Media storage") }
                            OutlinedButton(onClick = { showLastApplied = true }) { Text("Last applied cloud update") }
                            OutlinedButton(
                                enabled = !storageBusy && (snapshot != null || DesktopDeviceIdentity.lastBackupPath() != null),
                                onClick = {
                                    recordingToResend = ""
                                    recordingResendStatus = null
                                    showRecordingResend = true
                                }
                            ) { Text("Resend cloud file…") }
                        }
                        SelectionContainer {
                            Column(Modifier.padding(horizontal = 8.dp, vertical = 3.dp)) {
                                Text("Current ZIP: ${snapshot?.sourceZip?.absolutePath ?: "No backup ZIP selected"}", fontSize = 12.sp)
                                Text(
                                    "Cloud 2 mirror: ${secondaryZipPath ?: "Not configured"}",
                                    fontSize = 12.sp
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Checkbox(
                                        checked = automaticCloud2MirrorEnabled,
                                        onCheckedChange = { enabled ->
                                            automaticCloud2MirrorEnabled = enabled
                                            DesktopDeviceIdentity.rememberAutomaticCloud2MirrorEnabled(enabled)
                                            if (!enabled && secondaryRetryOnly) {
                                                secondaryRetryOnly = false
                                                dirty = false
                                                localChangedAt = null
                                            }
                                            status = if (enabled) {
                                                "PC automatic Cloud 2 mirroring enabled."
                                            } else {
                                                "PC automatic Cloud 2 mirroring disabled; both apps manage Cloud 2 independently."
                                            }
                                        }
                                    )
                                    Column {
                                        Text("Automatically mirror accepted Cloud 1 revisions to Cloud 2")
                                        Text(
                                            "Also relays other devices' notices. Your PC always broadcasts its own status to each linked cloud. Turn off relay when mobile has direct Cloud 2 access.",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                DesktopCloudStatusCard("Cloud 1", primaryUploadStatus)
                                DesktopCloudStatusCard("Cloud 2", secondaryUploadStatus)
                                DesktopScrollRow("Cloud configuration actions scrollbar", horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = {
                                        chooseSecondaryBackup(secondaryZipPath)?.let {
                                            configureCloudZip(DesktopCloudDestination.SECONDARY, it)
                                        }
                                    }) {
                                        Text(if (secondaryZipPath == null) "Add Cloud 2" else "Replace Cloud 2")
                                    }
                                    if (secondaryZipPath != null) {
                                        OutlinedButton(onClick = {
                                            DesktopDeviceIdentity.rememberSecondaryBackupPath(null)
                                            DesktopDeviceIdentity.clearSecondaryCloudStatus()
                                            secondaryZipPath = null
                                            if (secondaryRetryOnly) {
                                                secondaryRetryOnly = false
                                                dirty = false
                                                localChangedAt = null
                                            }
                                            secondaryUploadStatus = DesktopDeviceIdentity.secondaryCloudStatus()
                                            status = "Cloud 2 mirror removed. Cloud 1 remains unchanged."
                                        }) { Text("Remove Cloud 2") }
                                    }
                                    OutlinedButton(
                                        enabled = snapshot != null || secondaryZipPath != null || DesktopDeviceIdentity.lastBackupPath() != null,
                                        onClick = { showRestoreSourceDialog = true }
                                    ) { Text("Replace local from cloud…") }
                                }
                                Text(
                                    "Sync writes the same backup to both configured locations. Reading, " +
                                        "revision checks, and normal startup always use Cloud 1.",
                                    fontSize = 12.sp
                                )
                                Text(
                                    "A green PC status confirms the synchronized folder was written. " +
                                        "Google Drive or OneDrive must also report Up to date before another device edits.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(status, color = MaterialTheme.colorScheme.primary)
                                syncObservation?.let { observation ->
                                    Text(
                                        "Cloud status: ${observation.message}",
                                        color = when (observation.health) {
                                            DesktopSyncHealth.CURRENT -> pcStatusColor(Color(0xFF2E7D32), Color(0xFF9EE3A9))
                                            DesktopSyncHealth.NEW_CLOUD_VERSION -> pcStatusColor(Color(0xFF1565C0), Color(0xFFA8D4FF))
                                            else -> pcStatusColor(Color(0xFFB26A00), Color(0xFFFFD466))
                                        },
                                        fontSize = 12.sp
                                    )
                                    val openedRevision = snapshot?.syncManifest
                                    val displayedLocalDevice = if (dirty) DesktopDeviceIdentity.name()
                                        else openedRevision?.deviceName ?: DesktopDeviceIdentity.name()
                                    val displayedLocalTime = localChangedAt ?: openedRevision?.modifiedAtEpochMs
                                    Text(
                                        "PC copy: $displayedLocalDevice · " +
                                            (displayedLocalTime?.let(::formatTime) ?: "timestamp unavailable"),
                                        fontSize = 12.sp
                                    )
                                    observation.remoteRevision?.let { remote ->
                                        Text(
                                            "Cloud copy: ${remote.deviceName} · ${formatTime(remote.modifiedAtEpochMs)}",
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(5.dp))

                    if (cloudWriteLocked) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "Read-only: a newer Cloud 1 revision must be resolved. Reading, navigation and playback remain available.",
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(onClick = { showCloudChangeDialog = true }) {
                                    Text("Review")
                                }
                            }
                        }
                        Spacer(Modifier.height(5.dp))
                    }
                }
            }

            TabRow(selectedTabIndex = selectedTab, containerColor = pcCardColor()) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = {
                        if (selectedTab != 0) DesktopInteractionSounds.playClick()
                        selectedTab = 0
                    },
                    text = { Text("Notes (${snapshot?.notes?.count { !it.topicOnly } ?: 0})") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = {
                        if (selectedTab != 1) DesktopInteractionSounds.playClick()
                        selectedTab = 1
                    },
                    text = { Text("Topics (${snapshot?.groups?.size ?: 0})") }
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = {
                        if (selectedTab != 2) DesktopInteractionSounds.playClick()
                        selectedTab = 2
                    },
                    text = { Text("Help / User Manual") }
                )
            }
            Spacer(Modifier.height(3.dp))

            val loaded = snapshot
            if (loaded == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No Rider Notes backup loaded")
                }
            } else if (selectedTab == 0) {
                NotesScreen(
                    loaded, ::markChanged, audioPlayer, searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    requestedNote = requestedNote,
                    readOnly = cloudWriteLocked,
                    onRequestedNoteShown = { jump -> if (requestedNote == jump) requestedNote = null }
                )
            } else if (selectedTab == 1) {
                val sourcePath = loaded.sourceZip.absolutePath
                ReadingTextScale(readingPreferences.settings.topicsZoom.factor) {
                    TopicsScreen(
                        loaded, ::markChanged, audioPlayer, searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        readOnly = cloudWriteLocked,
                        onMovePoint = { id, delta, neighborId ->
                            // Reject a queued second click on an obsolete row before writing its snapshot.
                            if (snapshot !== loaded || pendingOfflineSnapshot != null || DesktopWriteGate.readOnly) {
                                false
                            } else {
                                val updated = BackupEditor.movePlacement(loaded, id, delta, neighborId)
                                // Keep undo, dirty tracking and revision checks for each consecutive move.
                                if (updated !== loaded) commitChanges(updated, promptToSync = false)
                                updated !== loaded
                            }
                        },
                        pendingTopicAudio = pendingTopicRecordings[sourcePath],
                        onPendingTopicAudio = { draft ->
                            pendingTopicRecordings = if (draft == null) pendingTopicRecordings - sourcePath
                            else pendingTopicRecordings + (sourcePath to draft)
                        },
                        onWarning = {
                            status = it
                            tray.notify("Rider Notes", it)
                        },
                        onGoToOriginalNote = { note ->
                            searchQuery = ""
                            requestedTopicPointId = null
                            requestedNote = DesktopNoteJump(note.id)
                            selectedTab = 0
                        },
                        requestedPointId = requestedTopicPointId,
                        onPointRequestHandled = { id ->
                            if (requestedTopicPointId == id) requestedTopicPointId = null
                        }
                    )
                }
            } else {
                UserManualScreen()
            }
        }
    }
}

private data class DesktopNoteJump(val id: String, val area: NoteArea? = null)

@Composable
private fun DesktopPendingChangeRows(
    changes: DesktopChangeSummary,
    onNavigate: (DesktopPendingChangeTarget) -> Unit
) {
    listOf("Notes" to changes.noteRows, "Topics" to changes.topicRows).forEach { (heading, rows) ->
        if (rows.isNotEmpty()) {
            Text(heading, fontWeight = FontWeight.SemiBold)
            rows.forEach { row ->
                key(row.entityId) {
                    val target = row.target
                    if (target == null) {
                        Text("• ${row.label}", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable(
                                onClickLabel = "Go to change",
                                role = Role.Button,
                                onClick = {
                                    DesktopInteractionSounds.playClick()
                                    onNavigate(target)
                                }
                            ),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("• ${row.label}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text("›", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotesScreen(
    snapshot: BackupSnapshot,
    onChanged: (BackupSnapshot) -> Unit,
    audioPlayer: DesktopAudioPlayer,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    requestedNote: DesktopNoteJump?,
    readOnly: Boolean,
    onRequestedNoteShown: (DesktopNoteJump) -> Unit
) {
    val readingPreferences = LocalPcReading.current
    val reading = readingPreferences.settings
    var showDisplay by remember { mutableStateOf(false) }
    if (showDisplay) PcReadingDialog(notes = true) { showDisplay = false }
    val notes = snapshot.notes.filterNot { it.topicOnly }
    fun ordered(values: List<DesktopNote>): List<DesktopNote> = when (reading.noteOrder) {
        PcNoteOrder.NEWEST -> values.sortedByDescending { it.recordedAtEpochMs }
        PcNoteOrder.OLDEST -> values.sortedBy { it.recordedAtEpochMs }
        PcNoteOrder.TITLE -> values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }
    val grouped = remember(notes) { NoteGrouping.byLabel(notes) { NoteGrouping.sourceLabel(it.sourceApp) } }
    val titlesBySource = remember(grouped) {
        grouped.mapValuesTo(sortedMapOf(String.CASE_INSENSITIVE_ORDER)) { (_, sourceNotes) ->
            NoteGrouping.byLabel(sourceNotes, DesktopNote::title)
        }
    }
    val orderedTitlesBySource = remember(titlesBySource, reading.noteOrder) {
        titlesBySource.mapValues { (_, titles) ->
            when (reading.noteOrder) {
                PcNoteOrder.NEWEST, PcNoteOrder.OLDEST -> NoteGrouping.byLatestRecording(
                    titles, reading.noteOrder == PcNoteOrder.NEWEST, DesktopNote::recordedAtEpochMs
                )
                PcNoteOrder.TITLE -> titles.entries.toList()
            }
        }
    }
    val firstSource = grouped.keys.firstOrNull()
    val firstTitle = firstSource?.let { orderedTitlesBySource.getValue(it).firstOrNull()?.key }
    var expandedSources by remember(snapshot.extractedRoot.absolutePath) {
        mutableStateOf(readingPreferences.expansion("noteSources", firstSource?.let(::setOf).orEmpty()))
    }
    LaunchedEffect(expandedSources) { readingPreferences.saveExpansion("noteSources", expandedSources) }
    var selectedSource by remember(snapshot.extractedRoot.absolutePath) { mutableStateOf(firstSource) }
    var selectedTitle by remember(snapshot.extractedRoot.absolutePath) { mutableStateOf(firstTitle) }
    var showNoteTools by remember { mutableStateOf(false) }
    var selectedNoteIds by remember(snapshot.extractedRoot.absolutePath) { mutableStateOf(emptySet<String>()) }
    var topicPickerNote by remember { mutableStateOf<DesktopNote?>(null) }
    var transcriptEditNote by remember { mutableStateOf<DesktopNote?>(null) }
    var pendingDeleteIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingDeleteLabel by remember { mutableStateOf("") }
    var sidebarWidth by remember { mutableStateOf(reading.notesSidebar) }
    LaunchedEffect(sidebarWidth) { delay(300); readingPreferences.update { it.copy(notesSidebar = sidebarWidth) } }
    var highlightedNote by remember { mutableStateOf<DesktopNoteJump?>(null) }
    val notesListState = rememberLazyListState()
    val searching = searchQuery.isNotBlank()
    val searchMatches = if (searching) notes.filter { noteMatchesSearch(it, searchQuery) } else emptyList()
    fun selectNoteFolder(note: DesktopNote) {
        val source = NoteGrouping.sourceLabel(note.sourceApp)
        selectedSource = source
        selectedTitle = note.title.trim()
        expandedSources = NoteGrouping.setExpanded(expandedSources, source, true)
    }
    fun notesInFolder(source: String?, title: String?): List<DesktopNote> =
        if (source == null || title == null) emptyList() else titlesBySource[source]?.get(title).orEmpty()

    val folderNotes = notesInFolder(selectedSource, selectedTitle)
    val folderTitle = folderNotes.firstOrNull()?.title?.trim()
    val visibleNotes = ordered(if (searching) searchMatches else if (reading.grouped) folderNotes else notes)

    if (!readOnly) transcriptEditNote?.let { note ->
        val metadataFile = remember(note.id, snapshot.extractedRoot) {
            snapshot.extractedRoot.walkTopDown().firstOrNull { it.isFile && it.name == "${note.id}.json" }
        }
        val metadata = remember(metadataFile) {
            metadataFile?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        }
        val current = metadata?.let { TranscriptEdits.lines(it) }.orEmpty()
        if (metadata != null && metadataFile != null && current.isNotEmpty()) {
            TranscriptEditor(
                current = current,
                original = TranscriptEdits.lines(metadata, edited = false),
                edited = metadata.has("editedTranscript"),
                onSave = { replacement ->
                    runCatching {
                        check(!DesktopWriteGate.readOnly) { "Resolve the cloud revision before editing." }
                        DesktopUndoStore.capture(snapshot)
                        TranscriptEdits.save(metadataFile, current, replacement)
                        onChanged(BackupImporter.reload(snapshot))
                    }.exceptionOrNull()?.let { it.message ?: "Could not save your edits." }
                },
                onDismiss = { transcriptEditNote = null }
            )
        } else {
            DesktopFormDialog(onDismissRequest = { transcriptEditNote = null },
                title = { Text("Transcript unavailable for editing") },
                text = { Text("This recording has no transcript in its note metadata.") },
                confirmButton = { TextButton(onClick = { transcriptEditNote = null }) { Text("Close") } })
        }
    }

    LaunchedEffect(requestedNote, notes) {
        val jump = requestedNote ?: return@LaunchedEffect
        val target = notes.firstOrNull { it.id == jump.id }
        if (target == null) {
            onRequestedNoteShown(jump)
            return@LaunchedEffect
        }
        highlightedNote = null
        selectNoteFolder(target)
        onSearchQueryChange("")
        val targetList = ordered(if (reading.grouped) notesInFolder(selectedSource, selectedTitle) else notes)
        val index = targetList.indexOfFirst { it.id == target.id }
        if (index >= 0) {
            if (jump.area == null) {
                delay(80)
                notesListState.animateScrollToItem(index)
            } else {
                withFrameNanos { }
                notesListState.requestScrollToItem(index)
                snapshotFlow {
                    notesListState.layoutInfo.visibleItemsInfo.any { it.key == jump.id && it.size > 0 }
                }.first { it }
            }
            highlightedNote = jump
        }
        onRequestedNoteShown(jump)
    }

    LaunchedEffect(highlightedNote) {
        val jump = highlightedNote ?: return@LaunchedEffect
        delay(if (jump.area == null) 3_000L else 1_000L)
        if (highlightedNote == jump) highlightedNote = null
    }

    fun requestDelete(ids: Set<String>, label: String) {
        if (ids.isEmpty()) return
        pendingDeleteIds = ids
        pendingDeleteLabel = label
    }

    fun executeDelete() {
        val ids = pendingDeleteIds
        if (ids.isEmpty()) return
        audioPlayer.stop()
        val updated = BackupEditor.deleteNotes(snapshot, ids)
        onChanged(updated)
        if (updated.notes.count { !it.topicOnly } < snapshot.notes.count { !it.topicOnly }) {
            DesktopInteractionSounds.playDelete()
        }
        selectedNoteIds = selectedNoteIds - ids
        pendingDeleteIds = emptySet()
        pendingDeleteLabel = ""
    }

    if (pendingDeleteIds.isNotEmpty()) {
        DesktopFormDialog(
            onDismissRequest = {
                pendingDeleteIds = emptySet()
                pendingDeleteLabel = ""
            },
            title = { Text("Delete $pendingDeleteLabel?") },
            text = {
                Text(
                    "Delete ${pendingDeleteIds.size} note(s) from Notes? Recordings linked in Topics " +
                        "stay there with their transcripts and metadata. You can restore this deletion with Undo before syncing."
                )
            },
            confirmButton = {
                TextButton(onClick = { executeDelete() }, playSound = false) { Text("Yes, delete") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingDeleteIds = emptySet()
                    pendingDeleteLabel = ""
                }) { Text("No") }
            }
        )
    }

    DesktopSplitPane(sidebarWidth.dp) { visibleSidebarWidth ->
        if (reading.grouped) {
        Card(Modifier.width(visibleSidebarWidth).fillMaxHeight(),
            colors = CardDefaults.cardColors(containerColor = pcCardColor(), contentColor = MaterialTheme.colorScheme.onSurface)) {
            Column(Modifier.fillMaxSize().padding(7.dp)) {
                Text("Media folders", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                DesktopScrollColumn(
                    label = "Media folders scrollbar",
                    modifier = Modifier.weight(1f).fillMaxWidth()
                ) {
                    grouped.forEach { (source, sourceNotes) ->
                        val expanded = NoteGrouping.isExpanded(expandedSources, source)
                        val titleFolders = orderedTitlesBySource.getValue(source)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = {
                                    expandedSources = NoteGrouping.setExpanded(expandedSources, source, !expanded)
                                    if (!NoteGrouping.sameLabel(selectedSource, source)) selectedTitle = titleFolders.firstOrNull()?.key
                                    selectedSource = source
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("${if (expanded) "▾" else "▸"} 📁 $source (${sourceNotes.size})", fontSize = (12f * reading.notesZoom.factor).sp) }
                            TextButton(onClick = {
                                if (!readOnly) requestDelete(sourceNotes.mapTo(mutableSetOf()) { it.id }, "all notes under $source")
                            }) { Text("🗑", fontSize = 13.sp) }
                        }
                        if (expanded) {
                            titleFolders.forEach { (title, titleNotes) ->
                                val active = NoteGrouping.sameLabel(selectedSource, source) && NoteGrouping.sameLabel(selectedTitle, title)
                                val modifier = Modifier.fillMaxWidth().padding(start = 10.dp).heightIn(min = 25.dp)
                                if (active) {
                                    Button(
                                        onClick = { selectedSource = source; selectedTitle = title },
                                        modifier = modifier,
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                    ) { Text("📄 $title (${titleNotes.size})", fontSize = (12f * reading.notesZoom.factor).sp) }
                                } else {
                                    OutlinedButton(
                                        onClick = { selectedSource = source; selectedTitle = title },
                                        modifier = modifier,
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                    ) { Text("📄 $title (${titleNotes.size})", fontSize = (12f * reading.notesZoom.factor).sp) }
                                }
                            }
                        }
                    }
                }
            }
        }
        Box(
            Modifier.width(8.dp).fillMaxHeight()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        change.consume()
                        sidebarWidth = (sidebarWidth + dragAmount).coerceIn(190f, 520f)
                    }
                }
        )
        }
        Column(Modifier.weight(1f).fillMaxHeight().padding(start = 10.dp)) {
            DesktopScrollRow("Notes toolbar scrollbar", minimumWidth = 380.dp) {
                Text(
                    if (searching) "Search results (${visibleNotes.size})" else if (reading.grouped) folderTitle ?: "Select a media title" else "${visibleNotes.size} notes",
                    fontWeight = FontWeight.Bold,
                    fontSize = (16f * reading.notesZoom.factor).sp,
                    modifier = Modifier.weight(1f)
                )
                PcAction(if (reading.grouped) "All notes" else "Folders", {
                    readingPreferences.update { it.copy(grouped = !it.grouped) }
                })
                PcAction("View", { showDisplay = true })
                PcAction(if (showNoteTools) "Selection ▴" else "Selection ▾", { showNoteTools = !showNoteTools })
            }
            if (showNoteTools) {
                DesktopScrollRow("Note selection scrollbar", horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Selected: ${selectedNoteIds.size}", fontSize = 12.sp)
                    OutlinedButton(
                        enabled = visibleNotes.isNotEmpty(),
                        onClick = { selectedNoteIds = selectedNoteIds + visibleNotes.map { it.id } }
                    ) { Text("Select visible") }
                    OutlinedButton(enabled = selectedNoteIds.isNotEmpty(), onClick = { selectedNoteIds = emptySet() }) { Text("Clear") }
                    Button(
                        enabled = !readOnly && selectedNoteIds.isNotEmpty(),
                        onClick = { requestDelete(selectedNoteIds, "selected notes") },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))
                    ) { Text("🗑 Delete") }
                }
            }
            DesktopLazyColumn(
                label = "Notes scrollbar",
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = notesListState,
                verticalArrangement = Arrangement.spacedBy(reading.notesMode.gap.dp)
            ) {
                items(visibleNotes, key = { it.id }) { note ->
                    val highlight = highlightedNote?.takeIf { it.id == note.id }
                    val goToSource = {
                                readingPreferences.update { it.copy(grouped = true) }
                                selectNoteFolder(note)
                                onSearchQueryChange("")
                            }
                    ContextMenuArea(
                        items = {
                            if (searching) listOf(ContextMenuItem("Go to source", goToSource)) else emptyList()
                        }
                    ) {
                        Column {
                        if (searching) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("${note.sourceApp} › ${note.title}", modifier = Modifier.weight(1f), fontSize = 12.sp)
                                TextButton(onClick = goToSource) { Text("Go to source") }
                            }
                        }
                        NoteCard(
                        note = note,
                        snapshot = snapshot,
                        audioPlayer = audioPlayer,
                        selected = note.id in selectedNoteIds,
                        highlighted = highlight != null && highlight.area == null,
                        pendingChangeArea = highlight?.area,
                        onSelectedChange = { selected ->
                            selectedNoteIds = if (selected) selectedNoteIds + note.id else selectedNoteIds - note.id
                        },
                        onDelete = if (readOnly) null else ({ requestDelete(setOf(note.id), note.title) }),
                        onAddToTopics = if (readOnly) null else ({ topicPickerNote = note }),
                        onEditTranscript = if (!readOnly && !note.textOnly) ({
                            transcriptEditNote = note
                        }) else null
                        )
                        }
                    }
                }
            }
        }
    }
    topicPickerNote?.let { note ->
        TopicFolderPickerDialog(
            snapshot = snapshot,
            note = note,
            onDismiss = { topicPickerNote = null },
            onSnapshotChanged = onChanged,
            onAdded = {
                onChanged(it)
                topicPickerNote = null
            }
        )
    }
}

@Composable
private fun DesktopMediaActions(
    snapshot: BackupSnapshot,
    file: File,
    audioPlayer: DesktopAudioPlayer? = null,
    allowExport: Boolean = false,
    compact: Boolean = false
) {
    val scope = rememberCoroutineScope()
    var status by remember(file) { mutableStateOf<String?>(null) }
    var busy by remember(file) { mutableStateOf(false) }
    var pinned by remember(file) { mutableStateOf(DesktopMediaStorage.pinned(snapshot, file)) }
    val cloudOnly = DesktopMediaStorage.isCloudOnly(snapshot, file)
    if (!file.isFile && !cloudOnly) return
    val zipAttachment = audioPlayer == null && TopicAttachmentFiles.isZip(file.name)
    val playback = audioPlayer?.state
    val activeFile = playback?.file
    val current = activeFile?.name == file.name && playback?.playing == true
    LaunchedEffect(status) {
        while (status?.startsWith("No allowed internet") == true) {
            if (withContext(Dispatchers.IO) { DesktopMediaStorage.connectionAllowed() }) status = null
            else delay(2_000)
        }
    }

    fun open(action: (File) -> Unit) {
        if (busy) return
        busy = true
        if (cloudOnly) status = "Downloading ${file.name}…"
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { DesktopMediaStorage.obtain(snapshot, file) } }
                .onSuccess {
                    status = null
                    action(it)
                }.onFailure {
                    DeviceStorageAlerts.report(it)
                    status = it.message ?: "Download failed. Tap again to try."
                }
            busy = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (cloudOnly) Text("Cloud only", style = MaterialTheme.typography.labelSmall)
        DesktopScrollRow("Media playback actions scrollbar", horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(enabled = !busy, onClick = {
                if (current && activeFile != null && audioPlayer != null) audioPlayer.playOrPause(activeFile)
                else open { source ->
                    if (audioPlayer != null) audioPlayer.playOrPause(source)
                    else openFile(source).onFailure {
                        status = "Could not open ${if (zipAttachment) "ZIP archive" else "attachment"}. " +
                            (it.message ?: "Check the file's default app in Windows.")
                    }
                }
            }, contentPadding = if (compact) PaddingValues(horizontal = 8.dp, vertical = 2.dp) else ButtonDefaults.ContentPadding) {
                Text(if (zipAttachment) "Open ZIP" else if (audioPlayer == null) "Open attachment" else if (!current) "Play recording"
                    else if (playback?.paused == true) "Resume" else "Pause")
            }
            if (current && audioPlayer != null) OutlinedButton(onClick = audioPlayer::stop) { Text("Stop") }
            if (allowExport) OutlinedButton(enabled = !busy, onClick = {
                open { source ->
                    saveFileCopy(source).onFailure {
                        DeviceStorageAlerts.report(it)
                        status = it.message ?: "Could not save a copy."
                    }
                }
            }) {
                Text("Download recording")
            }
            if (!compact) TextButton(enabled = !busy, onClick = {
                busy = true
                if (cloudOnly) status = "Downloading for offline use…"
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { DesktopMediaStorage.togglePin(snapshot, file) } }
                        .onSuccess {
                            pinned = DesktopMediaStorage.pinned(snapshot, file)
                            status = null
                        }.onFailure {
                            DeviceStorageAlerts.report(it)
                            status = it.message ?: "Offline copy could not be saved."
                        }
                    busy = false
                }
            }) { Text(if (pinned) "✓ Kept offline" else "Keep offline") }
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun NoteCard(
    note: DesktopNote,
    snapshot: BackupSnapshot,
    audioPlayer: DesktopAudioPlayer,
    selected: Boolean = false,
    highlighted: Boolean = false,
    pendingChangeArea: NoteArea? = null,
    onSelectedChange: ((Boolean) -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onAddToTopics: (() -> Unit)? = null,
    onEditTranscript: (() -> Unit)? = null
) {
    val reading = LocalPcReading.current.settings
    val mode = reading.notesMode
    val zoom = reading.notesZoom.factor
    var detailExpanded by remember(note.id, mode) { mutableStateOf(mode == PcReadingMode.DETAILED) }
    val playback = audioPlayer.state
    val isCurrent = playback.file != null && playback.file?.name == note.audioFile?.name
    val jumpToTypedText = pendingChangeArea == NoteArea.TYPED_TEXT && !note.typedNote.isNullOrBlank()
    val jumpToTranscript = pendingChangeArea == NoteArea.TRANSCRIPT && !note.transcript.isNullOrBlank()
    val jumpToSection = jumpToTypedText || jumpToTranscript
    val highlightCard = highlighted || (pendingChangeArea != null && !jumpToSection)
    val expanded = detailExpanded || isCurrent || highlightCard || jumpToSection
    val sectionRequester = remember { BringIntoViewRequester() }
    val sectionPreviewHeight = with(LocalDensity.current) { 108.dp.toPx() }
    LaunchedEffect(jumpToSection) {
        if (jumpToSection) {
            detailExpanded = true
            withFrameNanos { }
            sectionRequester.bringIntoView(Rect(0f, 0f, 1f, sectionPreviewHeight))
        }
    }
    val sectionHighlight = Modifier.fillMaxWidth()
        .bringIntoViewRequester(sectionRequester)
        .background(MaterialTheme.colorScheme.primaryContainer)
    Card(
        modifier = Modifier.fillMaxWidth().clickable {
            DesktopInteractionSounds.playClick()
            detailExpanded = !detailExpanded
        },
        colors = CardDefaults.cardColors(
            containerColor = if (highlightCard) MaterialTheme.colorScheme.primaryContainer else pcCardColor(),
            contentColor = if (highlightCard) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
        ),
        border = pcReadingBorder(mode)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = mode.padding.dp, vertical = (mode.padding / 2).dp),
            verticalArrangement = Arrangement.spacedBy(mode.gap.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                onSelectedChange?.let { change ->
                    Checkbox(checked = selected, onCheckedChange = change)
                }
                val browseUrl = noteBrowseUrl(note)
                Text(
                    note.title,
                    fontWeight = FontWeight.Bold,
                    fontSize = (if (mode == PcReadingMode.COMPACT) 14f * zoom else 16f * zoom).sp,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    color = if (browseUrl != null) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).then(
                        if (browseUrl != null) Modifier.clickable {
                            DesktopInteractionSounds.playClick()
                            openUrl(browseUrl)
                        }
                        else Modifier
                    )
                )
                PcAction(if (expanded) "▴" else "▾", { detailExpanded = !detailExpanded })
                onAddToTopics?.let {
                    TextButton(onClick = it) {
                        Text("⋮", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                }
                onDelete?.let {
                    TextButton(onClick = it) { Text("🗑", fontSize = 18.sp) }
                }
            }
            val metadata = listOfNotNull(
                note.sourceApp.takeIf { expanded || reading.source },
                formatTime(note.recordedAtEpochMs).takeIf { expanded || reading.timestamp },
                if (note.textOnly) "Text" else "Audio"
            ).joinToString(" · ")
            Text(metadata, fontSize = (12f * zoom).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (expanded) {
                Text("Origin: ${note.originDeviceName ?: "Legacy / unknown device"}",
                    fontSize = (11f * zoom).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(fontSize = (14f * zoom).sp)) {
                DesktopScrollRow("Note copy actions scrollbar", horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { copyText(note.title) }) { Text("Copy title") }
                    note.typedNote?.takeIf(String::isNotBlank)?.let { typed ->
                        OutlinedButton(onClick = { copyText(typed) }) { Text("Copy note") }
                    }
                    note.transcript?.takeIf(String::isNotBlank)?.let { transcript ->
                        OutlinedButton(onClick = { copyText(transcript) }) { Text("Copy transcript") }
                    }
                    note.sourceUrl?.let {
                        noteBrowseUrl(note)?.let { url ->
                            OutlinedButton(onClick = { copyText(url) }) { Text("Copy link") }
                        }
                    }
                }
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        note.module?.let { Text("Module: $it") }
                        note.chapter?.let { Text("Chapter / episode: $it") }
                        note.author?.let { Text("Author / channel: $it") }
                        note.playbackPositionMs?.let { Text("Media position: ${formatPosition(it)}") }
                        note.typedNote?.takeIf(String::isNotBlank)?.let {
                            Text(
                                "Typed note",
                                fontWeight = FontWeight.SemiBold,
                                modifier = if (jumpToTypedText) sectionHighlight else Modifier,
                                color = if (jumpToTypedText) MaterialTheme.colorScheme.onPrimaryContainer else Color.Unspecified
                            )
                            Text(it)
                        }
                    }
                }
                Text("Transcription: ${note.transcriptionStatus}")
                note.transcript?.takeIf(String::isNotBlank)?.let { transcript ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Transcript",
                        fontWeight = FontWeight.SemiBold,
                        modifier = if (jumpToTranscript) sectionHighlight else Modifier,
                        color = if (jumpToTranscript) MaterialTheme.colorScheme.onPrimaryContainer else Color.Unspecified
                    )
                    if (onEditTranscript != null) {
                        TextButton(onClick = onEditTranscript) { Text("Edit transcript") }
                    }
                    SelectionContainer {
                        PlaybackTranscript(
                            transcript = transcript,
                            segments = note.transcriptSegments,
                            positionMs = if (isCurrent) playback.positionMs else 0L,
                            followPlayback = isCurrent && playback.playing
                        )
                    }
                }
                DesktopScrollRow("Note source actions scrollbar", horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    note.sourceUrl?.let {
                        noteBrowseUrl(note)?.let { url ->
                            OutlinedButton(onClick = { openUrl(url) }) { Text("Open source at this time") }
                        }
                    }
                    onDelete?.let {
                        Button(
                            onClick = it,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))
                        ) { Text("Delete note") }
                    }
                }
                note.audioFile?.takeUnless { note.textOnly }?.let { audio ->
                    DesktopMediaActions(snapshot, audio, audioPlayer)
                }
                if (isCurrent && playback.durationMs > 0L) {
                    Slider(
                        value = playback.positionMs.coerceAtMost(playback.durationMs).toFloat(),
                        onValueChange = { audioPlayer.seek(it.toLong()) },
                        valueRange = 0f..playback.durationMs.toFloat()
                    )
                    Text("${formatPosition(playback.positionMs)} / ${formatPosition(playback.durationMs)}")
                }
                if (isCurrent) playback.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
                }
            } else {
                if (reading.preview) (note.typedNote ?: note.transcript)?.takeIf(String::isNotBlank)?.let {
                    Text(it, fontSize = (14f * zoom).sp, maxLines = if (mode == PcReadingMode.COMPACT) 1 else 3,
                        overflow = TextOverflow.Ellipsis)
                }
                note.audioFile?.takeUnless { note.textOnly }?.let { audio ->
                    DesktopMediaActions(snapshot, audio, audioPlayer, compact = true)
                }
            }
        }
    }
}

@Composable
private fun TopicFolderPickerDialog(
    snapshot: BackupSnapshot,
    note: DesktopNote,
    onDismiss: () -> Unit,
    onSnapshotChanged: (BackupSnapshot) -> Unit,
    onAdded: (BackupSnapshot) -> Unit
) {
    var currentGroupId by remember(note.id) { mutableStateOf<String?>(null) }
    var creatingFolder by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var workingSnapshot by remember(snapshot) { mutableStateOf(snapshot) }
    val current = workingSnapshot.groups.firstOrNull { it.id == currentGroupId }
    val children = workingSnapshot.groups.filter { it.parentId == currentGroupId }.sortedWith(topicFolderOrder)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(current?.let { desktopTopicPath(workingSnapshot, it) } ?: "Add note to Topics") },
        text = {
            DesktopLazyColumn(label = "Topic folder picker scrollbar", modifier = Modifier.heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        current?.let { group ->
                            Button(
                                onClick = {
                                    onAdded(BackupEditor.addRecordingPoint(workingSnapshot, group.id, note))
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Add as the last point in this folder") }
                        }
                        if (creatingFolder) {
                            val folderNameAvailable = BackupEditor.isGroupNameAvailable(
                                workingSnapshot, newFolderName, current?.id
                            )
                            OutlinedTextField(
                                newFolderName,
                                { newFolderName = it },
                                label = { Text(if (current == null) "New main folder" else "New subfolder") }
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(enabled = folderNameAvailable, onClick = {
                                    val updated = BackupEditor.createGroup(
                                        workingSnapshot,
                                        newFolderName,
                                        current?.id
                                    )
                                    workingSnapshot = updated
                                    currentGroupId = updated.groups.lastOrNull()?.id
                                    onSnapshotChanged(updated)
                                    newFolderName = ""
                                    creatingFolder = false
                                }) { Text("Create") }
                                TextButton(onClick = { creatingFolder = false }) { Text("Cancel") }
                            }
                            if (newFolderName.isNotBlank() && !folderNameAvailable) {
                                Text("A folder with this name already exists here", color = MaterialTheme.colorScheme.error)
                            }
                        } else {
                            TextButton(onClick = { creatingFolder = true }) {
                                Text(if (current == null) "+ New main folder" else "+ New subfolder")
                            }
                        }
                    }
                }
                items(children, key = { it.id }) { group ->
                    TextButton(
                        onClick = { currentGroupId = group.id },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("📁 ${group.name}") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        dismissButton = {
            if (current != null) {
                TextButton(onClick = { currentGroupId = current.parentId }) { Text("← Back") }
            }
        }
    )
}

@Composable
private fun TopicFolderTransferDialog(
    snapshot: BackupSnapshot,
    source: DesktopTopicGroup,
    action: String,
    destinationProblem: (String?) -> String?,
    onConfirm: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    var currentId by remember(source.id, action) { mutableStateOf<String?>(null) }
    val current = snapshot.groups.firstOrNull { it.id == currentId }
    val children = snapshot.groups
        .filter { it.parentId == current?.id && it.id != source.id }
        .sortedWith(topicFolderOrder)
    val problem = destinationProblem(currentId)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$action “${source.name}”") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(current?.let { topicGroupPath(snapshot.groups, it) } ?: "Topics")
                Text("$action includes subfolders, points, and attachment links.")
                problem?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                key(current?.id) {
                    DesktopLazyColumn(
                        label = "Destination folders scrollbar",
                        modifier = Modifier.heightIn(max = 350.dp)
                    ) {
                        items(children, key = { it.id }) { child ->
                            TextButton(
                                onClick = { currentId = child.id },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("📁 ${child.name}") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = problem == null,
                onClick = { onConfirm(currentId) }
            ) { Text("$action here") }
        },
        dismissButton = {
            Row {
                if (currentId != null) {
                    TextButton(onClick = { currentId = current?.parentId }) { Text("← Back") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@Composable
private fun TopicsScreen(
    snapshot: BackupSnapshot,
    onChanged: (BackupSnapshot) -> Unit,
    audioPlayer: DesktopAudioPlayer,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    readOnly: Boolean,
    onMovePoint: (String, Int, String) -> Boolean,
    pendingTopicAudio: Pair<String, File>?,
    onPendingTopicAudio: (Pair<String, File>?) -> Unit,
    onWarning: (String) -> Unit,
    onGoToOriginalNote: (DesktopNote) -> Unit,
    requestedPointId: String?,
    onPointRequestHandled: (String) -> Unit
) {
    val readingPreferences = LocalPcReading.current
    val reading = readingPreferences.settings
    var showDisplay by remember { mutableStateOf(false) }
    if (showDisplay) PcReadingDialog(notes = false) { showDisplay = false }
    var expandedGroupIds by remember(snapshot.extractedRoot.absolutePath) {
        mutableStateOf(readingPreferences.expansion("topicGroups", snapshot.groups.filter { it.parentId == null }.map { it.id }.toSet()))
    }
    LaunchedEffect(expandedGroupIds) { readingPreferences.saveExpansion("topicGroups", expandedGroupIds) }
    var expandedPointIds by remember { mutableStateOf(readingPreferences.expansion("topicPoints")) }
    var collapsedDetailedPointIds by remember { mutableStateOf(readingPreferences.expansion("collapsedTopicPoints")) }
    LaunchedEffect(expandedPointIds, collapsedDetailedPointIds) {
        readingPreferences.saveExpansion("topicPoints", expandedPointIds)
        readingPreferences.saveExpansion("collapsedTopicPoints", collapsedDetailedPointIds)
    }
    var selectedGroupId by remember(snapshot.extractedRoot.absolutePath) {
        val firstGroup = snapshot.groups.asSequence().filter { it.parentId == null }.minWithOrNull(topicFolderOrder)
        mutableStateOf(firstGroup?.id)
    }
    val pointsListState = rememberLazyListState()
    var jumpExpandedPointId by remember(snapshot.extractedRoot.absolutePath, selectedGroupId) {
        mutableStateOf<String?>(null)
    }
    var pointHighlight by remember(snapshot.extractedRoot.absolutePath) {
        mutableStateOf<Pair<String, Long>?>(null)
    }
    var groupDialogParent by remember { mutableStateOf<String?>(null) }
    var showGroupDialog by remember { mutableStateOf(false) }
    var groupName by remember { mutableStateOf("") }
    var pointDialogMode by remember { mutableStateOf<String?>(null) }
    var pointTitle by remember { mutableStateOf("") }
    var pointBody by remember { mutableStateOf("") }
    var pointRichBody by remember { mutableStateOf(TextFieldValue("")) }
    var pointNotes by remember { mutableStateOf("") }
    // Keep the chosen file bound to its destination even if a sync changes the selection.
    var pendingAttachment by remember(snapshot.extractedRoot.absolutePath) {
        mutableStateOf<Pair<String, File>?>(null)
    }
    var showLegendDialog by remember { mutableStateOf(false) }
    var legendColor by remember { mutableStateOf("RED") }
    var legendMeaning by remember { mutableStateOf("") }
    var selectedPlacementIds by remember(snapshot.extractedRoot.absolutePath, selectedGroupId) {
        mutableStateOf(emptySet<String>())
    }
    var showBulkColorDialog by remember { mutableStateOf(false) }
    var pendingPointDeleteIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingGroupDeleteId by remember { mutableStateOf<String?>(null) }
    var folderActionGroupId by remember { mutableStateOf<String?>(null) }
    var folderTransfer by remember(snapshot.extractedRoot.absolutePath) {
        mutableStateOf<Pair<String, TopicFolderTransferMode>?>(null)
    }
    var renameGroupId by remember { mutableStateOf<String?>(null) }
    var renameGroupName by remember { mutableStateOf("") }
    var linkPlacementId by remember { mutableStateOf<String?>(null) }
    var linkPickerGroupId by remember { mutableStateOf<String?>(null) }
    var filterColor by remember { mutableStateOf<String?>(null) }
    var filterStarred by remember { mutableStateOf(false) }
    var showFilterColorDialog by remember { mutableStateOf(false) }
    var showTopicTools by remember { mutableStateOf(false) }
    var sidebarWidth by remember { mutableStateOf(reading.topicsSidebar) }
    LaunchedEffect(sidebarWidth) { delay(300); readingPreferences.update { it.copy(topicsSidebar = sidebarWidth) } }
    val recorder = remember(snapshot.sourceZip.absolutePath) { DesktopAudioRecorder() }
    var recording by remember(recorder) { mutableStateOf(false) }
    var recordingGroup by remember(recorder) { mutableStateOf<String?>(null) }
    DisposableEffect(recorder) {
        onDispose {
            if (recording) {
                val result = recorder.stop()
                val audio = result.audio
                val groupId = recordingGroup
                if (audio != null && groupId != null) onPendingTopicAudio(groupId to audio)
                val notice = result.notice() ?: audio?.let { "Topic recording saved locally at ${it.absolutePath}" }
                notice?.let(onWarning)
            }
        }
    }

    fun saveTopicAudio(draft: Pair<String, File>? = pendingTopicAudio) {
        val (groupId, audio) = draft ?: return
        // A recorder stop must still save immediately, including automatic stops and retries.
        val recordedAt = audio.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis()
        runCatching { BackupEditor.addAttachment(snapshot, groupId, audio, heading = "Recording · ${formatTime(recordedAt)}") }
            .onSuccess { updated ->
                if (updated !== snapshot) {
                    onChanged(updated)
                    onPendingTopicAudio(null)
                }
            }.onFailure {
                DeviceStorageAlerts.report(it)
                onWarning("${it.message ?: "Could not save the recording."} Audio is still at ${audio.absolutePath}")
            }
    }

    fun finishTopicRecording() {
        val result = recorder.stop()
        val audio = result.audio
        recording = false
        val groupId = recordingGroup
        recordingGroup = null
        if (audio != null && groupId != null) {
            onPendingTopicAudio(groupId to audio)
            val notice = result.notice()
            if (notice != null) {
                onWarning("$notice Use Retry saving recording to attach it.")
            } else {
                saveTopicAudio(groupId to audio)
            }
        } else {
            result.notice()?.let(onWarning)
        }
    }

    LaunchedEffect(recording) {
        while (recording) {
            if (recorder.shouldStop()) {
                finishTopicRecording()
                break
            }
            delay(500)
        }
    }

    val searchMode = searchQuery.isNotBlank()
    val itemById = snapshot.items.associateBy { it.id }
    val noteByTarget = snapshot.notes.flatMap { note ->
        listOfNotNull(note.audioFile?.name, note.id).map { it to note }
    }.toMap()
    val searchedPlacements = if (searchMode) snapshot.placements.filter { placement ->
        val item = itemById[placement.itemId] ?: return@filter false
        val linked = item.target?.let { target ->
            noteByTarget[File(target).name] ?: noteByTarget[File(target).nameWithoutExtension]
        }
        topicPointMatchesSearch(item, linked, searchQuery)
    } else emptyList()
    val matchingPlacements = (if (searchMode) searchedPlacements else snapshot.placements).filter { placement ->
        topicPlacementMatches(placement, filterColor, filterStarred)
    }
    val filtering = searchMode || filterColor != null || filterStarred
    val relevantGroupIds = topicRelevantGroupIds(snapshot.groups, matchingPlacements)
    val filteredGroups = if (filtering) snapshot.groups.filter { it.id in relevantGroupIds } else snapshot.groups
    val filteredVisibleGroups = visibleTopicGroups(filteredGroups, expandedGroupIds)
    LaunchedEffect(searchQuery, filterColor, filterStarred, relevantGroupIds) {
        if (filtering) expandedGroupIds = expandedGroupIds + relevantGroupIds
    }

    val placements = snapshot.placementsByLatestEdit(matchingPlacements
        .filter { it.itemId in itemById && (searchMode || it.groupId == selectedGroupId) }
    )
    val firstFolderId = placements.firstOrNull()?.groupId
    val multipleFolders = searchMode && placements.any { it.groupId != firstFolderId }
    val canReorder = !readOnly && !multipleFolders && snapshot.groups.any { it.id == firstFolderId }
    fun movePoint(index: Int, delta: Int) {
        if (!canReorder || DesktopWriteGate.readOnly) return
        val point = placements.getOrNull(index) ?: return
        val neighbor = placements.getOrNull(index + delta) ?: return
        if (point.groupId != neighbor.groupId) return
        runCatching { onMovePoint(point.id, delta, neighbor.id) }
            .onSuccess { moved ->
                if (!moved) return@onSuccess
                // A keyed lazy list would otherwise anchor a first-row move to the old top point.
                val first = pointsListState.firstVisibleItemIndex
                val offset = pointsListState.firstVisibleItemScrollOffset
                val destination = index + delta
                val last = pointsListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: first
                when {
                    destination <= first -> pointsListState.requestScrollToItem(destination)
                    destination > last -> pointsListState.requestScrollToItem(first + 1)
                    else -> pointsListState.requestScrollToItem(first, offset)
                }
                pointHighlight = point.id to System.nanoTime()
            }.onFailure {
                DeviceStorageAlerts.report(it)
                onWarning(it.message ?: "Could not move this point.")
            }
    }
    val requestedPlacement = requestedPointId?.let { id -> snapshot.placements.firstOrNull { it.id == id } }
    val requestedPointExists = requestedPlacement != null && requestedPlacement.itemId in itemById &&
        snapshot.groups.any { it.id == requestedPlacement.groupId }
    val requestedPointIndex = requestedPointId?.let { id -> placements.indexOfFirst { it.id == id } } ?: -1

    LaunchedEffect(requestedPointId, requestedPlacement, requestedPointExists, selectedGroupId, snapshot.extractedRoot) {
        val id = requestedPointId ?: return@LaunchedEffect
        if (requestedPlacement == null || !requestedPointExists) {
            onWarning("This Topic point is no longer available locally.")
            onPointRequestHandled(id)
            return@LaunchedEffect
        }
        selectedGroupId = requestedPlacement.groupId
        expandedGroupIds = expandedGroupIds + topicGroupAndAncestorIds(snapshot.groups, requestedPlacement.groupId)
        if (searchMode && searchedPlacements.none { it.id == id }) onSearchQueryChange("")
        if (filterColor != null && filterColor != requestedPlacement.color) filterColor = null
        if (filterStarred && !requestedPlacement.important) filterStarred = false
    }

    LaunchedEffect(
        requestedPointId, requestedPointExists, requestedPlacement?.groupId,
        selectedGroupId, requestedPointIndex, snapshot.extractedRoot
    ) {
        val id = requestedPointId ?: return@LaunchedEffect
        if (!requestedPointExists || selectedGroupId != requestedPlacement?.groupId || requestedPointIndex < 0) {
            return@LaunchedEffect
        }
        jumpExpandedPointId = id
        pointsListState.requestScrollToItem(requestedPointIndex)
        snapshotFlow { pointsListState.layoutInfo.visibleItemsInfo.any { it.key == id && it.size > 0 } }
            .first { it }
        pointHighlight = id to System.nanoTime()
        onPointRequestHandled(id)
    }

    LaunchedEffect(pointHighlight) {
        val highlight = pointHighlight ?: return@LaunchedEffect
        delay(1_000)
        if (pointHighlight == highlight) pointHighlight = null
    }

    if (showFilterColorDialog) {
        DesktopFormDialog(
            onDismissRequest = { showFilterColorDialog = false },
            title = { Text("Filter Topics by colour") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    topicColors.forEach { color ->
                        val meaning = if (color == "WHITE") "Nothing special"
                        else snapshot.colorLegend[color] ?: "Not defined"
                        OutlinedButton(
                            onClick = {
                                filterColor = color
                                showFilterColorDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.outlinedButtonColors(containerColor = topicColor(color))
                        ) { Text("${color.lowercase().replaceFirstChar { it.uppercase() }} — $meaning") }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showFilterColorDialog = false }) { Text("Cancel") } }
        )
    }

    if (linkPlacementId != null) {
        val sourcePlacement = snapshot.placements.firstOrNull { it.id == linkPlacementId }
        val selectedFolder = snapshot.groups.firstOrNull { it.id == linkPickerGroupId }
        val children = snapshot.groups
            .filter { it.parentId == linkPickerGroupId }
            .sortedWith(topicFolderOrder)
        val alreadyLinkedHere = selectedFolder != null && sourcePlacement != null &&
            snapshot.placements.any {
                it.itemId == sourcePlacement.itemId && it.groupId == selectedFolder.id
            }
        AlertDialog(
            onDismissRequest = { linkPlacementId = null; linkPickerGroupId = null },
            title = { Text(selectedFolder?.let { topicGroupPath(snapshot.groups, it) } ?: "Choose destination folder") },
            text = {
                DesktopLazyColumn(label = "Topic link picker scrollbar", modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (selectedFolder != null) {
                                Button(
                                    enabled = !alreadyLinkedHere && sourcePlacement != null,
                                    onClick = {
                                        val updated = BackupEditor.linkPlacementToGroup(
                                            snapshot,
                                            linkPlacementId!!,
                                            selectedFolder.id
                                        )
                                        onChanged(updated)
                                        linkPlacementId = null
                                        linkPickerGroupId = null
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (alreadyLinkedHere) "Already linked here" else "Link to this folder")
                                }
                            }
                        }
                    }
                    items(children, key = { it.id }) { group ->
                        TextButton(
                            onClick = { linkPickerGroupId = group.id },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("📁 ${group.name}") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { linkPlacementId = null; linkPickerGroupId = null }) { Text("Cancel") }
            },
            dismissButton = {
                if (selectedFolder != null) {
                    TextButton(onClick = { linkPickerGroupId = selectedFolder.parentId }) { Text("← Back") }
                }
            }
        )
    }

    if (pendingPointDeleteIds.isNotEmpty()) {
        DesktopFormDialog(
            onDismissRequest = { pendingPointDeleteIds = emptySet() },
            title = { Text("Delete selected Topic point(s)?") },
            text = {
                Text(
                    "This removes ${pendingPointDeleteIds.size} point(s) from this Topic. " +
                        "A directly attached file is deleted only if no other Topic placement uses it. " +
                        "You can restore the operation with Undo before syncing."
                )
            },
            confirmButton = {
                TextButton(playSound = false, onClick = {
                    audioPlayer.stop()
                    val updated = BackupEditor.removePlacements(snapshot, pendingPointDeleteIds)
                    onChanged(updated)
                    if (updated.placements.size < snapshot.placements.size) DesktopInteractionSounds.playDelete()
                    selectedPlacementIds = selectedPlacementIds - pendingPointDeleteIds
                    pendingPointDeleteIds = emptySet()
                }) { Text("Yes, delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingPointDeleteIds = emptySet() }) { Text("No") }
            }
        )
    }

    pendingGroupDeleteId?.let { groupId ->
        val group = snapshot.groups.firstOrNull { it.id == groupId }
        val descendantIds = remember(snapshot.groups, groupId) {
            val ids = mutableSetOf(groupId)
            do {
                val sizeBefore = ids.size
                snapshot.groups.filter { it.parentId in ids }.forEach { ids += it.id }
            } while (ids.size != sizeBefore)
            ids
        }
        DesktopFormDialog(
            onDismissRequest = { pendingGroupDeleteId = null },
            title = { Text("Delete Topic folder?") },
            text = {
                Text(
                    "Delete “${group?.name ?: "this folder"}”, its ${descendantIds.size - 1} subfolder(s), " +
                        "and all Topic placements inside them? Original media recordings in Notes are preserved. " +
                        "You can restore this with Undo before syncing."
                )
            },
            confirmButton = {
                TextButton(playSound = false, onClick = {
                    audioPlayer.stop()
                    val parentId = group?.parentId
                    val updated = BackupEditor.deleteGroup(snapshot, groupId)
                    onChanged(updated)
                    if (updated.groups.size < snapshot.groups.size) DesktopInteractionSounds.playDelete()
                    selectedGroupId = parentId ?: snapshot.groups
                        .firstOrNull { it.id !in descendantIds }
                        ?.id
                    selectedPlacementIds = emptySet()
                    expandedGroupIds = expandedGroupIds - descendantIds
                    pendingGroupDeleteId = null
                }) { Text("Yes, delete folder") }
            },
            dismissButton = {
                TextButton(onClick = { pendingGroupDeleteId = null }) { Text("No") }
            }
        )
    }

    folderActionGroupId?.let { groupId ->
        val group = snapshot.groups.firstOrNull { it.id == groupId }
        DesktopFormDialog(
            onDismissRequest = { folderActionGroupId = null },
            title = { Text(group?.name ?: "Topic folder") },
            text = {
                Column {
                    TextButton(enabled = group != null, onClick = {
                        folderActionGroupId = null
                        folderTransfer = groupId to TopicFolderTransferMode.MOVE
                    }) { Text("Move to…") }
                    TextButton(enabled = group != null, onClick = {
                        folderActionGroupId = null
                        folderTransfer = groupId to TopicFolderTransferMode.COPY
                    }) { Text("Copy to…") }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = group != null,
                    onClick = {
                        folderActionGroupId = null
                        renameGroupId = groupId
                        renameGroupName = group?.name.orEmpty()
                    }
                ) { Text("Rename") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        folderActionGroupId = null
                        pendingGroupDeleteId = groupId
                    }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { folderActionGroupId = null }) { Text("Cancel") }
                }
            }
        )
    }

    folderTransfer?.let { (groupId, mode) ->
        val source = snapshot.groups.firstOrNull { it.id == groupId }
        if (source == null) {
            LaunchedEffect(groupId) { folderTransfer = null }
        } else {
            val action = if (mode == TopicFolderTransferMode.MOVE) "Move" else "Copy"
            TopicFolderTransferDialog(
                snapshot = snapshot,
                source = source,
                action = action,
                destinationProblem = { destinationId ->
                    BackupEditor.folderTransferProblem(snapshot, groupId, destinationId, mode)
                },
                onConfirm = { destinationId ->
                    runCatching { BackupEditor.transferGroup(snapshot, groupId, destinationId, mode) }
                        .onSuccess { (updated, resultId) ->
                            onChanged(updated)
                            resultId?.let {
                                selectedGroupId = it
                                expandedGroupIds = expandedGroupIds + topicGroupAndAncestorIds(updated.groups, it)
                            }
                            folderTransfer = null
                        }
                        .onFailure {
                            DeviceStorageAlerts.report(it)
                            onWarning(it.message ?: "Could not ${action.lowercase()} the folder.")
                        }
                },
                onDismiss = { folderTransfer = null }
            )
        }
    }

    renameGroupId?.let { groupId ->
        val group = snapshot.groups.firstOrNull { it.id == groupId }
        val renameAvailable = group != null && BackupEditor.isGroupNameAvailable(
            snapshot, renameGroupName, group.parentId, groupId
        )
        DesktopFormDialog(
            onDismissRequest = { renameGroupId = null; renameGroupName = "" },
            title = { Text("Rename Topic folder") },
            text = {
                Column {
                    OutlinedTextField(
                        value = renameGroupName,
                        onValueChange = { renameGroupName = it },
                        label = { Text("Folder name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (renameGroupName.isNotBlank() && !renameAvailable) {
                        Text("A folder with this name already exists here", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = renameAvailable,
                    onClick = {
                        onChanged(BackupEditor.renameGroup(snapshot, groupId, renameGroupName))
                        renameGroupId = null
                        renameGroupName = ""
                    }
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { renameGroupId = null; renameGroupName = "" }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showBulkColorDialog) {
        DesktopFormDialog(
            onDismissRequest = { showBulkColorDialog = false },
            title = { Text("Colour selected points") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    topicColors.forEach { color ->
                        OutlinedButton(
                            onClick = {
                                onChanged(
                                    BackupEditor.updatePlacements(
                                        snapshot,
                                        selectedPlacementIds,
                                        color = color
                                    )
                                )
                                selectedPlacementIds = emptySet()
                                showBulkColorDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.outlinedButtonColors(containerColor = topicColor(color))
                        ) {
                            val meaning = if (color == "WHITE") "Nothing special"
                            else snapshot.colorLegend[color] ?: "Not defined"
                            Text("${color.lowercase().replaceFirstChar { it.uppercase() }} — $meaning")
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showBulkColorDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showGroupDialog) {
        val groupNameAvailable = BackupEditor.isGroupNameAvailable(snapshot, groupName, groupDialogParent)
        DesktopFormDialog(
            onDismissRequest = { showGroupDialog = false },
            title = { Text(if (groupDialogParent == null) "New topic folder" else "New subfolder") },
            text = { Column { OutlinedTextField(groupName, { groupName = it }, label = { Text("Folder name") }); if (groupName.isNotBlank() && !groupNameAvailable) Text("A folder with this name already exists here", color = MaterialTheme.colorScheme.error) } },
            confirmButton = {
                TextButton(enabled = groupNameAvailable, onClick = {
                    val updated = BackupEditor.createGroup(snapshot, groupName, groupDialogParent)
                    onChanged(updated)
                    groupDialogParent?.let { expandedGroupIds = expandedGroupIds + it }
                    if (selectedGroupId == null) selectedGroupId = updated.groups.lastOrNull()?.id
                    groupName = ""
                    showGroupDialog = false
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showGroupDialog = false }) { Text("Cancel") } }
        )
    }

    pendingAttachment?.let { (groupId, source) ->
        val zipAttachment = TopicAttachmentFiles.isZip(source.name)
        var heading by remember(groupId, source) { mutableStateOf("") }
        var notes by remember(groupId, source) { mutableStateOf("") }
        val folderExists = snapshot.groups.any { it.id == groupId }
        DesktopFormDialog(
            onDismissRequest = { pendingAttachment = null },
            title = { Text(if (zipAttachment) "Add ZIP archive" else "Add attachment") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = heading,
                        onValueChange = { heading = it },
                        label = { Text("Heading") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = notes,
                        onValueChange = { notes = it },
                        label = { Text(if (zipAttachment) "Notes about this ZIP archive (optional)"
                            else "Notes about this file or image (optional)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(source.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!folderExists) Text("This folder is no longer available.", color = MaterialTheme.colorScheme.error)
                    else if (readOnly) Text("Resolve the newer cloud version to add this file.")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !readOnly && folderExists && heading.isNotBlank(),
                    onClick = {
                        if (DesktopBattery.lowPercent() != null) {
                            onWarning(DesktopBattery.attachmentBlocked)
                            return@TextButton
                        }
                        runCatching {
                            BackupEditor.addAttachment(snapshot, groupId, source, notes, heading = heading.trim())
                        }.onSuccess { updated ->
                            if (updated !== snapshot) {
                                onChanged(updated)
                                pendingAttachment = null
                            }
                        }.onFailure {
                            DeviceStorageAlerts.report(it)
                            onWarning(it.message ?: "Could not add this attachment.")
                        }
                    }
                ) { Text(if (zipAttachment) "Add ZIP" else "Add attachment") }
            },
            dismissButton = {
                TextButton(onClick = { pendingAttachment = null }) { Text("Cancel") }
            }
        )
    }

    if (showLegendDialog) {
        DesktopFormDialog(
            onDismissRequest = { showLegendDialog = false },
            title = { Text("Topic colour legend") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Select a colour, then add or edit what it means.")
                    topicColors.forEach { color ->
                        val meaning = if (color == "WHITE") {
                            "Nothing special"
                        } else {
                            snapshot.colorLegend[color] ?: "Not defined"
                        }
                        OutlinedButton(
                            enabled = color != "WHITE",
                            onClick = {
                                legendColor = color
                                legendMeaning = snapshot.colorLegend[color].orEmpty()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = topicColor(color)
                            )
                        ) { Text("${color.lowercase().replaceFirstChar { it.uppercase() }} — $meaning") }
                    }
                    OutlinedTextField(
                        value = legendMeaning,
                        onValueChange = { legendMeaning = it },
                        enabled = legendColor != "WHITE",
                        label = { Text("Meaning of ${legendColor.lowercase()}") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = legendColor != "WHITE",
                    onClick = {
                        onChanged(BackupEditor.updateLegend(snapshot, legendColor, legendMeaning))
                        showLegendDialog = false
                    }
                ) { Text("Save meaning") }
            },
            dismissButton = {
                TextButton(onClick = { showLegendDialog = false }) { Text("Close") }
            }
        )
    }

    pointDialogMode?.let { mode ->
        AlertDialog(
            onDismissRequest = { pointDialogMode = null; pointNotes = "" },
            title = { Text(if (mode == "TEXT") "New text point" else "New link point") },
            text = {
                DesktopScrollColumn(
                    label = "Topic editor scrollbar",
                    modifier = Modifier.heightIn(max = 620.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(pointTitle, { pointTitle = it }, label = { Text("Title") })
                    if (mode == "TEXT") {
                        DesktopRichTextField(
                            value = pointRichBody,
                            onValueChange = { pointRichBody = it },
                            label = "Text"
                        )
                    } else {
                        OutlinedTextField(
                            pointBody,
                            { pointBody = it },
                            label = { Text("Web link") }
                        )
                        OutlinedTextField(
                            pointNotes,
                            { pointNotes = it },
                            label = { Text("Notes about this link (optional)") }
                        )
                    }
                }
            },
            confirmButton = {
                val canAdd = selectedGroupId != null &&
                    if (mode == "TEXT") pointRichBody.text.isNotBlank() else pointBody.isNotBlank()
                TextButton(enabled = canAdd, onClick = {
                    val groupId = selectedGroupId ?: return@TextButton
                    val updated = if (mode == "TEXT") {
                        BackupEditor.addTextPoint(
                            snapshot,
                            groupId,
                            pointTitle,
                            pointRichBody.text,
                            TopicRichText.encode(pointRichBody)
                        )
                    } else {
                        BackupEditor.addLinkPoint(snapshot, groupId, pointTitle, pointBody, pointNotes)
                    }
                    onChanged(updated)
                    pointTitle = ""
                    pointBody = ""
                    pointRichBody = TextFieldValue("")
                    pointNotes = ""
                    pointDialogMode = null
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { pointDialogMode = null; pointNotes = "" }) { Text("Cancel") } }
        )
    }

    DesktopSplitPane(sidebarWidth.dp) { visibleSidebarWidth ->
        if (reading.topicsFolders) {
        Card(Modifier.width(visibleSidebarWidth).fillMaxHeight(),
            colors = CardDefaults.cardColors(containerColor = pcCardColor(), contentColor = MaterialTheme.colorScheme.onSurface)) {
            Column(Modifier.fillMaxSize().padding(7.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Topic folders", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        groupDialogParent = null
                        showGroupDialog = true
                    }) { Text("+ Folder") }
                }
                Spacer(Modifier.height(4.dp))
                DesktopScrollColumn(
                    label = "Topic folders scrollbar",
                    modifier = Modifier.weight(1f).fillMaxWidth()
                ) {
                    filteredVisibleGroups.forEach { (group, depth) ->
                        val hasChildren = filteredGroups.any { it.parentId == group.id }
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(start = minOf((depth * 9).dp, visibleSidebarWidth * .30f), top = 1.dp, bottom = 1.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (hasChildren) {
                                TextButton(
                                    onClick = {
                                        expandedGroupIds = if (group.id in expandedGroupIds) {
                                            expandedGroupIds - group.id
                                        } else {
                                            expandedGroupIds + group.id
                                        }
                                    },
                                    modifier = Modifier.width(28.dp).heightIn(min = 28.dp),
                                    contentPadding = PaddingValues(0.dp)
                                ) {
                                    Text(if (group.id in expandedGroupIds) "▾" else "▸", fontSize = 13.sp)
                                }
                            } else {
                                Spacer(Modifier.width(28.dp))
                            }
                            val buttonModifier = Modifier.weight(1f).heightIn(min = 30.dp)
                            val label = "📁 ${group.name}"
                            if (selectedGroupId == group.id) {
                                Button(
                                    onClick = { selectedGroupId = group.id },
                                    modifier = buttonModifier,
                                    contentPadding = PaddingValues(horizontal = 7.dp, vertical = 2.dp)
                                ) { Text(label, fontSize = 12.sp) }
                            } else {
                                OutlinedButton(
                                    onClick = { selectedGroupId = group.id },
                                    modifier = buttonModifier,
                                    contentPadding = PaddingValues(horizontal = 7.dp, vertical = 2.dp)
                                ) { Text(label, fontSize = 12.sp) }
                            }
                            TextButton(
                                onClick = { folderActionGroupId = group.id },
                                modifier = Modifier.width(30.dp).heightIn(min = 28.dp),
                                contentPadding = PaddingValues(0.dp)
                            ) { Text("⋮", fontSize = 16.sp) }
                        }
                    }
                }
            }
        }

        Box(
            Modifier.width(8.dp).fillMaxHeight()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        change.consume()
                        sidebarWidth = (sidebarWidth + dragAmount).coerceIn(190f, 520f)
                    }
                }
        )

        }
        val selected = snapshot.groups.firstOrNull { it.id == selectedGroupId }
        Column(Modifier.weight(1f).fillMaxHeight().padding(start = 12.dp)) {
            DesktopScrollRow("Topics toolbar scrollbar", minimumWidth = 380.dp) {
                Text(
                    if (searchMode) "Search results (${placements.size})" else selected?.name ?: "Select a topic",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                PcAction(if (reading.topicsFolders) "Hide folders" else "Folders", {
                    readingPreferences.update { it.copy(topicsFolders = !it.topicsFolders) }
                })
                PcAction("View", { showDisplay = true })
                PcAction(if (showTopicTools) "Tools ▴" else "Tools ▾", { showTopicTools = !showTopicTools })
                if (recording) {
                    Button(onClick = { finishTopicRecording() }, playSound = false) { Text("■ Stop recording") }
                }
                if (pendingTopicAudio != null) {
                    TextButton(onClick = { saveTopicAudio() }) { Text("Retry saving recording") }
                }
            }
            if (multipleFolders) Text("Open a folder to reorder points.", fontSize = 12.sp)
            if (showTopicTools) BoxWithConstraints(Modifier.fillMaxWidth()) {
                DesktopScrollColumn("Topic tools scrollbar", Modifier.heightIn(max = maxHeight * .48f)) {
                    if (!searchMode) selected?.let { group ->
                        DesktopScrollRow("Topic folder actions scrollbar",
                            verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = {
                                renameGroupId = group.id
                                renameGroupName = group.name
                            }) { Text("Rename folder") }
                            TextButton(onClick = {
                                folderTransfer = group.id to TopicFolderTransferMode.MOVE
                            }) { Text("Move to…") }
                            TextButton(onClick = {
                                folderTransfer = group.id to TopicFolderTransferMode.COPY
                            }) { Text("Copy to…") }
                            TextButton(onClick = {
                                groupDialogParent = group.id
                                showGroupDialog = true
                            }) { Text("+ Subfolder") }
                            TextButton(onClick = { pointNotes = ""; pointTitle = ""; pointRichBody = TextFieldValue(""); pointDialogMode = "TEXT" }) { Text("+ Text") }
                            TextButton(onClick = { pointNotes = ""; pointDialogMode = "LINK" }) { Text("+ Link") }
                            TextButton(enabled = !readOnly, onClick = {
                                if (DesktopBattery.lowPercent() != null) {
                                    onWarning(DesktopBattery.attachmentBlocked)
                                    return@TextButton
                                }
                                chooseAttachment()?.let { file ->
                                    runCatching { DeviceStorage.requireSpace(snapshot.libraryRoot, file.length()) }
                                        .onSuccess { pendingAttachment = group.id to file }
                                        .onFailure {
                                            DeviceStorageAlerts.report(it)
                                            onWarning(it.message ?: "Could not add this attachment.")
                                        }
                                }
                            }) { Text("+ File") }
                            TextButton(enabled = !readOnly, onClick = {
                                if (DesktopBattery.lowPercent() != null) {
                                    onWarning(DesktopBattery.attachmentBlocked)
                                    return@TextButton
                                }
                                chooseAttachment(zipOnly = true)?.let { file ->
                                    runCatching {
                                        require(file.isFile && TopicAttachmentFiles.isZip(file.name)) {
                                            "Choose a ZIP archive (.zip)."
                                        }
                                        DeviceStorage.requireSpace(snapshot.libraryRoot, file.length())
                                    }.onSuccess { pendingAttachment = group.id to file }.onFailure {
                                        DeviceStorageAlerts.report(it)
                                        onWarning(it.message ?: "Could not add this ZIP archive.")
                                    }
                                }
                            }) { Text("+ ZIP") }
                            if (!recording && pendingTopicAudio == null) {
                                TextButton(playSound = false, onClick = {
                                    runCatching { recorder.start() }
                                        .onSuccess {
                                            recordingGroup = group.id
                                            recording = true
                                        }.onFailure {
                                            DeviceStorageAlerts.report(it)
                                            onWarning(it.message ?: "Microphone unavailable.")
                                        }
                                }) { Text("● Record") }
                            }
                            TextButton(onClick = { pendingGroupDeleteId = group.id }) {
                                Text("Delete folder", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    DesktopScrollRow("Topic expansion tools scrollbar", verticalAlignment = Alignment.CenterVertically) {
                        PcAction("Expand points", {
                            val ids = placements.map { it.id }.toSet()
                            expandedPointIds = expandedPointIds + ids
                            collapsedDetailedPointIds = collapsedDetailedPointIds - ids
                        })
                        PcAction("Collapse points", {
                            val ids = placements.map { it.id }.toSet()
                            if (jumpExpandedPointId?.let(ids::contains) == true) jumpExpandedPointId = null
                            expandedPointIds = expandedPointIds - ids
                            collapsedDetailedPointIds = collapsedDetailedPointIds + ids
                        })
                        PcAction("Expand folders", { expandedGroupIds = snapshot.groups.map { it.id }.toSet() })
                        PcAction("Collapse folders", { expandedGroupIds = emptySet() })
                    }
                    Card(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                topicColors.joinToString(" · ") { color ->
                                    val meaning = if (color == "WHITE") "Nothing special"
                                    else snapshot.colorLegend[color] ?: "Not defined"
                                    "${color.lowercase().replaceFirstChar { it.uppercase() }}: $meaning"
                                },
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                legendColor = "RED"
                                legendMeaning = snapshot.colorLegend["RED"].orEmpty()
                                showLegendDialog = true
                            }) { Text("Edit legend") }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    TopicActionStrip("Topic filter actions scrollbar") {
                        OutlinedButton(onClick = { showFilterColorDialog = true }) {
                            Text(filterColor?.let { "🎨 ${it.lowercase().replaceFirstChar { value -> value.uppercase() }}" } ?: "🎨 Filter by colour")
                        }
                        OutlinedButton(onClick = {
                            filterStarred = !filterStarred
                        }) { Text(if (filterStarred) "★ Starred only" else "☆ Filter by star") }
                        if (filtering) {
                            TextButton(onClick = {
                                filterColor = null
                                filterStarred = false
                                if (searchMode) onSearchQueryChange("")
                            }) { Text(if (searchMode) "Clear search / filters" else "Clear filters") }
                            Text("Edits update this filtered list immediately.", fontSize = 12.sp)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    TopicActionStrip("Topic selection actions scrollbar") {
                        val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = .68f)
                        val actionColors = ButtonDefaults.outlinedButtonColors(disabledContentColor = muted)
                        Text("Selected points: ${selectedPlacementIds.size}", fontSize = 12.sp)
                        OutlinedButton(
                            colors = actionColors,
                            enabled = placements.isNotEmpty() && selectedPlacementIds.size != placements.size,
                            onClick = { selectedPlacementIds = placements.mapTo(mutableSetOf()) { it.id } },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp)
                        ) { Text("Select all", fontSize = 12.sp) }
                        OutlinedButton(
                            colors = actionColors,
                            enabled = selectedPlacementIds.isNotEmpty(),
                            onClick = { selectedPlacementIds = emptySet() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp)
                        ) { Text("Clear", fontSize = 12.sp) }
                        OutlinedButton(
                            colors = actionColors,
                            enabled = selectedPlacementIds.isNotEmpty(),
                            onClick = {
                                onChanged(BackupEditor.updatePlacements(snapshot, selectedPlacementIds, important = true))
                                selectedPlacementIds = emptySet()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp)
                        ) { Text("★ Star", fontSize = 12.sp) }
                        OutlinedButton(
                            colors = actionColors,
                            enabled = selectedPlacementIds.isNotEmpty(),
                            onClick = {
                                onChanged(BackupEditor.updatePlacements(snapshot, selectedPlacementIds, important = false))
                                selectedPlacementIds = emptySet()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp)
                        ) { Text("Unstar", fontSize = 12.sp) }
                        OutlinedButton(
                            colors = actionColors,
                            enabled = selectedPlacementIds.isNotEmpty(),
                            onClick = { showBulkColorDialog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp)
                        ) { Text("Color", fontSize = 12.sp) }
                        Button(
                            enabled = selectedPlacementIds.isNotEmpty(),
                            onClick = { pendingPointDeleteIds = selectedPlacementIds },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFC62828),
                                disabledContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .06f),
                                disabledContentColor = muted
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp)
                        ) { Text("🗑 Delete", fontSize = 12.sp) }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            DesktopLazyColumn(
                label = "Topic points scrollbar",
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = pointsListState,
                verticalArrangement = Arrangement.spacedBy(reading.topicsMode.gap.dp)
            ) {
                itemsIndexed(placements, key = { _, placement -> placement.id }) { index, placement ->
                    itemById[placement.itemId]?.let { item ->
                        val linkedNote = item.target?.let { target ->
                            snapshot.notes.firstOrNull {
                                it.audioFile?.name == File(target).name ||
                                    it.id == File(target).nameWithoutExtension
                            }
                        }
                        val goToSource = {
                            selectedGroupId = placement.groupId
                            expandedGroupIds = expandedGroupIds + topicGroupAndAncestorIds(snapshot.groups, placement.groupId)
                            onSearchQueryChange("")
                        }
                        ContextMenuArea(
                            items = {
                                if (searchMode) listOf(ContextMenuItem("Go to source", goToSource)) else emptyList()
                            }
                        ) {
                            Column {
                                if (searchMode) {
                                    val group = snapshot.groups.firstOrNull { it.id == placement.groupId }
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            group?.let { topicGroupPath(snapshot.groups, it) }.orEmpty(),
                                            modifier = Modifier.weight(1f),
                                            fontSize = 12.sp
                                        )
                                        TextButton(onClick = goToSource) { Text("Go to source") }
                                    }
                                }
                                val savedExpanded = if (reading.topicsMode == PcReadingMode.DETAILED)
                                    placement.id !in collapsedDetailedPointIds else placement.id in expandedPointIds
                                TopicPointCard(
                                    snapshot = snapshot,
                                    item = item,
                                    placement = placement,
                                    serialNumber = index + 1,
                                    onMoveUp = if (canReorder && index > 0) ({ movePoint(index, -1) }) else null,
                                    onMoveDown = if (canReorder && index < placements.lastIndex) ({ movePoint(index, 1) }) else null,
                                    selected = placement.id in selectedPlacementIds,
                                    highlighted = pointHighlight?.first == placement.id,
                                    detailExpanded = placement.id == jumpExpandedPointId || savedExpanded,
                                    onExpandedChange = { expanded ->
                                        if (jumpExpandedPointId == placement.id) jumpExpandedPointId = null
                                        expandedPointIds = if (expanded) expandedPointIds + placement.id else expandedPointIds - placement.id
                                        collapsedDetailedPointIds = if (expanded) collapsedDetailedPointIds - placement.id else collapsedDetailedPointIds + placement.id
                                    },
                                    onSelectedChange = { selected ->
                                        selectedPlacementIds = if (selected) selectedPlacementIds + placement.id
                                        else selectedPlacementIds - placement.id
                                    },
                                    linkedNote = linkedNote,
                                    audioPlayer = audioPlayer,
                                    onChanged = onChanged,
                                    onRequestLink = {
                                        linkPlacementId = placement.id
                                        linkPickerGroupId = null
                                    },
                                    onGoToOriginalNote = linkedNote?.takeUnless { it.topicOnly }?.let { note ->
                                        { onGoToOriginalNote(note) }
                                    },
                                    onRequestDelete = { pendingPointDeleteIds = setOf(placement.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun DesktopRichTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    label: String
) {
    var bold by remember { mutableStateOf(false) }
    var italic by remember { mutableStateOf(false) }
    var underline by remember { mutableStateOf(false) }
    var strike by remember { mutableStateOf(false) }
    var bullets by remember { mutableStateOf(false) }
    var font by remember { mutableStateOf<FontFamily?>(null) }
    var textColor by remember { mutableStateOf(Color.Unspecified) }
    var lastSelection by remember { mutableStateOf<TextRange?>(null) }

    fun formattingValue(): TextFieldValue = if (!value.selection.collapsed) value
        else lastSelection?.let { value.copy(selection = it) } ?: value

    OutlinedTextField(
        value = value,
        onValueChange = { proposed ->
            if (!proposed.selection.collapsed) lastSelection = proposed.selection
            val hasTypingStyle = bold || italic || underline || strike ||
                font != null || textColor != Color.Unspecified
            val decoration = when {
                underline && strike -> TextDecoration.combine(
                    listOf(TextDecoration.Underline, TextDecoration.LineThrough)
                )
                underline -> TextDecoration.Underline
                strike -> TextDecoration.LineThrough
                else -> null
            }
            val typingStyle = if (hasTypingStyle) {
                SpanStyle(
                    fontWeight = FontWeight.Bold.takeIf { bold },
                    fontStyle = FontStyle.Italic.takeIf { italic },
                    textDecoration = decoration,
                    fontFamily = font,
                    color = textColor
                )
            } else null
            var next = TopicRichText.reconcileEdit(value, proposed, typingStyle)
            next = TopicRichText.continueBullets(value, next, bullets)
            onValueChange(next)
        },
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Color(0xFFF7F8FA), unfocusedContainerColor = Color(0xFFF7F8FA),
            focusedTextColor = Color(0xFF172331), unfocusedTextColor = Color(0xFF172331),
            cursorColor = Color(0xFF28536B), unfocusedLabelColor = Color(0xFF425668))
    )
    Text("Select text, then apply formatting:", fontSize = 12.sp)
    DesktopScrollRow("Topic text formatting scrollbar", horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = {
            val target = formattingValue()
            val enabled = if (target.selection.collapsed) !bold else !TopicRichText.selectionIsBold(target)
            if (!target.selection.collapsed) onValueChange(TopicRichText.setBold(target, enabled))
            bold = enabled
        }) { Text(if (bold) "✓ B" else "B", fontWeight = FontWeight.Bold) }
        TextButton(onClick = {
            val target = formattingValue()
            val enabled = if (target.selection.collapsed) !italic else !TopicRichText.selectionIsItalic(target)
            if (!target.selection.collapsed) onValueChange(TopicRichText.setItalic(target, enabled))
            italic = enabled
        }) { Text(if (italic) "✓ I" else "I", fontStyle = FontStyle.Italic) }
        TextButton(onClick = {
            val target = formattingValue()
            val enabled = if (target.selection.collapsed) !underline else !TopicRichText.selectionIsUnderlined(target)
            if (!target.selection.collapsed) onValueChange(TopicRichText.setUnderline(target, enabled))
            underline = enabled
        }) { Text(if (underline) "✓ U" else "U", textDecoration = TextDecoration.Underline) }
        TextButton(onClick = {
            val target = formattingValue()
            val enabled = if (target.selection.collapsed) !strike else !TopicRichText.selectionIsStruck(target)
            if (!target.selection.collapsed) onValueChange(TopicRichText.setStrike(target, enabled))
            strike = enabled
        }) { Text(if (strike) "✓ S" else "S", textDecoration = TextDecoration.LineThrough) }
        TextButton(onClick = {
            bullets = !bullets
            if (bullets) onValueChange(TopicRichText.bullets(formattingValue()))
        }) { Text(if (bullets) "✓ • List" else "• List") }
    }
    DesktopScrollRow("Topic font choices scrollbar", horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = {
            font = FontFamily.Serif
            onValueChange(TopicRichText.apply(formattingValue(), SpanStyle(fontFamily = font)))
        }) { Text(if (font == FontFamily.Serif) "✓ Serif" else "Serif") }
        TextButton(onClick = {
            font = FontFamily.Monospace
            onValueChange(TopicRichText.apply(formattingValue(), SpanStyle(fontFamily = font)))
        }) { Text(if (font == FontFamily.Monospace) "✓ Mono" else "Mono") }
        TextButton(onClick = {
            font = FontFamily.Cursive
            onValueChange(TopicRichText.apply(formattingValue(), SpanStyle(fontFamily = font)))
        }) { Text(if (font == FontFamily.Cursive) "✓ Script" else "Script") }
    }
    DesktopScrollRow("Topic text colours scrollbar", horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(
            "Black" to Color.Black,
            "Red" to Color(0xFFC62828),
            "Blue" to Color(0xFF1565C0),
            "Green" to Color(0xFF2E7D32),
            "Purple" to Color(0xFF6A1B9A)
        ).forEach { (name, color) ->
            TextButton(onClick = {
                textColor = color
                onValueChange(TopicRichText.apply(formattingValue(), SpanStyle(color = color)))
            }) {
                Text(if (textColor == color) "✓ $name" else name, color = pcStatusColor(color, androidx.compose.ui.graphics.lerp(color, Color.White, .70f)), fontSize = 11.sp)
            }
        }
    }
}

// Place the backdrop inside the scroller so only the controls cover the artwork.
@Composable
internal fun TopicActionStrip(label: String, content: @Composable RowScope.() -> Unit) {
    DesktopScrollRow(label) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = content
            )
        }
    }
}

@Composable
private fun PointMoveArrow(pointNumber: Int, up: Boolean, action: (() -> Unit)?) {
    val tint = if (up) pcStatusColor(Color(0xFF006958), Color(0xFF79E8CB))
        else pcStatusColor(Color(0xFF69399C), Color(0xFFE0BFFF))
    TextButton(
        enabled = action != null,
        onClick = { action?.invoke() },
        modifier = Modifier.size(48.dp).semantics {
            contentDescription = if (up) "Move point $pointNumber up" else "Move point $pointNumber down"
        },
        colors = ButtonDefaults.textButtonColors(contentColor = tint),
        contentPadding = PaddingValues(0.dp)
    ) {
        val color = LocalContentColor.current
        Canvas(Modifier.size(20.dp)) {
            val tip = Offset(center.x, size.height * (if (up) .12f else .88f))
            val shoulder = tip.y + size.height * (if (up) .31f else -.31f)
            val stroke = 2.dp.toPx()
            drawLine(color, tip, Offset(center.x, size.height - tip.y), stroke, StrokeCap.Round)
            drawLine(color, tip, Offset(size.width * .19f, shoulder), stroke, StrokeCap.Round)
            drawLine(color, tip, Offset(size.width * .81f, shoulder), stroke, StrokeCap.Round)
        }
    }
}

@Composable
private fun TopicPointCard(
    snapshot: BackupSnapshot,
    item: DesktopTopicItem,
    placement: DesktopTopicPlacement,
    serialNumber: Int,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    selected: Boolean,
    highlighted: Boolean,
    detailExpanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectedChange: (Boolean) -> Unit,
    linkedNote: DesktopNote?,
    audioPlayer: DesktopAudioPlayer,
    onChanged: (BackupSnapshot) -> Unit,
    onRequestLink: () -> Unit,
    onGoToOriginalNote: (() -> Unit)?,
    onRequestDelete: () -> Unit
) {
    val reading = LocalPcReading.current.settings
    val mode = reading.topicsMode
    var showColorDialog by remember(placement.id) { mutableStateOf(false) }
    var showEditDialog by remember(placement.id) { mutableStateOf(false) }
    var editTitle by remember(placement.id, item.title) { mutableStateOf(item.title) }
    var editUrl by remember(placement.id, item.target) {
        mutableStateOf(item.target.takeIf { item.type == "LINK" }.orEmpty())
    }
    var linkUnavailable by remember(placement.id, item.target) { mutableStateOf(false) }
    var replacementWarning by remember(placement.id) { mutableStateOf<String?>(null) }
    val initialBody = if (item.type == "TEXT") item.text.orEmpty()
        else item.additionalNotes ?: item.text.orEmpty()
    var editBody by remember(placement.id, item.richText, initialBody) {
        mutableStateOf(TopicRichText.decode(initialBody, item.richText))
    }
    var editBold by remember(placement.id) { mutableStateOf(false) }
    var editItalic by remember(placement.id) { mutableStateOf(false) }
    var editUnderline by remember(placement.id) { mutableStateOf(false) }
    var editStrike by remember(placement.id) { mutableStateOf(false) }
    var lastEditSelection by remember(placement.id) { mutableStateOf<TextRange?>(null) }
    var editBullets by remember(placement.id) { mutableStateOf(false) }
    var editFont by remember(placement.id) { mutableStateOf<FontFamily?>(null) }
    var editTextColor by remember(placement.id) { mutableStateOf(Color.Unspecified) }

    fun formattingValue(): TextFieldValue = if (!editBody.selection.collapsed) editBody
        else lastEditSelection?.let { editBody.copy(selection = it) } ?: editBody

    val playback = audioPlayer.state
    val isCurrent = playback.file != null && playback.file?.name == linkedNote?.audioFile?.name
    val expanded = detailExpanded || isCurrent
    val linkedBrowseUrl = linkedNote?.let(::noteBrowseUrl)
    val zipAttachment = item.type == "ATTACHMENT" && TopicAttachmentFiles.isZip(item.target)
    val originalMissing = item.type == "RECORDING" &&
        (linkedNote == null || linkedNote.audioFile?.let {
            it.isFile || DesktopMediaStorage.isCloudOnly(snapshot, it)
        } != true)
    if (showColorDialog) {
        DesktopFormDialog(
            onDismissRequest = { showColorDialog = false },
            title = { Text("Choose point colour") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    topicColors.forEach { color ->
                        OutlinedButton(
                            onClick = {
                                onChanged(BackupEditor.updatePlacement(snapshot, placement.id, color = color))
                                showColorDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.outlinedButtonColors(containerColor = topicColor(color))
                        ) {
                            val meaning = if (color == "WHITE") "Nothing special"
                            else snapshot.colorLegend[color] ?: "Not defined"
                            Text("${color.lowercase().replaceFirstChar { it.uppercase() }} — $meaning")
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showColorDialog = false }) { Text("Cancel") }
            }
        )
    }
    if (showEditDialog) {
        AlertDialog(
            onDismissRequest = { showEditDialog = false },
            title = { Text("Edit Topic point") },
            text = {
                DesktopScrollColumn(
                    label = "Topic point editor scrollbar",
                    modifier = Modifier.heightIn(max = 620.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = editTitle,
                        onValueChange = { editTitle = it },
                        label = { Text("Heading") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (item.type == "LINK") {
                        OutlinedTextField(editUrl, { editUrl = it }, label = { Text("Link URL") }, modifier = Modifier.fillMaxWidth())
                    }
                    Text("Select text, then apply formatting:", fontSize = 12.sp)
                    DesktopScrollRow("Point text formatting scrollbar", horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = {
                            val target = formattingValue()
                            val enabled = if (target.selection.collapsed) !editBold
                                else !TopicRichText.selectionIsBold(target)
                            if (!target.selection.collapsed) editBody = TopicRichText.setBold(target, enabled)
                            editBold = enabled
                        }) { Text(if (editBold) "✓ B" else "B", fontWeight = FontWeight.Bold) }
                        TextButton(onClick = {
                            val target = formattingValue()
                            val enabled = if (target.selection.collapsed) !editItalic
                                else !TopicRichText.selectionIsItalic(target)
                            if (!target.selection.collapsed) editBody = TopicRichText.setItalic(target, enabled)
                            editItalic = enabled
                        }) { Text(if (editItalic) "✓ I" else "I", fontStyle = FontStyle.Italic) }
                        TextButton(onClick = {
                            val target = formattingValue()
                            val enabled = if (target.selection.collapsed) !editUnderline
                                else !TopicRichText.selectionIsUnderlined(target)
                            if (!target.selection.collapsed) editBody = TopicRichText.setUnderline(target, enabled)
                            editUnderline = enabled
                        }) { Text(if (editUnderline) "✓ U" else "U", textDecoration = TextDecoration.Underline) }
                        TextButton(onClick = {
                            val target = formattingValue()
                            val enabled = if (target.selection.collapsed) !editStrike
                                else !TopicRichText.selectionIsStruck(target)
                            if (!target.selection.collapsed) editBody = TopicRichText.setStrike(target, enabled)
                            editStrike = enabled
                        }) { Text(if (editStrike) "✓ S" else "S", textDecoration = TextDecoration.LineThrough) }
                        TextButton(onClick = {
                            editBullets = !editBullets
                            if (editBullets) editBody = TopicRichText.bullets(editBody)
                        }) { Text(if (editBullets) "✓ • List" else "• List") }
                    }
                    DesktopScrollRow("Point font choices scrollbar", horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { editFont = FontFamily.Serif; editBody = TopicRichText.apply(formattingValue(), SpanStyle(fontFamily = editFont)) }) { Text(if (editFont == FontFamily.Serif) "✓ Serif" else "Serif") }
                        TextButton(onClick = { editFont = FontFamily.Monospace; editBody = TopicRichText.apply(formattingValue(), SpanStyle(fontFamily = editFont)) }) { Text(if (editFont == FontFamily.Monospace) "✓ Mono" else "Mono") }
                        TextButton(onClick = { editFont = FontFamily.Cursive; editBody = TopicRichText.apply(formattingValue(), SpanStyle(fontFamily = editFont)) }) { Text(if (editFont == FontFamily.Cursive) "✓ Script" else "Script") }
                    }
                    DesktopScrollRow("Point text colours scrollbar", horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(
                            "Black" to Color.Black,
                            "Red" to Color(0xFFC62828),
                            "Blue" to Color(0xFF1565C0),
                            "Green" to Color(0xFF2E7D32),
                            "Purple" to Color(0xFF6A1B9A)
                        ).forEach { (name, color) ->
                            TextButton(onClick = {
                                editTextColor = color
                                editBody = TopicRichText.apply(formattingValue(), SpanStyle(color = color))
                            }) {
                                Text(if (editTextColor == color) "✓ $name" else name, color = pcStatusColor(color, androidx.compose.ui.graphics.lerp(color, Color.White, .70f)), fontSize = 11.sp)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = editBody,
                        onValueChange = { proposed ->
                            val hasTypingStyle = editBold || editItalic || editUnderline || editStrike ||
                                editFont != null || editTextColor != Color.Unspecified
                            val typingStyle = if (hasTypingStyle) {
                                SpanStyle(
                                        fontWeight = FontWeight.Bold.takeIf { editBold },
                                        fontStyle = FontStyle.Italic.takeIf { editItalic },
                                        textDecoration = when {
                                            editUnderline && editStrike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                                            editUnderline -> TextDecoration.Underline
                                            editStrike -> TextDecoration.LineThrough
                                            else -> null
                                        },
                                        fontFamily = editFont,
                                        color = editTextColor
                                    )
                            } else null
                            var next = TopicRichText.reconcileEdit(editBody, proposed, typingStyle)
                            next = TopicRichText.continueBullets(editBody, next, editBullets)
                            editBody = next
                            if (!next.selection.collapsed) lastEditSelection = next.selection
                        },
                        label = { Text(if (item.type == "TEXT") "Text" else "Additional text") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Color(0xFFF7F8FA), unfocusedContainerColor = Color(0xFFF7F8FA),
                            focusedTextColor = Color(0xFF172331), unfocusedTextColor = Color(0xFF172331),
                            cursorColor = Color(0xFF28536B), unfocusedLabelColor = Color(0xFF425668))
                    )
                    Text("The original media transcript remains unchanged.", fontSize = 11.sp)
                    if (item.type == "ATTACHMENT") {
                        OutlinedButton(onClick = {
                            replacementWarning = null
                            if (DesktopBattery.lowPercent() != null) {
                                replacementWarning = DesktopBattery.attachmentBlocked
                            } else chooseAttachment()?.let { replacement ->
                                if (DesktopBattery.lowPercent() != null) {
                                    replacementWarning = DesktopBattery.attachmentBlocked
                                } else {
                                    runCatching { BackupEditor.replaceAttachment(snapshot, item.id, replacement) }
                                        .onSuccess(onChanged).onFailure {
                                            DeviceStorageAlerts.report(it)
                                            replacementWarning = it.message ?: "Could not replace this attachment."
                                        }
                                }
                            }
                        }) { Text("Replace attachment") }
                        replacementWarning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onChanged(
                        BackupEditor.updateEditablePoint(
                            snapshot = snapshot,
                            itemId = item.id,
                            title = editTitle,
                            body = editBody.text,
                            linkUrl = editUrl,
                            richText = TopicRichText.encode(editBody)
                        )
                    )
                    showEditDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showEditDialog = false }) { Text("Cancel") }
            }
        )
    }
    Card(
        modifier = Modifier.fillMaxWidth().clickable {
            DesktopInteractionSounds.playClick()
            onExpandedChange(!detailExpanded)
        },
        colors = CardDefaults.cardColors(containerColor = topicColor(placement.color), contentColor = MaterialTheme.colorScheme.onSurface),
        border = if (highlighted) androidx.compose.foundation.BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
            else pcReadingBorder(mode)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = mode.padding.dp, vertical = (mode.padding / 2).dp),
            verticalArrangement = Arrangement.spacedBy(mode.gap.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stacked = maxWidth < 228.dp + 136.dp * LocalDensity.current.fontScale
                val controls: @Composable () -> Unit = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { onExpandedChange(!detailExpanded) },
                            modifier = Modifier.size(48.dp).semantics {
                                contentDescription = if (expanded) "Collapse point $serialNumber" else "Expand point $serialNumber"
                            },
                            contentPadding = PaddingValues(0.dp)
                        ) { Text(if (expanded) "▴" else "▾", fontSize = 16.sp) }
                        PointMoveArrow(serialNumber, up = true, action = onMoveUp)
                        PointMoveArrow(serialNumber, up = false, action = onMoveDown)
                    }
                }
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = selected, onCheckedChange = onSelectedChange)
                        Text(
                            "$serialNumber. ${item.title}",
                            fontWeight = FontWeight.Bold,
                            fontSize = if (mode == PcReadingMode.COMPACT) 14.sp else 16.sp,
                            maxLines = if (expanded) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                            color = if (originalMissing) MaterialTheme.colorScheme.error
                            else if (linkedBrowseUrl != null) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                            textDecoration = if (originalMissing) TextDecoration.LineThrough else TextDecoration.None,
                            modifier = Modifier.weight(1f).then(
                                if (linkedBrowseUrl != null) Modifier.clickable {
                                    DesktopInteractionSounds.playClick()
                                    openUrl(linkedBrowseUrl)
                                }
                                else Modifier
                            )
                        )
                        if (placement.important) {
                            Text("★", color = pcStatusColor(Color(0xFF8A6100), Color(0xFFFFD466)), fontSize = 18.sp)
                        }
                        if (!stacked) controls()
                    }
                    if (stacked) Box(Modifier.align(Alignment.End).horizontalScroll(rememberScrollState())) { controls() }
                }
            }
            if (originalMissing) {
                Text(
                    "Original Notes recording is missing — restore it from backup to reactivate this point.",
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp
                )
            }
            if (expanded) {
                ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp)) {
                val pointBody = if (item.type == "TEXT") item.text else item.additionalNotes ?: item.text
                DesktopScrollRow("Point copy actions scrollbar", horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { copyText(item.title) }) { Text("Copy title") }
                    pointBody?.takeIf(String::isNotBlank)?.let { pointText ->
                        OutlinedButton(onClick = { copyText(pointText) }) { Text("Copy text") }
                    }
                    linkedNote?.transcript?.takeIf(String::isNotBlank)?.let { transcript ->
                        OutlinedButton(onClick = { copyText(transcript) }) { Text("Copy transcript") }
                    }
                    linkedNote?.sourceUrl?.let {
                        linkedBrowseUrl?.let { url ->
                            OutlinedButton(onClick = { copyText(url) }) { Text("Copy link") }
                        }
                    }
                    item.target?.takeIf { item.type == "LINK" }?.let { url ->
                        OutlinedButton(onClick = { copyText(url) }) { Text("Copy link") }
                    }
                }
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Type: ${if (zipAttachment) "ZIP archive" else item.type}", fontSize = 12.sp)
                        if (item.type == "ATTACHMENT") {
                            Text("File: ${item.attachmentDisplayName()}", fontSize = 12.sp)
                        }
                        pointBody?.takeIf(String::isNotBlank)?.let { body ->
                            if (item.type != "TEXT") Text("Additional notes", fontWeight = FontWeight.SemiBold)
                            Text(pcReadableRichText(TopicRichText.decode(body, item.richText).annotatedString,
                                topicColor(placement.color), MaterialTheme.colorScheme.onSurface))
                        }
                    }
                }
                linkedNote?.let { note ->
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("Source: ${note.sourceApp}", fontSize = 12.sp)
                            Text("Title: ${note.title}", fontSize = 12.sp)
                            note.module?.let { Text("Module: $it", fontSize = 12.sp) }
                            note.chapter?.let { Text("Chapter / episode: $it", fontSize = 12.sp) }
                            note.author?.let { Text("Author / channel: $it", fontSize = 12.sp) }
                            note.playbackPositionMs?.let { Text("Media position: ${formatPosition(it)}", fontSize = 12.sp) }
                            Text("Recorded: ${formatTime(note.recordedAtEpochMs)}", fontSize = 12.sp)
                            Text("Origin: ${note.originDeviceName ?: "Legacy / unknown device"}", fontSize = 11.sp)
                            note.typedNote?.takeIf(String::isNotBlank)?.let {
                                Text("Typed note", fontWeight = FontWeight.SemiBold)
                                Text(it)
                            }
                        }
                    }
                    Text("Transcription: ${note.transcriptionStatus}", fontSize = 12.sp)
                    note.transcript?.takeIf(String::isNotBlank)?.let { transcript ->
                        SelectionContainer {
                            PlaybackTranscript(
                                transcript = transcript,
                                segments = note.transcriptSegments,
                                positionMs = if (isCurrent) playback.positionMs else 0L,
                                followPlayback = isCurrent && playback.playing
                            )
                        }
                    }
                    note.sourceUrl?.let {
                        linkedBrowseUrl?.let { url ->
                            OutlinedButton(onClick = { openUrl(url) }) { Text("Open media at this time") }
                        }
                    }
                }
                if (item.type == "RECORDING") {
                    linkedNote?.takeUnless { it.textOnly }?.audioFile?.let { target ->
                        DesktopMediaActions(snapshot, target, audioPlayer, allowExport = true)
                    }
                } else if (item.type == "ATTACHMENT") {
                    resolveTarget(snapshot, item)?.let { target -> DesktopMediaActions(snapshot, target) }
                }
                if (isCurrent && playback.durationMs > 0L) {
                    Slider(
                        value = playback.positionMs.coerceAtMost(playback.durationMs).toFloat(),
                        onValueChange = { audioPlayer.seek(it.toLong()) },
                        valueRange = 0f..playback.durationMs.toFloat()
                    )
                    Text("${formatPosition(playback.positionMs)} / ${formatPosition(playback.durationMs)}")
                }
                if (item.type == "LINK") {
                    Button(onClick = {
                        linkUnavailable = runCatching {
                            val uri = TopicLink.parse(item.target)
                            check(Desktop.isDesktopSupported())
                            if (uri.scheme.equals("file", ignoreCase = true)) Desktop.getDesktop().open(File(uri))
                            else Desktop.getDesktop().browse(uri)
                        }.isFailure
                    }) { Text("Open link") }
                    if (linkUnavailable) Text(TopicLink.unavailable, color = MaterialTheme.colorScheme.error)
                }
                DesktopScrollRow("Point actions scrollbar", horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        onChanged(BackupEditor.updatePlacement(snapshot, placement.id, important = !placement.important))
                    }) { Text(if (placement.important) "Unstar" else "Star") }
                    TextButton(onClick = { showColorDialog = true }) { Text("Color") }
                    TextButton(onClick = {
                        editTitle = item.title
                        editUrl = item.target.takeIf { item.type == "LINK" }.orEmpty()
                        val body = if (item.type == "TEXT") item.text.orEmpty()
                        else item.additionalNotes ?: item.text.orEmpty()
                        editBody = TopicRichText.decode(body, item.richText)
                        editBold = false; editItalic = false; editUnderline = false
                        editBullets = false; editFont = null; editTextColor = Color.Unspecified
                        showEditDialog = true
                    }) {
                        Text("Edit point")
                    }
                    TextButton(onClick = onRequestLink) { Text("Link to another folder") }
                    TextButton(
                        enabled = onGoToOriginalNote != null,
                        onClick = { onGoToOriginalNote?.invoke() }
                    ) { Text("Go to original note") }
                    TextButton(onClick = onRequestDelete) { Text("Remove") }
                }
                }
            } else {
                if (zipAttachment) Text("ZIP archive", fontSize = 12.sp)
                if (mode != PcReadingMode.COMPACT) (item.additionalNotes ?: item.text)?.takeIf(String::isNotBlank)?.let {
                    Text(it, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (!originalMissing && item.type == "RECORDING") linkedNote?.takeUnless { it.textOnly }?.audioFile?.let {
                    DesktopMediaActions(snapshot, it, audioPlayer, compact = true)
                }
            }
        }
    }
}

private fun topicGroupPath(groups: List<DesktopTopicGroup>, group: DesktopTopicGroup): String {
    val names = mutableListOf(group.name)
    var parentId = group.parentId
    val visited = mutableSetOf(group.id)
    while (parentId != null && visited.add(parentId)) {
        val parent = groups.firstOrNull { it.id == parentId } ?: break
        names += parent.name
        parentId = parent.parentId
    }
    return names.asReversed().joinToString(" › ")
}

private fun topicGroupAndAncestorIds(groups: List<DesktopTopicGroup>, groupId: String): Set<String> {
    val ids = mutableSetOf<String>()
    var current: String? = groupId
    while (current != null && ids.add(current)) {
        current = groups.firstOrNull { it.id == current }?.parentId
    }
    return ids
}

internal fun wildcardMatches(query: String, text: String): Boolean {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return true
    val expression = trimmed.split('*').joinToString(".*") { Regex.escape(it) }
    return Regex(expression, RegexOption.IGNORE_CASE).containsMatchIn(text)
}

private fun noteMatchesSearch(note: DesktopNote, query: String): Boolean = wildcardMatches(
    query,
    listOfNotNull(
        note.sourceApp,
        note.title,
        note.module,
        note.chapter,
        note.author,
        note.typedNote,
        note.transcript,
        note.sourceUrl
    ).joinToString("\n")
)

private fun topicPointMatchesSearch(
    item: DesktopTopicItem,
    linkedNote: DesktopNote?,
    query: String
): Boolean = wildcardMatches(
    query,
    listOfNotNull(
        item.title,
        item.text,
        item.additionalNotes,
        if (item.type == "ATTACHMENT") item.attachmentDisplayName() else null,
        item.target?.let { File(it).name },
        linkedNote?.sourceApp,
        linkedNote?.title,
        linkedNote?.module,
        linkedNote?.chapter,
        linkedNote?.author,
        linkedNote?.typedNote,
        linkedNote?.transcript
    ).joinToString("\n")
)

internal fun topicPlacementMatches(
    placement: DesktopTopicPlacement,
    color: String?,
    starredOnly: Boolean
): Boolean = (color == null || placement.color == color) && (!starredOnly || placement.important)

internal fun topicRelevantGroupIds(
    groups: List<DesktopTopicGroup>,
    placements: List<DesktopTopicPlacement>
): Set<String> = placements.mapTo(mutableSetOf()) { it.groupId }.apply {
    var changed: Boolean
    do {
        changed = false
        groups.filter { it.id in this }.mapNotNull { it.parentId }.forEach { parent ->
            if (add(parent)) changed = true
        }
    } while (changed)
}

@Composable
private fun PlaybackTranscript(
    transcript: String,
    segments: List<DesktopTranscriptSegment>,
    positionMs: Long,
    followPlayback: Boolean
) {
    if (segments.isEmpty()) {
        DesktopScrollColumn(
            label = "Transcript scrollbar",
            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)
                .background(MaterialTheme.colorScheme.surface),
            contentModifier = Modifier.padding(8.dp)
        ) {
            Text(transcript)
        }
        return
    }
    val activeIndex = segments.indexOfLast { positionMs >= it.startMs }
        .coerceAtLeast(0)
        .coerceAtMost(segments.lastIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(activeIndex, followPlayback) {
        if (followPlayback) listState.animateScrollToItem(activeIndex)
    }
    DesktopLazyColumn(
        label = "Transcript scrollbar",
        state = listState,
        modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)
            .background(MaterialTheme.colorScheme.surface)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        items(segments.size) { index ->
            val segment = segments[index]
            val active = index == activeIndex
            Text(
                text = if (active) highlightedSegment(segment, positionMs) else buildAnnotatedString {
                    append(segment.text)
                },
                modifier = Modifier.fillMaxWidth()
                    .background(if (active) pcStatusColor(Color(0xFFFFF3C4), Color(0xFF493A1D)) else Color.Transparent)
                    .padding(4.dp)
            )
        }
    }
}

private fun highlightedSegment(
    segment: DesktopTranscriptSegment,
    positionMs: Long
) = buildAnnotatedString {
    append(segment.text)
    val words = Regex("""\S+""").findAll(segment.text).toList()
    if (words.isEmpty()) return@buildAnnotatedString
    val duration = (segment.endMs - segment.startMs).coerceAtLeast(1L)
    val progress = ((positionMs - segment.startMs).toDouble() / duration.toDouble())
        .coerceIn(0.0, 0.999999)
    val word = words[(progress * words.size).toInt()]
    addStyle(
        SpanStyle(
            background = Color(0xFFFFD54F),
            color = Color(0xFF1F1F1F),
            fontWeight = FontWeight.Bold
        ),
        word.range.first,
        word.range.last + 1
    )
}

@Composable
private fun UserManualScreen() {
    DesktopScrollColumn(
        label = "User manual scrollbar",
        modifier = Modifier.fillMaxSize(),
        contentModifier = Modifier.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        ManualSection(
            "What Rider Notes PC does",
            "The Windows companion reads the same full backup used by the Android app. " +
                "It displays Notes and Topics, plays recordings with synchronized transcripts, " +
                "adds typed notes at the current Windows media position, and edits Topic folders and points."
        )
        ManualSection(
            "Recommended synchronization — Google Drive for Desktop",
            "1. Install Google Drive for Desktop and allow the Rider Notes cloud folder to synchronize.\n" +
                "2. In this app, open RiderNotes_Full_Backup.zip directly from that synchronized folder.\n" +
                "3. Before an edit, Rider Notes checks RiderNotes_Sync_State.json for a newer device revision.\n" +
                "4. After an edit, Sync now turns red. Press it to update the delta index, changed objects, and revision marker.\n" +
                "5. A green result means the local synchronized-folder files were updated. Drive for Desktop uploads them automatically.\n" +
                "6. Wait for Google Drive to finish uploading before using Rider Notes on the phone."
        )
        ManualSection(
            "Manual Chrome download and upload",
            "This method works, but it is manual. First upload local changes on the phone. Download " +
                "the complete Rider Notes folder: RiderNotes_Full_Backup.zip, RiderNotes_Sync_State.json, " +
                "RiderNotes_Delta_Index.json, and RiderNotes_Delta_Objects. Open the ZIP, make changes, " +
                "and press Sync now in the PC app. Upload the changed index, state file, and newly " +
                "created delta objects back to the original Drive folder; the recovery ZIP is normally unchanged. " +
                "Do not delete the old files first: use Google Drive's replace option for files with matching names. " +
                "Do not use the phone during this transfer, and wait for the upload to finish before reopening it."
        )
        ManualSection(
            "Cloud conflict choices",
            "Merge both keeps independently created notes, recordings, attachments, groups, and points from both devices. " +
                "Use cloud discards the unsynchronized PC working copy. Keep PC as base deliberately replaces the cloud base. " +
                "Merge both is normally the safest option."
        )
        ManualSection(
            "Adding a media note",
            "Play a supported source on Windows and click Add media note, or use the Rider Notes tray icon. " +
                "The PC pauses the active media and fills the available title, creator, album/course, chapter, and position. " +
                "Review the fields, type the note, and save it."
        )
        ManualSection(
            "Notes and Topics",
            "Notes are grouped by source and title. Expand a note to view metadata, transcript, playback controls, and source link. " +
                "Use the note checkboxes for Select all or Delete selected, or use the trash icon on a source/title heading to delete that entire category. " +
                "The most recent deletion can be restored with Undo before synchronization. " +
                "Use ⋮ to add the recording to an existing Topic folder or create a new folder/subfolder. " +
                "Topics can contain text, links, files, recordings, stars, colours, and ordered points. " +
                "Use the arrows beside the expand button to move a point up or down one place in its folder. " +
                "Give files and images a heading when you add them. Expand a point to see its filename. " +
                "Every point has a serial number and checkbox. Selected points can be coloured, starred, unstarred, or deleted together. " +
                "All deletion actions ask Yes/No first. Deleting a Topic folder also removes its subfolders and Topic placements, " +
                    "but preserves original media recordings that still belong to Notes. " +
                "Color opens the full palette; Edit legend defines each colour's meaning. Undo reverses the most recent PC edit before synchronization."
        )
        ManualSection(
            "Changing the active backup",
            "The complete active ZIP path is always shown at the top. Open ZIP or Change ZIP selects another full backup and completely reloads Notes, Topics, revision status, playback, selections, and the one-step Undo history from that file."
        )
        ManualSection(
            "Startup and system tray",
            "Startup: On creates a Windows Startup shortcut, so Rider Notes launches automatically after Windows sign-in. " +
                "Closing the window keeps it available in the notification-area tray. Use the tray menu to open the app, " +
                "add a media note, or exit completely. Startup does not start Android synchronization by itself; Drive for Desktop must also be running."
        )
        ManualSection(
            "Safe device switching",
            "Finish and synchronize changes on one device before editing on another. The PC checks every few seconds, " +
                "checks again when an edit is committed, and checks once more before publishing. " +
                "These checks can see cloud changes only after Google Drive for Desktop has downloaded them."
        )
    }
}

@Composable
private fun ManualSection(title: String, body: String) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(body)
        }
    }
}

private fun desktopTopicPath(snapshot: BackupSnapshot, group: DesktopTopicGroup): String {
    val names = mutableListOf(group.name)
    var parentId = group.parentId
    while (parentId != null) {
        val parent = snapshot.groups.firstOrNull { it.id == parentId } ?: break
        names.add(0, parent.name)
        parentId = parent.parentId
    }
    return names.joinToString(" › ")
}

private val topicFolderOrder = compareBy<DesktopTopicGroup, String>(String.CASE_INSENSITIVE_ORDER) { it.name.trim() }
    .thenBy { it.order }

internal fun visibleTopicGroups(
    groups: List<DesktopTopicGroup>,
    expandedIds: Set<String>
): List<Pair<DesktopTopicGroup, Int>> {
    val byParent = groups.groupBy { it.parentId }
    val output = mutableListOf<Pair<DesktopTopicGroup, Int>>()
    fun visit(parentId: String?, depth: Int) {
        byParent[parentId].orEmpty().sortedWith(topicFolderOrder).forEach { group ->
            output += group to depth
            if (group.id in expandedIds) visit(group.id, depth + 1)
        }
    }
    visit(null, 0)
    return output
}

private fun resolveTarget(snapshot: BackupSnapshot, item: DesktopTopicItem): File? {
    val target = item.target ?: return null
    val direct = File(snapshot.libraryRoot, target)
    if (direct.isFile || DesktopMediaStorage.isCloudOnly(snapshot, direct)) return direct
    return snapshot.extractedRoot.walkTopDown().firstOrNull { it.isFile && it.name == File(target).name }
}

private fun chooseBackup(): File? {
    val chooser = JFileChooser().apply {
        dialogTitle = "Open Rider Notes full backup"
        fileFilter = FileNameExtensionFilter("Rider Notes ZIP backups", "zip")
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

private fun chooseSecondaryBackup(currentPath: String?): File? {
    val chooser = JFileChooser().apply {
        dialogTitle = "Choose Cloud 2 Rider Notes mirror"
        fileFilter = FileNameExtensionFilter("Rider Notes ZIP backups", "zip")
        selectedFile = currentPath?.let(::File) ?: File("RiderNotes_Full_Backup.zip")
    }
    if (chooser.showSaveDialog(null) != JFileChooser.APPROVE_OPTION) return null
    val selected = chooser.selectedFile.absoluteFile
    return if (selected.extension.equals("zip", ignoreCase = true)) {
        selected
    } else {
        File(selected.parentFile, "${selected.name}.zip")
    }
}

private fun replacePrimaryBackup(primary: File, secondary: File) {
    require(secondary.isFile) { "Cloud 2 backup is unavailable" }
    primary.parentFile?.mkdirs()
    if (primary.isFile) {
        val safetyFolder = File(
            System.getProperty("user.home"),
            "RiderNotesPC/safety_backups"
        ).apply { mkdirs() }
        val safety = File(
            safetyFolder,
            "${primary.nameWithoutExtension}_before_cloud2_${System.currentTimeMillis()}.zip"
        )
        Files.copy(primary.toPath(), safety.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
    val temp = File(primary.parentFile, ".${primary.name}.restore.tmp")
    Files.copy(secondary.toPath(), temp.toPath(), StandardCopyOption.REPLACE_EXISTING)
    runCatching {
        Files.move(
            temp.toPath(),
            primary.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE
        )
    }.getOrElse {
        Files.move(temp.toPath(), primary.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
    val secondaryState = File(secondary.parentFile, SyncManifestCodec.SIBLING_FILE_NAME)
    val primaryState = File(primary.parentFile, SyncManifestCodec.SIBLING_FILE_NAME)
    if (secondaryState.isFile) {
        Files.copy(
            secondaryState.toPath(),
            primaryState.toPath(),
            StandardCopyOption.REPLACE_EXISTING
        )
    } else {
        BackupImporter.import(primary).syncManifest?.let { SyncManifestCodec.write(primaryState, it) }
    }
    val secondaryIndex = File(secondary.parentFile, DesktopDeltaCloudTransport.INDEX_FILE)
    val primaryIndex = File(primary.parentFile, DesktopDeltaCloudTransport.INDEX_FILE)
    if (secondaryIndex.isFile) {
        Files.copy(secondaryIndex.toPath(), primaryIndex.toPath(), StandardCopyOption.REPLACE_EXISTING)
        val secondaryObjects = File(
            secondary.parentFile,
            DesktopDeltaCloudTransport.OBJECT_DIRECTORY
        )
        val primaryObjects = File(
            primary.parentFile,
            DesktopDeltaCloudTransport.OBJECT_DIRECTORY
        ).apply { mkdirs() }
        secondaryObjects.walkTopDown().filter(File::isFile).forEach { source ->
            Files.copy(
                source.toPath(),
                File(primaryObjects, source.name).toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }
}

private fun chooseAttachment(zipOnly: Boolean = false): File? {
    val chooser = JFileChooser().apply {
        dialogTitle = if (zipOnly) "Add ZIP archive to this topic" else "Add file to this topic"
        if (zipOnly) {
            fileFilter = FileNameExtensionFilter("ZIP archives (*.zip)", "zip")
            isAcceptAllFileFilterUsed = false
        }
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

private fun openFile(file: File) = runCatching {
    check(file.isFile) { "Attachment was not found." }
    check(Desktop.isDesktopSupported()) { "Opening files is not supported on this computer." }
    val desktop = Desktop.getDesktop()
    check(desktop.isSupported(Desktop.Action.OPEN)) { "Opening files is not supported on this computer." }
    desktop.open(file)
}

private fun openUrl(url: String) = runCatching {
    if (Desktop.isDesktopSupported()) Desktop.getDesktop().browse(java.net.URI(url))
}

private fun copyText(value: String) = runCatching {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(value), null)
}

private fun saveFileCopy(source: File) = runCatching {
    val chooser = JFileChooser().apply {
        dialogTitle = "Download recording"
        selectedFile = File(source.name)
    }
    if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
        DeviceStorage.copy(source, chooser.selectedFile)
    }
}

private val topicColors = listOf("WHITE", "RED", "YELLOW", "GREEN", "BLUE", "PURPLE")

private fun desktopUploadFailureState(storageFull: Boolean) =
    if (storageFull) DesktopDestinationSyncState.STORAGE_FULL else DesktopDestinationSyncState.FAILED

@Composable
private fun topicColor(name: String): Color = when (name.uppercase(Locale.ROOT)) {
    "RED" -> pcStatusColor(Color(0xFFFFE5E5), Color(0xFF542C32))
    "YELLOW" -> pcStatusColor(Color(0xFFFFF6CC), Color(0xFF4A3F22))
    "GREEN" -> pcStatusColor(Color(0xFFE5F6E5), Color(0xFF244637))
    "BLUE" -> pcStatusColor(Color(0xFFE4F0FF), Color(0xFF273D5E))
    "PURPLE" -> pcStatusColor(Color(0xFFF1E7FF), Color(0xFF47355D))
    else -> pcCardColor()
}

@Composable
private fun DesktopCloudStatusCard(
    label: String,
    status: DesktopDestinationStatus
) {
    val (icon, color) = when (status.state) {
        DesktopDestinationSyncState.COMPLETED -> "✓" to pcStatusColor(Color(0xFF2E7D32), Color(0xFF9EE3A9))
        DesktopDestinationSyncState.FAILED,
        DesktopDestinationSyncState.STORAGE_FULL -> "✕" to pcStatusColor(Color(0xFFC62828), Color(0xFFFFB4AB))
        DesktopDestinationSyncState.SYNCING -> "↥" to pcStatusColor(Color(0xFFD81B60), Color(0xFFFFB1D0))
        DesktopDestinationSyncState.PENDING -> "!" to pcStatusColor(Color(0xFF8A6D00), Color(0xFFFFD466))
        DesktopDestinationSyncState.NOT_CONFIGURED -> "○" to
            MaterialTheme.colorScheme.onSurfaceVariant
    }
    val stateLabel = when (status.state) {
        DesktopDestinationSyncState.COMPLETED -> "Folder updated"
        DesktopDestinationSyncState.FAILED -> "Failed"
        DesktopDestinationSyncState.STORAGE_FULL -> "Storage full"
        DesktopDestinationSyncState.SYNCING -> "Writing"
        DesktopDestinationSyncState.PENDING -> "Pending"
        DesktopDestinationSyncState.NOT_CONFIGURED -> "Not configured"
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            Text(
                "$icon $label: $stateLabel" +
                    status.updatedAtEpochMs?.let { " · ${formatTime(it)}" }.orEmpty(),
                color = color,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp
            )
            if (status.state != DesktopDestinationSyncState.NOT_CONFIGURED) {
                Text(status.message, color = color, fontSize = 11.sp)
            }
        }
    }
}

private fun formatTime(epochMs: Long): String =
    SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.getDefault()).format(Date(epochMs))

private fun formatPosition(positionMs: Long): String {
    val totalSeconds = positionMs / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = totalSeconds % 3_600L / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%d:%02d".format(minutes, seconds)
}

private fun formatPositionInput(positionMs: Long): String = formatPosition(positionMs)

private fun parsePositionInput(value: String): Long? {
    val trimmed = value.trim()
    if (trimmed.isBlank()) return null
    val parts = trimmed.split(':')
    val totalSeconds = when (parts.size) {
        1 -> parts.single().toDoubleOrNull() ?: return null
        2 -> {
            val minutes = parts[0].toLongOrNull() ?: return null
            val seconds = parts[1].toDoubleOrNull() ?: return null
            minutes * 60.0 + seconds
        }
        3 -> {
            val hours = parts[0].toLongOrNull() ?: return null
            val minutes = parts[1].toLongOrNull() ?: return null
            val seconds = parts[2].toDoubleOrNull() ?: return null
            hours * 3_600.0 + minutes * 60.0 + seconds
        }
        else -> return null
    }
    return (totalSeconds * 1_000.0).toLong().takeIf { it >= 0L }
}

private fun noteBrowseUrl(note: DesktopNote): String? {
    DesktopYouTubeLinks.atPosition(
        note.sourceApp,
        note.sourceUrl,
        note.playbackPositionMs
    )?.let { return it }
    val query = java.net.URLEncoder.encode(
        listOfNotNull(note.title, note.author).joinToString(" "),
        Charsets.UTF_8
    )
    return when {
        note.sourceApp.contains("YouTube Music", ignoreCase = true) ->
            "https://music.youtube.com/search?q=$query"
        note.sourceApp.contains("YouTube", ignoreCase = true) ->
            "https://www.youtube.com/results?search_query=$query"
        else -> null
    }
}
