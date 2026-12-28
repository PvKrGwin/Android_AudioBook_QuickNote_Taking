package com.praveen.ridernotes

import com.praveen.ridernotes.common.DeviceStorage
import com.praveen.ridernotes.appearance.*
import com.praveen.ridernotes.common.DeviceStorageDialog
import com.praveen.ridernotes.common.DeviceStorageWarning
import com.praveen.ridernotes.common.LocalButtonClickEffect
import com.praveen.ridernotes.common.UploadMailState
import com.praveen.ridernotes.common.uploadMailOrigin
import com.praveen.ridernotes.recording.PhoneStorageFeedback

import com.praveen.ridernotes.recording.PhoneBattery

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.app.StatusBarManager
import android.content.ClipData
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.provider.DocumentsContract
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import com.praveen.ridernotes.common.ClickEffectButton as Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import com.praveen.ridernotes.common.ClickEffectOutlinedButton as OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.praveen.ridernotes.common.ClickEffectTextButton as TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import com.praveen.ridernotes.input.BleButtonAccessibilityService
import com.praveen.ridernotes.cloud.CloudSyncManager
import com.praveen.ridernotes.cloud.PendingDeviceSignals
import com.praveen.ridernotes.cloud.CloudRevision
import com.praveen.ridernotes.cloud.PendingChangeSummaryBuilder
import com.praveen.ridernotes.cloud.PendingChangeRow
import com.praveen.ridernotes.cloud.PendingChangeTarget
import com.praveen.ridernotes.cloud.PendingChangeTarget.NoteArea
import com.praveen.ridernotes.cloud.CloudRevisionNotReady
import com.praveen.ridernotes.cloud.CloudRecordingUnavailable
import com.praveen.ridernotes.common.TranscriptEditor
import com.praveen.ridernotes.common.ChangeDetails
import com.praveen.ridernotes.common.DialogScrollColumn
import com.praveen.ridernotes.cloud.PendingChangeSummary
import com.praveen.ridernotes.common.TranscriptEdits
import com.praveen.ridernotes.cloud.DeltaChangeJournal
import com.praveen.ridernotes.cloud.DeltaEntityKind
import com.praveen.ridernotes.cloud.PhoneMediaStorage
import com.praveen.ridernotes.common.MediaStorageDialog
import kotlinx.coroutines.launch
import org.json.JSONObject
import com.praveen.ridernotes.cloud.SyncRevisionStore
import com.praveen.ridernotes.cloud.sameLinkedCloudFolder
import com.praveen.ridernotes.input.ButtonEvent
import com.praveen.ridernotes.input.ButtonEventStore
import com.praveen.ridernotes.input.RemoteButtonConfig
import com.praveen.ridernotes.input.GestureActionConfig
import com.praveen.ridernotes.input.RemotePressPatternDetector
import com.praveen.ridernotes.media.MediaControlGateway
import com.praveen.ridernotes.lifecycle.MainActivityEntryViewModel
import com.praveen.ridernotes.media.DeferredNotePlaybackRequest
import com.praveen.ridernotes.media.SharedMediaLinkStore
import com.praveen.ridernotes.media.YouTubeSourceLink
import com.praveen.ridernotes.recording.HandsFreeSession
import com.praveen.ridernotes.recording.NoteBackupRestore
import com.praveen.ridernotes.recording.SavedVoiceNote
import com.praveen.ridernotes.recording.SavedVoiceNoteRepository
import com.praveen.ridernotes.recording.RecordingController
import com.praveen.ridernotes.recording.ControlLease
import com.praveen.ridernotes.recording.ControlOwner
import com.praveen.ridernotes.recording.ControlOperation
import com.praveen.ridernotes.recording.ControlPhase
import com.praveen.ridernotes.recording.ControlOwnership
import com.praveen.ridernotes.recording.RiderRecordTileService
import com.praveen.ridernotes.recording.RiderMissedWakeTileService
import com.praveen.ridernotes.recording.PlaybackHighlightedTranscript
import com.praveen.ridernotes.recording.VoiceRecordingService
import com.praveen.ridernotes.transcription.ScribTranscriber
import com.praveen.ridernotes.transcription.TranscriptionBacklog
import com.praveen.ridernotes.transcription.TranscriptionQueueSummary
import com.praveen.ridernotes.topics.TopicLibraryRepository
import com.praveen.ridernotes.topics.TopicLibraryScreen
import com.praveen.ridernotes.topics.TopicLibrary
import com.praveen.ridernotes.topics.TopicGroup
import com.praveen.ridernotes.voice.AssistantVoiceLaunch
import com.praveen.ridernotes.voice.HandsFreeListeningBanner
import com.praveen.ridernotes.voice.HandsFreeListeningSettings
import com.praveen.ridernotes.voice.VoiceCommand
import com.praveen.ridernotes.voice.VoiceCommandFeedback
import com.praveen.ridernotes.voice.VoiceCommandListener
import com.praveen.ridernotes.voice.VoiceCommandStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private enum class InitialNotes { LOADING, READY, FAILED }

class MainActivity : ComponentActivity() {
    private val foregroundEntryPolicy by lazy {
        androidx.lifecycle.ViewModelProvider(this)[MainActivityEntryViewModel::class.java].policy
    }
    private val detectorEnabled = mutableStateOf(false)
    private val microphoneEnabled = mutableStateOf(false)
    private val voiceCommandPreferences by lazy { getSharedPreferences("rider_voice_commands", MODE_PRIVATE) }
    private val voiceCommandsAvailable = mutableStateOf(false)
    private val voiceCommandsOnOpen = mutableStateOf(false)
    private val listeningForVoiceCommand = mutableStateOf(false)
    private val voiceRecordingActive = mutableStateOf(false)
    private val voiceCommandMessage = mutableStateOf<String?>(null)
    private val voiceCommandListener by lazy { VoiceCommandListener(this) }
    private val voiceCommandFeedback by lazy { VoiceCommandFeedback(this) }
    private val voiceCommandHandler = Handler(Looper.getMainLooper())
    private var voiceCommandSession: VoiceCommandSession? = null
    private var voiceFeedbackLease: ControlLease? = null
    private var voiceFeedbackPlaying = false
    private var voiceLaunchPending: VoiceLaunch? = null
    private var assistantRecordingSessionId: String? = null
    private val startLaunchVoiceCommand = Runnable {
        val launch = voiceLaunchPending ?: return@Runnable
        if (voiceCommandScreenReady()) {
            voiceLaunchPending = null
            val assistantOpened = launch == VoiceLaunch.ASSISTANT
            if (voiceCommandsOnOpen.value && (assistantOpened || hasMicrophonePermission())) {
                listenForVoiceCommand(assistantOpened)
            }
        }
    }
    private val scribStatus = mutableStateOf("")
    private val transcriptionLanguage =
        mutableStateOf(ScribTranscriber.LANGUAGE_ENGLISH)
    private val autoTranscriptionRetry = mutableStateOf(true)
    private val transcriptionQueueSummary = mutableStateOf(TranscriptionQueueSummary.from(emptyList()))
    private val transcriptionBacklogMessage = mutableStateOf("")
    private val transcriptionBacklogBusy = mutableStateOf(false)
    private var transcriptionCloudChecksInFlight = 0
    private var transcriptionSnapshotChange = false
    private var transcriptionForeground = false
    private var transcriptionDownloadMessageActive = false
    private val transcriptionBacklog: TranscriptionBacklog by lazy {
        TranscriptionBacklog(this, ::transcriptionResumeLocked) {
            if (!isDestroyed) {
                transcriptionBacklogMessage.value = transcriptionBacklog.statusMessage()
                transcriptionBacklogBusy.value = transcriptionBacklog.isBusy()
                if (cloudResolutionProgress.value == null && !transcriptionSnapshotChange && !importingNotesBackup) {
                    requestNoteDisplay()
                }
            }
        }
    }
    private val backupStatus = mutableStateOf("")
    private val cloudSyncStatus = mutableStateOf(
        CloudSyncManager.Status(null, CloudSyncManager.Mode.OFF, "")
    )
    private val cloudConflict = mutableStateOf<CloudRevision?>(null)
    private data class TopicRecordingRequest(val groupId: String, val index: Int?, val lease: ControlLease)
    private var pendingTopicRecordingRequest: TopicRecordingRequest? = null
    private val recordingBusy = mutableStateOf(recordingBlocksCloudReview())
    private val cloudSyncCompletionHandler = Handler(Looper.getMainLooper())
    private val pendingDevicePoll = object : Runnable {
        override fun run() {
            PendingDeviceSignals.requestExchange(this@MainActivity)
            cloudSyncCompletionHandler.postDelayed(this, 15_000L)
        }
    }
    private val settleCloudSyncCompletion = Runnable {
        CloudSyncManager.settleCompletedIfReady(this)
        cloudSyncStatus.value = CloudSyncManager.status(this)
    }
    private val scribStatusListener: () -> Unit = {
        if (!isDestroyed && cloudResolutionProgress.value == null && !transcriptionSnapshotChange && !importingNotesBackup) {
            requestNoteDisplay()
        }
    }
    private val cloudStatusPreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            runOnUiThread {
                val status = CloudSyncManager.status(this)
                val previousState = cloudSyncStatus.value.syncState
                cloudSyncStatus.value = status
                if (status.pendingRemote != null) ScribTranscriber.suspendQueue(this)
                val reviewed = cloudConflict.value
                if (reviewed != null && cloudResolutionProgress.value == null) {
                    val synced = SyncRevisionStore.lastSyncedRevision(this)
                    cloudConflict.value = SyncRevisionStore.pendingRemote(this)
                        ?.takeUnless { it.revisionId == synced }
                }
                cloudSyncCompletionHandler.removeCallbacks(settleCloudSyncCompletion)
                if (status.syncState == CloudSyncManager.SyncState.COMPLETED) {
                    val remaining = CloudSyncManager.settleCompletedIfReady(this)
                    if (remaining > 0L) {
                        cloudSyncCompletionHandler.postDelayed(
                            settleCloudSyncCompletion,
                            remaining
                        )
                    } else {
                        cloudSyncStatus.value = CloudSyncManager.status(this)
                    }
                }
                if (previousState != status.syncState) transcriptionBacklog.requestScan()
            }
        }
    private val cloudNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        private var connection: Pair<Boolean, Boolean>? = null

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val next = validated to capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            if (next == connection) return
            connection = next
            if (validated) PendingDeviceSignals.requestExchange(this@MainActivity)
            runOnUiThread { cloudSyncStatus.value = CloudSyncManager.status(this@MainActivity) }
        }

        override fun onLost(network: Network) {
            connection = null
            runOnUiThread { cloudSyncStatus.value = CloudSyncManager.status(this@MainActivity) }
        }
    }
    private val sharedLinkStatus = mutableStateOf("")
    private val remoteSetupStatus = mutableStateOf("")
    private val gestureActions = mutableStateOf<Map<RemotePressPatternDetector.Gesture, GestureActionConfig.Action>>(emptyMap())
    private val fnTileSetupStatus = mutableStateOf("")
    private val quickTileSetupStatus = mutableStateOf(
        "Add Rider Record to Quick Settings for recording without Beauty-R1"
    )
    private var remoteTraining = false
    private var remoteTrainingDevice: String? = null
    private val remoteTrainingSignals = linkedSetOf<String>()
    private var remoteTrainingPresses = 0
    private val remoteSetupHandler = Handler(Looper.getMainLooper())
    private val remoteTrainingTimeout = Runnable {
        if (remoteTraining) {
            remoteTraining = false
            RemoteButtonConfig.setTraining(this, false)
            remoteSetupStatus.value =
                "Training timed out after 15 seconds; previous remote kept"
        }
    }
    private var pendingExportNotes: List<SavedVoiceNote> = emptyList()
    private var importingNotesBackup = false

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { destination ->
        if (destination != null) exportPendingNotes(destination)
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { source ->
        if (source != null) importBackup(source)
    }
    private val downloadedRecordingLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { source ->
        val requested = requestedCloudRecording
        requestedCloudRecording = null
        if (source != null && requested != null && cloudResolutionProgress.value == null) {
            val revision = cloudConflict.value ?: SyncRevisionStore.pendingRemote(this)
            if (revision != null && revision.revisionId == requested.first) {
                if (downloadedRecordingsRevision != revision.revisionId) downloadedRecordings.clear()
                downloadedRecordingsRevision = revision.revisionId
                downloadedRecordings[requested.second] = source
                cloudConflict.value = revision
                resolveCloudRevision(revision, merge = true)
            }
        }
    }

    private val cloudFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { destination ->
        destination?.let {
            saveCloudFolderSelection(it, CloudSyncManager.Destination.PRIMARY)
        }
    }
    private val secondaryCloudFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { destination ->
        destination?.let {
            saveCloudFolderSelection(it, CloudSyncManager.Destination.SECONDARY)
        }
    }
    private val savedNotes = mutableStateOf<List<SavedVoiceNote>>(emptyList())
    private val topicNotes = mutableStateOf<List<SavedVoiceNote>>(emptyList())
    private val initialNotes = mutableStateOf(InitialNotes.LOADING)
    private val launchScan = LaunchScan()
    private val noteReads = Channel<Long>(Channel.CONFLATED)
    private var noteReadEpoch = 0L
    private var checkLinksAfterRead = false
    private val topicRecordingActive = mutableStateOf(false)
    private val topicRecordingStartedAtElapsedMs = mutableStateOf<Long?>(null)
    private val recordingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                RiderRecordTileService.ACTION_RECORDING_STATE_CHANGED -> {
                    recordingBusy.value = recordingBlocksCloudReview()
                    voiceRecordingActive.value = RecordingController.isVoiceRecordingActive
                    if (recordingBusy.value && (listeningForVoiceCommand.value || voiceFeedbackPlaying)) {
                        cancelVoiceCommand()
                    }
                }
                VoiceRecordingService.ACTION_ASSISTANT_VOICE_SESSION_COMPLETED -> {
                    val sessionId = intent.getStringExtra(VoiceRecordingService.EXTRA_ASSISTANT_VOICE_SESSION_ID)
                    if (sessionId != null && sessionId == assistantRecordingSessionId) {
                        assistantRecordingSessionId = null
                        returnFromAssistantSession()
                    }
                }
                VoiceRecordingService.ACTION_TOPIC_RECORDING_STARTED -> {
                    topicRecordingActive.value = true
                    topicRecordingStartedAtElapsedMs.value = intent.getLongExtra(
                        VoiceRecordingService.EXTRA_STARTED_AT_ELAPSED_MS,
                        SystemClock.elapsedRealtime()
                    )
                }
                VoiceRecordingService.ACTION_TOPIC_RECORDING_FINISHED -> {
                    topicRecordingActive.value = false
                    topicRecordingStartedAtElapsedMs.value = null
                    refreshSavedNotes()
                }
            }
        }
    }
    private val playingFileName = mutableStateOf<String?>(null)
    private val playingPositionMs = mutableStateOf(0L)
    private val playingDurationMs = mutableStateOf(0L)
    private val playbackPaused = mutableStateOf(false)
    private val downloadingRecording = mutableStateOf<String?>(null)
    private val mediaPlaybackMessage = mutableStateOf<String?>(null)
    private val playbackHandler = Handler(Looper.getMainLooper())
    private var notePlayer: MediaPlayer? = null
    private var notePlaybackRequestGeneration = 0L
    private var pendingNotePlaybackDownload: DeferredNotePlaybackRequest? = null
    private val playbackProgress = object : Runnable {
        override fun run() {
            val player = notePlayer ?: return
            playingPositionMs.value = runCatching { player.currentPosition.toLong() }
                .getOrDefault(playingPositionMs.value)
            playingDurationMs.value = runCatching { player.duration.toLong() }
                .getOrDefault(playingDurationMs.value)
            playbackHandler.postDelayed(this, PLAYBACK_PROGRESS_STEP_MS)
        }
    }
    private lateinit var diagnosticMediaSession: MediaSession

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The old Hey Google/on-open mode is retired with its settings card.
        voiceCommandsOnOpen.value = false
        voiceCommandPreferences.edit().remove(VOICE_ON_OPEN).apply()
        AssistantVoiceLaunch.setLauncherEnabled(this, false)
        CloudSyncManager.registerStatusListener(this, cloudStatusPreferenceListener)
        ScribTranscriber.registerStatusListener(scribStatusListener)
        runCatching {
            getSystemService(ConnectivityManager::class.java)
                .registerDefaultNetworkCallback(cloudNetworkCallback)
        }
        setupDiagnosticMediaSession()
        ContextCompat.registerReceiver(
            this,
            recordingReceiver,
            IntentFilter().apply {
                addAction(RiderRecordTileService.ACTION_RECORDING_STATE_CHANGED)
                addAction(VoiceRecordingService.ACTION_TOPIC_RECORDING_STARTED)
                addAction(VoiceRecordingService.ACTION_TOPIC_RECORDING_FINISHED)
                addAction(VoiceRecordingService.ACTION_ASSISTANT_VOICE_SESSION_COMPLETED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        RecordingController.topicRecordingStartedAtElapsedMs?.let { startedAt ->
            topicRecordingActive.value = true
            topicRecordingStartedAtElapsedMs.value = startedAt
        }

        setContent {
            RiderNotesTheme {
                val sound = LocalTapFeedbackOutput.current
                val uploadMail = remember { UploadMailState() }
                LaunchedEffect(Unit) { readNoteDisplays() }
                val handsFree by HandsFreeSession.state.collectAsState()
                LaunchedEffect(sound, uploadMail) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        try {
                            // This event is delivered to one collector. Keep chime and art together.
                            CloudSyncManager.completedUploads.collect {
                                sound.playSyncCompletion()
                                val status = CloudSyncManager.status(this@MainActivity)
                                if (canAnimateUpload(status.syncState, android.animation.ValueAnimator.areAnimatorsEnabled())) {
                                    uploadMail.show()
                                }
                            }
                        } finally {
                            uploadMail.cancel()
                        }
                    }
                }
                DetectorScreen(
                    uploadMail = uploadMail,
                    detectorEnabled = detectorEnabled,
                    onOpenAccessibilitySettings = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    microphoneEnabled = microphoneEnabled,
                    onRequestMicrophone = ::requestRecordingPermissions,
                    scribStatus = scribStatus,
                    onEnableScrib = ::enableScrib,
                    transcriptionLanguage = transcriptionLanguage,
                    onSelectTranscriptionLanguage = ::selectTranscriptionLanguage,
                    autoTranscriptionRetry = autoTranscriptionRetry,
                    onAutoTranscriptionRetryChange = ::setAutoTranscriptionRetry,
                    transcriptionQueueSummary = transcriptionQueueSummary,
                    transcriptionBacklogMessage = transcriptionBacklogMessage,
                    transcriptionBacklogBusy = transcriptionBacklogBusy,
                    onProcessTranscriptionBacklog = ::processTranscriptionBacklog,
                    savedNotes = savedNotes,
                    topicNotes = topicNotes,
                    initialNotes = initialNotes,
                    launchScan = launchScan,
                    playingFileName = playingFileName,
                    playingPositionMs = playingPositionMs,
                    playingDurationMs = playingDurationMs,
                    playbackPaused = playbackPaused,
                    mediaPlaybackMessage = mediaPlaybackMessage,
                    onRefreshNotes = {
                        if (initialNotes.value == InitialNotes.FAILED) {
                            initialNotes.value = InitialNotes.LOADING
                            requestNoteDisplay(checkLinks = !transcriptionResumeLocked())
                        } else refreshSavedNotes()
                    },
                    onPlayNote = ::playOrPauseNote,
                    onStopNote = ::stopNotePlaybackFromControl,
                    onSeekNote = ::seekNotePlayback,
                    onDeleteNotes = ::deleteNotes,
                    backupStatus = backupStatus,
                    sharedLinkStatus = sharedLinkStatus,
                    onExportNotes = ::requestExport,
                    onImportBackup = ::requestImport,
                    onClear = ButtonEventStore::clear,
                    onCopy = ::copyResults,
                    remoteSetupStatus = remoteSetupStatus,
                    onStartRemoteSetup = ::startRemoteSetup,
                    onResetRemote = ::resetRemoteToBeauty,
                    gestureActions = gestureActions,
                    onSetGestureAction = ::setGestureAction,
                    onResetGestureActions = ::resetGestureActions,
                    onStopTranscription = ::stopTranscription,
                    onRetryTranscription = ::retryTranscription,
                    onCopyTitle = ::copyNoteTitle,
                    onOpenSource = ::openSourceAtTimestamp,
                    onSearchSource = ::searchSourceTitle,
                    onSetManualSourceLink = ::setManualSourceLink,
                    cloudSyncStatus = cloudSyncStatus,
                    onChooseCloudFolder = ::chooseCloudFolder,
                    onChooseSecondaryCloudFolder = ::chooseSecondaryCloudFolder,
                    onOpenCloudFolder = { openCloudFolder(CloudSyncManager.Destination.PRIMARY) },
                    onOpenSecondaryCloudFolder = { openCloudFolder(CloudSyncManager.Destination.SECONDARY) },
                    onCopyCloudFolder = { copyCloudFolder(CloudSyncManager.Destination.PRIMARY) },
                    onCopySecondaryCloudFolder = { copyCloudFolder(CloudSyncManager.Destination.SECONDARY) },
                    onSetCloudWebLink = { value ->
                        setCloudWebLink(value, CloudSyncManager.Destination.PRIMARY)
                    },
                    onSetSecondaryCloudWebLink = { value ->
                        setCloudWebLink(value, CloudSyncManager.Destination.SECONDARY)
                    },
                    onRemoveCloudFolder = { removeCloudFolder(CloudSyncManager.Destination.PRIMARY) },
                    onRemoveSecondaryCloudFolder = { removeCloudFolder(CloudSyncManager.Destination.SECONDARY) },
                    onReplaceLocalFromCloud = ::chooseFullCloudRestoreSource,
                    onSetCloudSyncMode = ::setCloudSyncMode,
                    onSyncNow = ::syncCloudNow,
                    onCheckCloud = { checkCloudRevision(manual = true) },
                    onCreateFreshBackup = ::createFreshBackup,
                    onStartTopicRecording = ::startTopicRecording,
                    onStopTopicRecording = ::stopTopicRecording,
                    topicRecordingActive = topicRecordingActive,
                    topicRecordingStartedAtElapsedMs = topicRecordingStartedAtElapsedMs,
                    quickTileSetupStatus = quickTileSetupStatus,
                    onAddQuickTile = { addQuickSettingsTile(missedWake = false) },
                    fnTileSetupStatus = fnTileSetupStatus,
                    onAddFnTile = { addQuickSettingsTile(missedWake = true) },
                    handsFreeStatus = {
                        HandsFreeListeningBanner(handsFree) { HandsFreeSession.endFromBanner(this@MainActivity) }
                    },
                    voiceModeSettings = {
                        HandsFreeListeningSettings(
                            state = handsFree,
                            microphoneEnabled = microphoneEnabled.value,
                            canStart = !recordingBusy.value,
                            onStart = ::startHandsFreeListening,
                            onAddFnTile = { addQuickSettingsTile(missedWake = true) },
                            fnTileStatus = fnTileSetupStatus.value,
                            onRequestMicrophone = ::requestRecordingPermissions
                        )
                    },
                    voiceModeStatus = {
                        VoiceCommandStatus(
                            listening = listeningForVoiceCommand.value,
                            recording = voiceRecordingActive.value,
                            message = voiceCommandMessage.value,
                            onCancel = ::cancelVoiceCommand,
                            onStop = {
                                if (RecordingController.isVoiceRecordingActive) {
                                    val result = RecordingController.stop(this)
                                    voiceRecordingActive.value = RecordingController.isVoiceRecordingActive
                                    voiceCommandMessage.value = result
                                }
                            },
                            onDismiss = { voiceCommandMessage.value = null }
                        )
                    }
                )
                UploadMailWindow(uploadMail)
                // Let an active recording finish before opening a modal cloud review.
                cloudConflict.value?.takeUnless { recordingBusy.value }?.let { revision ->
                    val formatter = SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.getDefault())
                    val local = SyncRevisionStore.localRevisionForDisplay(this)
                    var showIncoming by remember(revision.revisionId) { mutableStateOf(false) }
                    var incoming by remember(revision.revisionId) { mutableStateOf<PendingChangeSummary?>(null) }
                    var incomingError by remember(revision.revisionId) { mutableStateOf<String?>(null) }
                    var refreshPreview by remember(revision.revisionId) { mutableStateOf(0) }
                    val progress = cloudResolutionProgress.value
                    val resolutionFailure = cloudResolutionError.value?.takeIf { it.revisionId == revision.revisionId }
                    val resolutionError = resolutionFailure?.message
                    LaunchedEffect(showIncoming, revision.revisionId, refreshPreview, progress == null) {
                        if (!showIncoming || progress != null) return@LaunchedEffect
                        incomingError = null
                        incoming = null
                        withContext(Dispatchers.IO) {
                            runCatching { PendingChangeSummaryBuilder.incoming(this@MainActivity, revision.revisionId) }
                        }.onSuccess { incoming = it }.onFailure { incomingError = it.message ?: "Preview unavailable." }
                    }
                    AlertDialog(
                        onDismissRequest = { if (progress == null && resolutionError != null) cloudConflict.value = null },
                        title = { Text("Newer cloud version found") },
                        text = {
                            Column(
                                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    local?.let {
                                        "Phone copy: ${it.deviceName} · ${formatter.format(Date(it.modifiedAtEpochMs))}"
                                    } ?: "Phone copy: timestamp not available"
                                )
                                Text(
                                    "Cloud copy: ${revision.deviceName} · " +
                                        formatter.format(Date(revision.modifiedAtEpochMs)),
                                    fontWeight = FontWeight.Bold
                                )
                                Text("Merge both is recommended when both devices contain changes.")
                                if (progress != null) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                    Text(progress)
                                }
                                if (resolutionError != null) {
                                    Text(resolutionError, color = MaterialTheme.colorScheme.error)
                                    resolutionFailure?.missingRecording?.let { path ->
                                        TextButton(enabled = progress == null, onClick = {
                                            requestedCloudRecording = revision.revisionId to path
                                            downloadedRecordingLauncher.launch(arrayOf("*/*"))
                                        }) { Text("Choose downloaded recording and merge") }
                                    }
                                    TextButton(enabled = progress == null, onClick = { cloudConflict.value = null }) {
                                        Text("Review later")
                                    }
                                }
                                TextButton(enabled = progress == null, onClick = { showIncoming = !showIncoming }) {
                                    Text(if (showIncoming) "Hide incoming changes" else "View incoming changes")
                                }
                                if (showIncoming) {
                                    val summary = incoming
                                    if (summary?.isEmpty == true && revision.deltaIndexSha256 == null) {
                                        Text("No note or Topic changes are visible yet. This cloud version was published without an index checksum.")
                                    } else {
                                        summary?.let { ChangeDetails(it.notes, it.topics) }
                                            ?: Text(incomingError ?: "Loading change details…")
                                    }
                                    if (progress == null && (incomingError != null ||
                                            (summary?.isEmpty == true && revision.deltaIndexSha256 == null))) {
                                        TextButton(onClick = { refreshPreview++ }) { Text("Refresh incoming changes") }
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(enabled = progress == null, onClick = { resolveCloudRevision(revision, true) }) {
                                Text("Merge both (recommended)")
                            }
                        },
                        dismissButton = {
                            Row {
                                TextButton(enabled = progress == null, onClick = { resolveCloudRevision(revision, false) }) {
                                    Text("Use cloud")
                                }
                                TextButton(enabled = progress == null, onClick = { keepLocalAsCloudBase(revision) }) {
                                    Text("Keep phone")
                                }
                            }
                        }
                    )
                }
            }
        }
        handleDeferredCloudWriteIntent(intent)
        handleSharedMediaIntent(intent)
        if (savedInstanceState == null) armLaunchVoiceCommand(intent)
    }

    override fun onStart() {
        super.onStart()
        if (foregroundEntryPolicy.onStarted()) HandsFreeSession.endOnAppOpen(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        foregroundEntryPolicy.onExplicitOpenIntent()
        HandsFreeSession.endOnAppOpen(this)
        setIntent(intent)
        handleDeferredCloudWriteIntent(intent)
        handleSharedMediaIntent(intent)
        armLaunchVoiceCommand(intent, isNewIntent = true)
    }

    override fun onResume() {
        super.onResume()
        transcriptionForeground = true
        recordingBusy.value = recordingBlocksCloudReview()
        voiceRecordingActive.value = RecordingController.isVoiceRecordingActive
        PendingDeviceSignals.configure(this)
        cloudSyncCompletionHandler.removeCallbacks(pendingDevicePoll)
        cloudSyncCompletionHandler.postDelayed(pendingDevicePoll, 15_000L)
        val completionRemaining = CloudSyncManager.settleCompletedIfReady(this)
        cloudSyncCompletionHandler.removeCallbacks(settleCloudSyncCompletion)
        if (completionRemaining > 0L) {
            cloudSyncCompletionHandler.postDelayed(
                settleCloudSyncCompletion,
                completionRemaining
            )
        }
        detectorEnabled.value = isDetectorEnabled()
        microphoneEnabled.value = hasMicrophonePermission()
        scribStatus.value = ScribTranscriber.status(this)
        transcriptionLanguage.value = ScribTranscriber.languageMode(this)
        autoTranscriptionRetry.value = ScribTranscriber.autoRetryEnabled(this)
        cloudSyncStatus.value = CloudSyncManager.status(this)
        checkCloudRevision()
        MediaControlGateway.observeActivePlayback(this)
        refreshSharedLinkStatus()
        refreshGestureActions()
        requestNoteDisplay(checkLinks = !transcriptionResumeLocked())
        transcriptionBacklog.start()
        diagnosticMediaSession.isActive = true
        voiceCommandsAvailable.value = VoiceCommandListener.isAvailable(this)
    }

    override fun onPostResume() {
        super.onPostResume()
        scheduleLaunchVoiceCommand()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) scheduleLaunchVoiceCommand() else cancelVoiceCommand()
    }

    private fun checkCloudRevision(manual: Boolean = false) {
        val primaryUri = CloudSyncManager.destinationUri(this) ?: return
        if (cloudResolutionProgress.value != null) {
            cloudConflict.value = SyncRevisionStore.pendingRemote(this)
            return
        }
        if (manual) backupStatus.value = "Checking cloud revision…"
        transcriptionCloudChecksInFlight++
        Thread {
            val checked = runCatching {
                Triple(CloudSyncManager.remoteRevision(this), CloudSyncManager.inspectRemote(this),
                    SyncRevisionStore.localRevisionForDisplay(this))
            }
            val formatter = SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.getDefault())
            runOnUiThread {
                transcriptionCloudChecksInFlight = (transcriptionCloudChecksInFlight - 1).coerceAtLeast(0)
                if (isDestroyed) return@runOnUiThread
                if (cloudResolutionProgress.value != null ||
                    CloudSyncManager.destinationUri(this) != primaryUri
                ) {
                    transcriptionBacklog.requestScan()
                    return@runOnUiThread
                }
                val values = checked.getOrElse {
                    if (manual) backupStatus.value = it.message ?: "Cloud check could not finish. Please retry."
                    transcriptionBacklog.requestScan()
                    return@runOnUiThread
                }
                val (remote, conflict, local) = values
                cloudConflict.value = conflict?.takeUnless { it.revisionId == SyncRevisionStore.lastSyncedRevision(this) }
                if (cloudConflict.value != null) ScribTranscriber.suspendQueue(this)
                if (manual) {
                    backupStatus.value = when {
                        remote == null ->
                            "Cloud check could not find RiderNotes_Sync_State.json. " +
                                "Please wait for Drive to finish uploading, then check again."
                        conflict != null ->
                            "Newer cloud version: ${conflict.deviceName}, " +
                                "${formatter.format(Date(conflict.modifiedAtEpochMs))}. " +
                                (local?.let {
                                    "Phone version: ${formatter.format(Date(it.modifiedAtEpochMs))}."
                                } ?: "Phone version time is not available yet.")
                        SyncRevisionStore.isDirty(this) ->
                            "Cloud checked: ${formatter.format(Date(remote.modifiedAtEpochMs))}. " +
                                "This phone also has unsynced local changes; upload is recommended."
                        else ->
                            "Cloud checked and this phone is up to date. Latest version: " +
                                "${formatter.format(Date(remote.modifiedAtEpochMs))}, " +
                                "from ${remote.deviceName}."
                    }
                }
                cloudSyncStatus.value = CloudSyncManager.status(this)
                transcriptionBacklog.requestScan()
            }
        }.start()
    }

    private fun resolveCloudRevision(revision: CloudRevision, merge: Boolean) {
        if (cloudResolutionProgress.value != null) return
        val supplied = if (downloadedRecordingsRevision == revision.revisionId) {
            downloadedRecordings.toMap()
        } else {
            downloadedRecordings.clear()
            emptyMap()
        }
        if (!merge) stopNotePlayback()
        runCloudResolution(revision, "Downloading and verifying the cloud version…") { progress ->
            val remote = CloudSyncManager.downloadRemoteFullBackup(
                this, keepEvictedMedia = !merge, expectedRevisionId = revision.revisionId,
                downloadedRecordings = supplied
            ) ?: throw CloudRevisionNotReady("The cloud backup ZIP is unavailable. Wait for Drive to finish syncing, then retry.")
            try {
                val stagedRevision = SyncRevisionStore.revisionInside(remote)?.takeIf { it.revisionId == revision.revisionId }
                    ?: throw CloudRevisionNotReady("The cloud backup is still synchronizing. Please retry.")
                val changes = runCatching { PendingChangeSummaryBuilder.stagedChanges(this, remote, merge) }.getOrDefault(emptyList())
                progress(if (merge) "Merging cloud and phone content…" else "Preparing the verified cloud version…")
                val message = remote.inputStream().use {
                    if (merge) TopicLibraryRepository.mergeFromFullBackup(this, it)
                    else TopicLibraryRepository.replaceFromFullBackup(this, it, progress)
                }
                if (merge) {
                    check(message.startsWith("Cloud and phone merged")) { message }
                    SyncRevisionStore.keepLocalOver(this, stagedRevision)
                } else {
                    check(message.startsWith("Cloud snapshot restored")) { message }
                    SyncRevisionStore.acceptRemote(this, stagedRevision)
                }
                runCatching { PendingChangeSummaryBuilder.rememberApplied(this, changes) }
                if (merge) "$message; upload local changes is recommended" else message
            } finally {
                remote.delete()
            }
        }
    }

    private fun keepLocalAsCloudBase(revision: CloudRevision) {
        runCloudResolution(revision, "Preparing to keep the phone version…") {
            SyncRevisionStore.keepLocalOver(this, revision)
            "Local phone version kept; upload local changes is recommended"
        }
    }

    private fun recordingBlocksCloudReview(): Boolean =
        RecordingController.isRecordingOrStarting || RecordingController.isFinishingRecording

    private fun runCloudResolution(
        revision: CloudRevision,
        initialProgress: String,
        resolve: ((String) -> Unit) -> String
    ) {
        if (cloudResolutionProgress.value != null || transcriptionSnapshotChange || importingNotesBackup) return
        if (recordingBlocksCloudReview()) {
            recordingBusy.value = true
            return
        }
        cloudResolutionError.value = null
        cloudResolutionProgress.value = initialProgress
        backupStatus.value = initialProgress
        beginTranscriptionSnapshotChange()
        Thread {
            val result = runCatching {
                transcriptionBacklog.awaitIdleIo()
                resolve { text -> runOnUiThread { cloudResolutionProgress.value = text } }
            }
            runOnUiThread {
                endTranscriptionSnapshotChange()
                cloudResolutionProgress.value = null
                result.onSuccess {
                    downloadedRecordings.clear()
                    downloadedRecordingsRevision = null
                    val pending = SyncRevisionStore.pendingRemote(this)
                    cloudConflict.value = pending
                    backupStatus.value = it
                    refreshSavedNotes()
                    if (pending == null) resumeDeferredWriteOperation()
                }.onFailure { error ->
                    val message = if (DeviceStorage.isFull(error)) {
                        PhoneStorageFeedback.report(this, error)
                        DeviceStorage.retry
                    } else error.message?.takeIf(String::isNotBlank) ?: "The cloud update could not be applied. Please retry."
                    val missingRecording = (error as? CloudRecordingUnavailable)?.relativePath
                    if (missingRecording != null) downloadedRecordings.remove(missingRecording)
                    cloudResolutionError.value = CloudResolutionFailure(revision.revisionId, message, missingRecording)
                    backupStatus.value = message
                }
                cloudSyncStatus.value = CloudSyncManager.status(this)
                if (transcriptionForeground) transcriptionBacklog.start()
                transcriptionBacklog.requestScan()
            }
        }.start()
    }

    override fun onPause() {
        transcriptionForeground = false
        transcriptionBacklog.stop()
        if (transcriptionDownloadMessageActive) {
            transcriptionDownloadMessageActive = false
            mediaPlaybackMessage.value = null
        }
        voiceLaunchPending = null
        assistantRecordingSessionId = null
        cancelVoiceCommand()
        cloudSyncCompletionHandler.removeCallbacks(pendingDevicePoll)
        diagnosticMediaSession.isActive = false
        super.onPause()
    }

    override fun onStop() {
        foregroundEntryPolicy.onStopped(isChangingConfigurations)
        super.onStop()
    }

    override fun onDestroy() {
        transcriptionForeground = false
        transcriptionBacklog.stop()
        cancelVoiceCommand()
        pendingTopicRecordingRequest?.lease?.let { lease ->
            if (!RecordingController.hasAcceptedRecording(lease)) ControlOwnership.release(lease)
        }
        pendingTopicRecordingRequest = null
        stopNotePlayback()
        remoteSetupHandler.removeCallbacks(remoteTrainingTimeout)
        cloudSyncCompletionHandler.removeCallbacks(settleCloudSyncCompletion)
        cloudSyncCompletionHandler.removeCallbacks(pendingDevicePoll)
        if (remoteTraining) RemoteButtonConfig.setTraining(this, false)
        diagnosticMediaSession.release()
        runCatching { unregisterReceiver(recordingReceiver) }
        CloudSyncManager.unregisterStatusListener(this, cloudStatusPreferenceListener)
        ScribTranscriber.unregisterStatusListener(scribStatusListener)
        runCatching {
            getSystemService(ConnectivityManager::class.java)
                .unregisterNetworkCallback(cloudNetworkCallback)
        }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        ButtonEventStore.record(ButtonEvent.from(event, route = "Foreground activity"))
        if (remoteTraining && event.device?.isExternal == true &&
            event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        ) {
            val name = event.device?.name ?: "External Bluetooth remote"
            if (remoteTrainingDevice == null) remoteTrainingDevice = name
            if (remoteTrainingDevice == name) {
                remoteTrainingSignals +=
                    RemoteButtonConfig.signature(event.keyCode, event.scanCode)
                remoteTrainingPresses += 1
                remoteSetupStatus.value =
                    "Detected $name: $remoteTrainingPresses/4 presses"
                if (remoteTrainingPresses >= 4) {
                    RemoteButtonConfig.save(this, name, remoteTrainingSignals)
                    RemoteButtonConfig.setTraining(this, false)
                    remoteSetupHandler.removeCallbacks(remoteTrainingTimeout)
                    remoteTraining = false
                    remoteSetupStatus.value =
                        "Configured $name with ${remoteTrainingSignals.size} signal(s)"
                }
            }
            return true
        }

        // Diagnostic safety: an external remote must not activate Clear or Copy
        // while we are trying to identify it. Phone buttons keep normal behavior.
        return if (event.device?.isExternal == true) true else super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.device?.isExternal == true) {
            ButtonEventStore.record(
                ButtonEvent.from(event, route = "Foreground generic motion")
            )
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.device?.isExternal == true) {
            ButtonEventStore.record(
                ButtonEvent.from(event, route = "Foreground external touch")
            )
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    private fun setupDiagnosticMediaSession() {
        diagnosticMediaSession = MediaSession(this, "RiderNotesSignalDetector").apply {
            setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    @Suppress("DEPRECATION")
                    val event = mediaButtonIntent
                        .getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)

                    if (event != null) {
                        ButtonEventStore.record(
                            ButtonEvent.from(event, route = "Diagnostic media session")
                        )
                        return true
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }
            })
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_PLAY or
                            PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_REWIND or
                            PlaybackState.ACTION_FAST_FORWARD or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                            PlaybackState.ACTION_SKIP_TO_NEXT
                    )
                    .setState(
                        PlaybackState.STATE_PLAYING,
                        PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                        1f
                    )
                    .build()
            )
            isActive = true
        }
    }

    private fun isDetectorEnabled(): Boolean {
        val manager = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val expected = ComponentName(this, BleButtonAccessibilityService::class.java)

        return manager
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { info ->
                val actual = ComponentName(
                    info.resolveInfo.serviceInfo.packageName,
                    info.resolveInfo.serviceInfo.name
                )
                actual == expected
            }
    }

    private fun hasMicrophonePermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun armLaunchVoiceCommand(openIntent: Intent?, isNewIntent: Boolean = false) {
        val launcherOpened = openIntent?.let {
            it.action == Intent.ACTION_MAIN && it.hasCategory(Intent.CATEGORY_LAUNCHER)
        } == true
        voiceLaunchPending = when {
            !voiceCommandsOnOpen.value -> null
            AssistantVoiceLaunch.matches(this, openIntent, isNewIntent) -> VoiceLaunch.ASSISTANT
            launcherOpened -> VoiceLaunch.REGULAR
            else -> null
        }
        scheduleLaunchVoiceCommand()
    }

    private fun scheduleLaunchVoiceCommand() {
        voiceCommandHandler.removeCallbacks(startLaunchVoiceCommand)
        if (voiceLaunchPending != null && voiceCommandScreenReady()) {
            voiceCommandHandler.postDelayed(startLaunchVoiceCommand, VOICE_ASSISTANT_HANDOFF_MS)
        }
    }

    private fun voiceCommandScreenReady(): Boolean =
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && hasWindowFocus() &&
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    private fun startHandsFreeListening(): String? {
        if (!voiceCommandScreenReady()) return "Keep Rider Notes open to start hands-free listening."
        if (recordingBlocksCloudReview()) return "Finish the current recording first."
        if (!hasMicrophonePermission()) return "Allow microphone access before starting hands-free listening."
        voiceLaunchPending = null
        cancelVoiceCommand()
        voiceCommandMessage.value = null
        return HandsFreeSession.start(this)
    }

    private fun listenForVoiceCommand(assistantOpened: Boolean = false) {
        voiceLaunchPending = null
        if (!voiceCommandScreenReady() || recordingBlocksCloudReview() || HandsFreeSession.state.value.isActive) return
        // An identified assistant launch can replace a passive or manual listener.
        if (voiceCommandSession?.assistantId != null || (listeningForVoiceCommand.value && !assistantOpened)) return
        if (assistantOpened && !voiceCommandsAvailable.value) {
            voiceCommandMessage.value = "On-device voice commands are unavailable on this phone."
            return
        }
        if (!hasMicrophonePermission()) {
            if (assistantOpened) {
                voiceCommandMessage.value = "In Home, tap Enable microphone to use voice commands."
            } else {
                requestRecordingPermissions()
            }
            return
        }
        cancelVoiceCommand()
        val lease = ControlOwnership.tryAcquire(ControlOwner.HANDS_FREE, ControlOperation.INPUT)
        if (lease == null) {
            voiceCommandMessage.value = "Another control operation is active. Try again when it finishes."
            return
        }
        voiceCommandMessage.value = null
        listeningForVoiceCommand.value = true
        val session = VoiceCommandSession(
            lease = lease,
            playbackTarget = MediaControlGateway.voicePlaybackTarget(this),
            volumeTarget = MediaControlGateway.voicePlaybackTarget(this, requireIdentifiedPaused = true),
            playingAtEntry = MediaControlGateway.snapshotVoiceCommandMedia(this),
            assistantId = if (assistantOpened) UUID.randomUUID().toString() else null
        )
        voiceCommandSession = session
        if (assistantOpened) {
            playVoiceFeedback(VoiceCommandFeedback.Cue.SESSION_OPEN) { listenInVoiceCommandSession(session) }
        } else {
            listenInVoiceCommandSession(session)
        }
    }

    private fun canContinueVoiceCommand(session: VoiceCommandSession): Boolean =
        voiceCommandSession === session && ControlOwnership.isCurrent(session.lease) &&
            ControlOwnership.snapshot.phase != ControlPhase.FINISHING &&
            voiceCommandScreenReady() && !recordingBlocksCloudReview()

    private fun listenInVoiceCommandSession(session: VoiceCommandSession) {
        if (!canContinueVoiceCommand(session)) return
        voiceCommandListener.listen(
            onResult = { command ->
                // Release the recognizer before running the command or playing a prompt.
                voiceCommandHandler.post {
                    if (canContinueVoiceCommand(session)) handleVoiceCommand(command, session)
                }
            },
            onTimeout = { heardResponse ->
                if (canContinueVoiceCommand(session)) {
                    if (session.awaitingRewindDuration) {
                        if (!heardResponse && !session.rewindAnswerAttempted) {
                            executeVoiceCommand(VoiceCommand.Rewind(VoiceCommand.DEFAULT_REWIND_SECONDS), session)
                        } else completeVoiceCommand("Wake-up suspended. No valid rewind duration received.", VoiceCommandFeedback.Cue.WAKE_SUSPENDED)
                    } else completeVoiceCommand("No voice command heard.")
                }
            },
            onFailure = { message ->
                if (canContinueVoiceCommand(session)) completeVoiceCommand(message)
            },
            durationOnly = session.awaitingRewindDuration
        )
    }

    private fun handleVoiceCommand(command: VoiceCommand?, session: VoiceCommandSession) {
        if (command == null) {
            if (session.awaitingRewindDuration) session.rewindAnswerAttempted = true
            val message = if (session.awaitingRewindDuration) {
                "Say 10, 20, 30, 40, 50 or 60. You do not need to say the wake phrase again."
            } else "Command not clear. Please repeat the command again."
            if (session.retryAvailable) {
                session.retryAvailable = false
                voiceCommandMessage.value = message
                val cue = if (session.awaitingRewindDuration) VoiceCommandFeedback.Cue.REWIND_AMOUNT else VoiceCommandFeedback.Cue.UNCLEAR
                playVoiceFeedback(cue) {
                    if (canContinueVoiceCommand(session)) {
                        voiceCommandHandler.postDelayed({ listenInVoiceCommandSession(session) }, 80L)
                    }
                }
            } else if (session.awaitingRewindDuration) {
                completeVoiceCommand("Wake-up suspended. No valid rewind duration received.", VoiceCommandFeedback.Cue.WAKE_SUSPENDED)
            } else {
                completeVoiceCommand(message, VoiceCommandFeedback.Cue.UNCLEAR)
            }
            return
        }
        executeVoiceCommand(command, session)
    }

    private fun executeVoiceCommand(command: VoiceCommand, session: VoiceCommandSession) {
        if (!canContinueVoiceCommand(session)) return
        if (command == VoiceCommand.Pause || command == VoiceCommand.Stop ||
            command == VoiceCommand.Play || command is VoiceCommand.Rewind ||
            command == VoiceCommand.VolumeUp || command == VoiceCommand.VolumeDown) {
            if (!ControlOwnership.promote(session.lease, ControlOperation.PLAYBACK)) return
            ControlOwnership.markActive(session.lease)
        }
        when (command) {
            VoiceCommand.ExitHandsFree -> {
                HandsFreeSession.end(this)
                completeVoiceCommand("Voice listening ended.", VoiceCommandFeedback.Cue.SESSION_CLOSE) {
                    if (session.assistantId != null) returnFromAssistantSession()
                }
            }
            VoiceCommand.Record, VoiceCommand.RecordStandalone -> {
                closeVoiceCommand(releaseOwnership = false)
                val result = RecordingController.startVoice(
                    this,
                    standalone = command == VoiceCommand.RecordStandalone,
                    voiceCommandMedia = session.playingAtEntry,
                    assistantSessionId = session.assistantId,
                    lease = session.lease
                )
                if (!RecordingController.hasAcceptedRecording(session.lease)) ControlOwnership.release(session.lease)
                voiceRecordingActive.value = RecordingController.isVoiceRecordingActive
                assistantRecordingSessionId = session.assistantId.takeIf { voiceRecordingActive.value }
                voiceCommandMessage.value = result.takeUnless { voiceRecordingActive.value }
            }
            VoiceCommand.Pause, VoiceCommand.Stop -> completeVoicePlaybackCommand(
                MediaControlGateway.pausePlayback(this, session.playbackTarget, lease = session.lease), session
            )
            VoiceCommand.Play -> completeVoicePlaybackCommand(
                MediaControlGateway.resumePlayback(this, session.playbackTarget, lease = session.lease), session
            )
            VoiceCommand.VolumeUp, VoiceCommand.VolumeDown -> {
                val increase = command == VoiceCommand.VolumeUp
                MediaControlGateway.adjustPlaybackVolume(this, increase, session.volumeTarget, session.lease) { result ->
                    if (canContinueVoiceCommand(session)) {
                        completeVoicePlaybackCommand(result, session,
                            successCue = VoiceCommandFeedback.volumeCue(increase, result.volumeChanged))
                    }
                }
            }
            VoiceCommand.RequestRewindDuration -> {
                session.awaitingRewindDuration = true
                session.rewindAnswerAttempted = false
                session.retryAvailable = true
                voiceCommandMessage.value = "How many seconds? Say 10, 20, 30, 40, 50 or 60."
                playVoiceFeedback(VoiceCommandFeedback.Cue.REWIND_AMOUNT) {
                    if (canContinueVoiceCommand(session)) {
                        // Keep the reservation through the prompt and its acoustic tail.
                        voiceCommandHandler.postDelayed({ listenInVoiceCommandSession(session) }, 80L)
                    }
                }
            }
            is VoiceCommand.Rewind -> MediaControlGateway.rewindPlayback(
                this, command.seconds, session.playbackTarget, lease = session.lease
            ) { result ->
                if (canContinueVoiceCommand(session)) completeVoicePlaybackCommand(result, session)
            }
        }
    }

    private fun completeVoicePlaybackCommand(
        result: MediaControlGateway.VoicePlaybackResult,
        session: VoiceCommandSession,
        successCue: VoiceCommandFeedback.Cue? = null
    ) {
        result.diagnostic?.let(HandsFreeSession::recordMediaCommandDiagnostic)
        val cue = when (result.status) {
            MediaControlGateway.VoicePlaybackStatus.SUCCESS -> successCue
            MediaControlGateway.VoicePlaybackStatus.NO_MEDIA -> VoiceCommandFeedback.Cue.NO_MEDIA
            else -> VoiceCommandFeedback.Cue.MEDIA_ACTION_UNAVAILABLE
        }
        val closeAssistant = result.status == MediaControlGateway.VoicePlaybackStatus.SUCCESS && session.assistantId != null
        completeVoiceCommand(result.message, cue ?: if (closeAssistant) VoiceCommandFeedback.Cue.SESSION_CLOSE else null) {
            if (closeAssistant) returnFromAssistantSession()
        }
    }

    private fun returnFromAssistantSession() {
        if (voiceCommandScreenReady() && !recordingBlocksCloudReview()) moveTaskToBack(true)
    }

    private fun completeVoiceCommand(message: String, cue: VoiceCommandFeedback.Cue? = null, onComplete: () -> Unit = {}) {
        val lease = voiceCommandSession?.lease ?: voiceFeedbackLease
        closeVoiceCommand(releaseOwnership = false)
        voiceCommandMessage.value = message
        if (lease == null || !ControlOwnership.isCurrent(lease)) return
        ControlOwnership.markFinishing(lease)
        if (cue != null) {
            voiceFeedbackLease = lease
            playVoiceFeedback(cue) {
                if (voiceFeedbackLease == lease && ControlOwnership.isCurrent(lease)) {
                    voiceFeedbackLease = null
                    ControlOwnership.release(lease)
                    onComplete()
                }
            }
        } else {
            ControlOwnership.release(lease)
            onComplete()
        }
    }

    private fun playVoiceFeedback(cue: VoiceCommandFeedback.Cue, onComplete: () -> Unit = {}) {
        voiceFeedbackPlaying = true
        voiceCommandFeedback.play(cue) {
            voiceFeedbackPlaying = false
            onComplete()
        }
    }

    private fun cancelVoiceCommand() = closeVoiceCommand(releaseOwnership = true)

    private fun closeVoiceCommand(releaseOwnership: Boolean) {
        voiceCommandHandler.removeCallbacksAndMessages(null)
        val sessionLease = voiceCommandSession?.lease
        val feedbackLease = voiceFeedbackLease
        voiceCommandSession = null
        voiceFeedbackLease = null
        if (listeningForVoiceCommand.value) voiceCommandListener.cancel()
        listeningForVoiceCommand.value = false
        if (voiceFeedbackPlaying) voiceCommandFeedback.cancel()
        voiceFeedbackPlaying = false
        if (releaseOwnership) {
            sessionLease?.let(ControlOwnership::release)
            feedbackLease?.let(ControlOwnership::release)
        }
    }

    private fun requestRecordingPermissions() {
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions += Manifest.permission.POST_NOTIFICATIONS
        }
        ActivityCompat.requestPermissions(
            this,
            permissions.toTypedArray(),
            RECORDING_PERMISSION_REQUEST
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == RECORDING_PERMISSION_REQUEST) {
            microphoneEnabled.value = hasMicrophonePermission()
        }
    }

    private fun transcriptionResumeLocked(): Boolean =
        transcriptionCloudChecksInFlight > 0 || transcriptionSnapshotChange || importingNotesBackup ||
            cloudResolutionProgress.value != null || cloudConflict.value != null ||
            ScribTranscriber.isWriteLocked(this)

    private fun beginTranscriptionSnapshotChange() {
        invalidateNoteReads()
        transcriptionSnapshotChange = true
        transcriptionBacklog.stop()
        if (transcriptionDownloadMessageActive) {
            transcriptionDownloadMessageActive = false
            mediaPlaybackMessage.value = null
        }
        ScribTranscriber.beginSnapshotChange(this)
    }

    private fun endTranscriptionSnapshotChange() {
        ScribTranscriber.endSnapshotChange(this)
        transcriptionSnapshotChange = false
        // A restore can interrupt the first scan. Once the caller clears its
        // import/review flags, retry even if it ended without replacing data.
        if (initialNotes.value == InitialNotes.LOADING) cloudSyncCompletionHandler.post {
            if (!isDestroyed && initialNotes.value == InitialNotes.LOADING) requestNoteDisplay()
        }
    }

    private fun refreshSavedNotes() {
        if (transcriptionSnapshotChange || importingNotesBackup || cloudResolutionProgress.value != null) return
        if (!transcriptionResumeLocked()) {
            SavedVoiceNoteRepository.synchronizeYouTubeLinks(this)
        }
        refreshSavedNoteDisplay()
        transcriptionBacklog.requestScan()
    }

    private data class NoteDisplay(
        val all: List<SavedVoiceNote>,
        val visible: List<SavedVoiceNote>,
        val summary: TranscriptionQueueSummary
    )

    private fun readNoteDisplay(onRead: ((Int, Int) -> Unit)? = null): NoteDisplay {
        val all = SavedVoiceNoteRepository.loadWithProgress(applicationContext, includeTopicOnly = true, onRead = onRead)
        return NoteDisplay(all, all.filterNot { it.topicOnly }, TranscriptionQueueSummary.from(all))
    }

    private fun noteReadBlocked() =
        transcriptionSnapshotChange || importingNotesBackup || cloudResolutionProgress.value != null

    private fun requestNoteDisplay(checkLinks: Boolean = false) {
        if (noteReadBlocked()) return
        checkLinksAfterRead = checkLinksAfterRead || checkLinks
        noteReads.trySend(noteReadEpoch)
    }

    /** One reader, with at most one follow-up when Scrib reports several changes.
     * Scanning transcripts, metadata and local files must not compete with drawing. */
    private suspend fun readNoteDisplays() {
        for (epoch in noteReads) {
            if (epoch != noteReadEpoch || noteReadBlocked()) continue
            val scan = if (initialNotes.value == InitialNotes.LOADING) launchScan::fileRead else null
            val display = withContext(Dispatchers.IO) {
                try { readNoteDisplay(scan) } catch (_: Exception) { null }
            }
            if (epoch != noteReadEpoch || noteReadBlocked()) continue
            if (display == null) {
                if (initialNotes.value == InitialNotes.LOADING) initialNotes.value = InitialNotes.FAILED
                continue
            }
            if (checkLinksAfterRead) {
                checkLinksAfterRead = false
                // Keep writes serialized with UI edits and recheck the cloud guard.
                if (transcriptionForeground && !transcriptionResumeLocked() &&
                    SavedVoiceNoteRepository.synchronizeYouTubeLinks(this, display.visible) > 0) {
                    requestNoteDisplay()
                    continue
                }
            }
            publishNoteDisplay(display)
        }
    }

    private fun invalidateNoteReads() {
        noteReadEpoch++
        checkLinksAfterRead = false
    }

    /** A direct edit (including delete's immediate result check) owns the next
     * display. Never let a slower pre-edit scan overwrite it. */
    private fun refreshSavedNoteDisplay() {
        if (noteReadBlocked()) return
        invalidateNoteReads()
        publishNoteDisplay(readNoteDisplay())
    }

    private fun publishNoteDisplay(display: NoteDisplay) {
        savedNotes.value = display.visible
        topicNotes.value = display.all
        transcriptionQueueSummary.value = display.summary
        cloudSyncStatus.value = CloudSyncManager.status(this)
        initialNotes.value = InitialNotes.READY
    }

    private fun deleteNotes(notes: List<SavedVoiceNote>): Boolean {
        if (blockWriteForPendingCloud("deleting notes")) return false
        if (notes.any { it.audioFile.name == playingFileName.value }) {
            stopNotePlayback()
        }
        val visibleBefore = savedNotes.value.mapTo(mutableSetOf(), SavedVoiceNote::audioFile)
        val deleted = notes.filter {
            SavedVoiceNoteRepository.delete(this, it) && it.audioFile in visibleBefore
        }
        if (notes.isNotEmpty()) SyncRevisionStore.markLocalModified(this)
        refreshSavedNotes()
        val visibleAfter = savedNotes.value.mapTo(mutableSetOf(), SavedVoiceNote::audioFile)
        return deleted.any { it.audioFile !in visibleAfter }
    }

    private fun chooseCloudFolder() {
        cloudFolderLauncher.launch(
            CloudSyncManager.destinationUri(this, CloudSyncManager.Destination.PRIMARY)
        )
    }

    private fun chooseSecondaryCloudFolder() {
        secondaryCloudFolderLauncher.launch(
            CloudSyncManager.destinationUri(this, CloudSyncManager.Destination.SECONDARY)
        )
    }

    private fun saveCloudFolderSelection(
        destination: android.net.Uri,
        cloud: CloudSyncManager.Destination
    ) {
        val other = if (cloud == CloudSyncManager.Destination.PRIMARY) {
            CloudSyncManager.Destination.SECONDARY
        } else {
            CloudSyncManager.Destination.PRIMARY
        }
        if (sameLinkedCloudFolder(CloudSyncManager.destinationUri(this, other), destination)) {
            backupStatus.value = "Cloud 1 and Cloud 2 must be different folders"
            return
        }
        val previous = CloudSyncManager.destinationUri(this, cloud)
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            contentResolver.takePersistableUriPermission(destination, flags)
            CloudSyncManager.setDestination(this, destination, cloud)
            if (cloud == CloudSyncManager.Destination.PRIMARY && previous != destination) {
                cloudConflict.value = SyncRevisionStore.pendingRemote(this)
            }
            if (previous != null && previous != destination) {
                val app = applicationContext
                Thread { PendingDeviceSignals.retireAndRelease(app, previous, flags) }.start()
            }
            cloudSyncStatus.value = CloudSyncManager.status(this)
            offerExistingCloudBackup(cloud)
        }.onFailure { error ->
            backupStatus.value = "${cloud.label} failed: ${error.javaClass.simpleName}"
        }
    }

    private fun offerExistingCloudBackup(cloud: CloudSyncManager.Destination) {
        Thread {
            val found = CloudSyncManager.hasRemoteFullBackup(this, cloud)
            runOnUiThread {
                if (!found) {
                    backupStatus.value = "${cloud.label} saved; no existing Rider Notes full backup was found"
                    return@runOnUiThread
                }
                android.app.AlertDialog.Builder(this)
                    .setTitle("Rider Notes backup found")
                    .setMessage(
                        "${cloud.label} already contains RiderNotes_Full_Backup.zip. " +
                            "Download it and use it as this device's starting copy?"
                    )
                    .setPositiveButton("Yes, download") { dialog, which ->
                        (dialog as? android.app.AlertDialog)?.getButton(which)?.let(::emitNativeViewStars)
                        replaceLocalFromCloud(cloud)
                    }
                    .setNegativeButton("No, keep local") { dialog, which ->
                        (dialog as? android.app.AlertDialog)?.getButton(which)?.let(::emitNativeViewStars)
                    }
                    .show()
            }
        }.start()
    }

    private fun openCloudFolder(cloud: CloudSyncManager.Destination) {
        val status = CloudSyncManager.status(this)
        val webUrl = if (cloud == CloudSyncManager.Destination.PRIMARY) {
            status.destinationWebUrl
        } else {
            status.secondaryDestinationWebUrl
        }
        webUrl?.let { url ->
            val opened = runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
            }.isSuccess
            if (opened) return
        }
        val uri = CloudSyncManager.destinationUri(this, cloud) ?: return
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val opened = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW).setData(uri).addFlags(flags))
        }.isSuccess
        if (!opened) {
            runCatching {
                startActivity(
                    Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        .putExtra(DocumentsContract.EXTRA_INITIAL_URI, uri)
                        .addFlags(flags)
                )
            }.onFailure {
                backupStatus.value = "The selected cloud provider could not open this folder"
            }
        }
    }

    private fun copyCloudFolder(cloud: CloudSyncManager.Destination) {
        val uri = CloudSyncManager.destinationUri(this, cloud) ?: return
        val status = CloudSyncManager.status(this)
        val value = if (cloud == CloudSyncManager.Destination.PRIMARY) {
            status.destinationWebUrl
        } else {
            status.secondaryDestinationWebUrl
        } ?: uri.toString()
        getSystemService(ClipboardManager::class.java).setPrimaryClip(
            ClipData.newPlainText("Rider Notes ${cloud.label}", value)
        )
        backupStatus.value = "${cloud.label} location copied"
    }

    private fun setCloudWebLink(
        value: String,
        cloud: CloudSyncManager.Destination
    ): Boolean {
        val saved = CloudSyncManager.setDestinationWebUrl(this, value, cloud)
        if (saved) {
            cloudSyncStatus.value = CloudSyncManager.status(this)
            backupStatus.value = "${cloud.label} web link saved"
        }
        return saved
    }

    private fun removeCloudFolder(cloud: CloudSyncManager.Destination) {
        if (CloudSyncManager.configuredDestinations(this).map { it.first } == listOf(cloud) &&
            (PhoneMediaStorage.evictedRecordings(this).isNotEmpty() || PhoneMediaStorage.evictedAttachments(this).isNotEmpty())) {
            backupStatus.value = "Download all media from Media storage before removing your last cloud link."
            return
        }
        val uri = CloudSyncManager.destinationUri(this, cloud)
        CloudSyncManager.removeDestination(this, cloud)
        if (cloud == CloudSyncManager.Destination.PRIMARY) {
            cloudConflict.value = SyncRevisionStore.pendingRemote(this)
        }
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val app = applicationContext
            Thread { PendingDeviceSignals.retireAndRelease(app, uri, flags) }.start()
        }
        cloudSyncStatus.value = CloudSyncManager.status(this)
        backupStatus.value = "${cloud.label} removed; local notes were kept"
    }

    private fun chooseFullCloudRestoreSource() {
        val available = CloudSyncManager.configuredDestinations(this)
        if (available.isEmpty()) {
            backupStatus.value = "Add Cloud 1 or Cloud 2 before restoring a full backup"
            return
        }
        val choices = available.map { it.first }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Replace local Rider Notes data")
            .setItems(choices.map { it.label }.toTypedArray()) { dialog, index ->
                (dialog as? android.app.AlertDialog)?.listView?.let { list ->
                    list.getChildAt(index - list.firstVisiblePosition)?.let(::emitNativeViewStars)
                }
                confirmFullCloudRestore(choices[index])
            }
            .setNegativeButton("Cancel") { dialog, which ->
                (dialog as? android.app.AlertDialog)?.getButton(which)?.let(::emitNativeViewStars)
            }
            .show()
    }

    private fun confirmFullCloudRestore(cloud: CloudSyncManager.Destination) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Replace all local Rider Notes data?")
            .setMessage(
                "Use the complete ZIP from ${cloud.label}? Current local Rider Notes content " +
                    "will be replaced after a safety backup is created."
            )
            .setPositiveButton("Yes, replace local") { dialog, which ->
                (dialog as? android.app.AlertDialog)?.getButton(which)?.let(::emitNativeViewStars)
                replaceLocalFromCloud(cloud)
            }
            .setNegativeButton("No") { dialog, which ->
                (dialog as? android.app.AlertDialog)?.getButton(which)?.let(::emitNativeViewStars)
            }
            .show()
    }

    private fun replaceLocalFromCloud(cloud: CloudSyncManager.Destination) {
        if (transcriptionSnapshotChange || cloudResolutionProgress.value != null || importingNotesBackup ||
            recordingBlocksCloudReview()) return
        backupStatus.value = "Downloading complete backup from ${cloud.label}…"
        beginTranscriptionSnapshotChange()
        Thread {
            try {
                transcriptionBacklog.awaitIdleIo()
                val download = runCatching { CloudSyncManager.downloadRemoteFullBackup(this, cloud) }
                val remote = download.getOrNull()
                val revision = remote?.let(SyncRevisionStore::revisionInside)
                val incoming = if (remote != null && cloud == CloudSyncManager.Destination.PRIMARY &&
                    revision != null && revision.deviceId != SyncRevisionStore.deviceId(this)
                ) {
                    runCatching { PendingChangeSummaryBuilder.stagedChanges(this, remote, merge = false) }.getOrDefault(emptyList())
                } else emptyList()
                val result = if (download.isFailure) {
                    val error = requireNotNull(download.exceptionOrNull())
                    if (DeviceStorage.isFull(error)) {
                        PhoneStorageFeedback.report(this, error)
                        DeviceStorage.retry
                    } else error.message ?: "The cloud backup could not be downloaded. Please retry."
                } else if (remote == null) {
                    "Restore failed: RiderNotes_Full_Backup.zip was not found in ${cloud.label}"
                } else {
                    remote.inputStream().use { TopicLibraryRepository.replaceFromFullBackup(this, it) }
                }
                val succeeded = result.startsWith("Cloud snapshot restored")
                if (succeeded) {
                    if (cloud == CloudSyncManager.Destination.PRIMARY && revision != null) {
                        SyncRevisionStore.acceptRemote(this, revision)
                        runCatching { PendingChangeSummaryBuilder.rememberApplied(this, incoming) }
                    } else {
                        // A secondary recovery becomes a new local base. Cloud 1 remains the
                        // only authority for ordinary update checks and must be updated explicitly.
                        SyncRevisionStore.markLocalModified(this)
                        TopicLibraryRepository.createFreshBackup(this)
                    }
                }
                remote?.delete()
                runOnUiThread {
                    backupStatus.value = if (succeeded && cloud == CloudSyncManager.Destination.SECONDARY) {
                        "$result from Cloud 2; upload local changes to update Cloud 1"
                    } else result
                    if (succeeded) {
                        cloudConflict.value = null
                        refreshSavedNotes()
                    }
                    cloudSyncStatus.value = CloudSyncManager.status(this)
                }
            } catch (error: Exception) {
                runOnUiThread {
                    backupStatus.value = error.message ?: "The cloud backup could not be restored. Please retry."
                }
            } finally {
                runOnUiThread {
                    endTranscriptionSnapshotChange()
                    refreshSavedNoteDisplay()
                    if (transcriptionForeground) transcriptionBacklog.start()
                    transcriptionBacklog.requestScan()
                }
            }
        }.start()
    }

    private fun setCloudSyncMode(mode: CloudSyncManager.Mode) {
        CloudSyncManager.setMode(this, mode)
        cloudSyncStatus.value = CloudSyncManager.status(this)
    }

    private fun syncCloudNow() {
        if (backupStatus.value.startsWith("Creating fresh full backup")) return
        CloudSyncManager.enqueueNow(this)
        cloudSyncStatus.value = CloudSyncManager.status(this)
    }

    private fun addQuickSettingsTile(missedWake: Boolean) {
        val status = if (missedWake) fnTileSetupStatus else quickTileSetupStatus
        val label = if (missedWake) getString(R.string.rider_fn_tile) else "Rider Record"
        val service = if (missedWake) RiderMissedWakeTileService::class.java else RiderRecordTileService::class.java
        val icon = if (missedWake) R.drawable.ic_rider_fn else R.drawable.ic_rider_record
        val manual = "Swipe down twice, tap Edit, then drag $label into Quick Settings."
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            status.value = manual
            return
        }
        status.value = "Confirm Add for $label in the Android dialog."
        try {
            getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(this, service), label, Icon.createWithResource(this, icon), mainExecutor
            ) { result ->
                status.value = when (result) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                        "$label was added to Quick Settings."
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                        "$label is already in Quick Settings. Swipe across the tiles or use Edit to move it."
                    else -> manual
                }
            }
        } catch (_: RuntimeException) {
            // Some devices only expose the manual tile editor.
            status.value = manual
        }
    }

    private fun createFreshBackup() {
        if (blockWriteForPendingCloud("creating a new backup")) return
        if (CloudSyncManager.manualUploadPending(this)) return
        if (backupStatus.value.startsWith("Creating fresh full backup")) return
        backupStatus.value = "Creating fresh full backup… Please keep Rider Notes open."
        CloudSyncManager.requestFullCheckpointUpload(this)
        SyncRevisionStore.markLocalModified(this, contentChanged = false)
        Thread {
            TopicLibraryRepository.createFreshBackup(this)
                .onSuccess { backup ->
                    runOnUiThread {
                        val status = CloudSyncManager.status(this)
                        backupStatus.value = if (
                            status.destinationName != null &&
                            status.mode != CloudSyncManager.Mode.OFF
                        ) {
                            "Fresh full backup ready (${backup.length() / 1024} KB). Press Upload local changes to send it to ${status.destinationName}."
                        } else {
                            "Fresh full backup ready locally (${backup.length() / 1024} KB). Choose a cloud folder and enable sync before uploading local changes."
                        }
                        cloudSyncStatus.value = CloudSyncManager.status(this)
                    }
                }
                .onFailure { error ->
                    runOnUiThread {
                        backupStatus.value =
                            "Fresh backup failed: ${error.javaClass.simpleName}"
                        cloudSyncStatus.value = CloudSyncManager.status(this)
                    }
                }
        }.start()
    }

    private fun startTopicRecording(groupId: String, index: Int?) {
        val lease = ControlOwnership.tryAcquire(ControlOwner.MANUAL, ControlOperation.RECORDING)
        if (lease == null) {
            backupStatus.value = "Another control operation is active. Try again when it finishes."
            return
        }
        startTopicRecording(TopicRecordingRequest(groupId, index, lease))
    }

    private fun startTopicRecording(request: TopicRecordingRequest) {
        val (groupId, index, lease) = request
        if (!ControlOwnership.isCurrent(lease) || ControlOwnership.snapshot.phase != ControlPhase.ACCEPTED) return
        if (PhoneBattery.rejectRecording(this)) {
            backupStatus.value = PhoneBattery.recordingBlocked
            ControlOwnership.release(lease)
            return
        }
        if (PhoneStorageFeedback.rejectRecording(this)) {
            backupStatus.value = DeviceStorage.retry
            ControlOwnership.release(lease)
            return
        }
        RecordingController.blockingCloudRevision(this)?.let { revision ->
            pendingTopicRecordingRequest = request
            cloudConflict.value = revision
            backupStatus.value =
                "Cloud update from ${revision.deviceName} must be resolved before recording"
            return
        }
        pendingTopicRecordingRequest = null
        TopicLibraryRepository.setPendingRecordingGroup(this, groupId, index)
        val result = RecordingController.startTopicWithLease(this, lease)
        if (!result.contains("requested", ignoreCase = true)) {
            TopicLibraryRepository.clearPendingRecordingGroup(this)
            topicRecordingActive.value = false
            topicRecordingStartedAtElapsedMs.value = null
        } else {
            topicRecordingActive.value = true
        }
        backupStatus.value = result
    }

    private fun handleDeferredCloudWriteIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(
                RecordingController.EXTRA_REVIEW_CLOUD_BEFORE_RECORDING,
                false
            ) != true
        ) return
        intent.removeExtra(RecordingController.EXTRA_REVIEW_CLOUD_BEFORE_RECORDING)
        val revision = SyncRevisionStore.pendingRemote(this)
        if (revision != null) {
            cloudConflict.value = revision
            backupStatus.value =
                "Recording is paused until the newer cloud version is resolved"
        } else {
            resumeDeferredWriteOperation()
        }
    }

    private fun resumeDeferredWriteOperation() {
        RecordingController.resumeDeferredStart(this)?.let { result ->
            backupStatus.value = result
            val successful = result.endsWith("recording start requested")
            ButtonEventStore.record(
                ButtonEvent.recordingResult(
                    message = "Resumed after cloud review: $result",
                    successful = successful
                )
            )
            if (!successful && result.contains("no longer available", ignoreCase = true)) {
                MediaControlGateway.finishVoiceNote(this, delayMs = 0L)
            }
            return
        }
        pendingTopicRecordingRequest?.let { request ->
            pendingTopicRecordingRequest = null
            startTopicRecording(request)
        }
    }

    private fun stopTopicRecording() {
        backupStatus.value = RecordingController.stop(this)
        // Keep the stop control visible until the service confirms capture ended.
        if (!RecordingController.isRecordingOrStarting && !RecordingController.isFinishingRecording) {
            topicRecordingActive.value = false
            topicRecordingStartedAtElapsedMs.value = null
        }
    }

    private fun stopTranscription(note: SavedVoiceNote) {
        backupStatus.value = ScribTranscriber.stop(this, note.audioFile)
        refreshSavedNotes()
    }

    private fun retryTranscription(note: SavedVoiceNote) {
        if (transcriptionSnapshotChange || importingNotesBackup || cloudResolutionProgress.value != null) {
            backupStatus.value = "Transcription will be available after the current restore finishes."
            return
        }
        if (blockWriteForPendingCloud("retrying transcription")) return
        if (PhoneMediaStorage.isCloudOnly(this, note.audioFile)) {
            mediaPlaybackMessage.value = "Downloading ${note.title} for transcription…"
            transcriptionDownloadMessageActive = true
            transcriptionBacklog.restoreForManualRetry(note.audioFile) { result ->
                transcriptionDownloadMessageActive = false
                if (!isDestroyed) result.onSuccess {
                    mediaPlaybackMessage.value = null
                    retryTranscription(note)
                }.onFailure { mediaPlaybackMessage.value = it.message ?: "Tap Retry transcription to try again." }
            }
            return
        }
        backupStatus.value = ScribTranscriber.retry(this, note.audioFile)
        refreshSavedNotes()
    }

    private fun refreshGestureActions() {
        gestureActions.value = RemotePressPatternDetector.Gesture.values().associateWith {
            GestureActionConfig.actionFor(this, it)
        }
    }

    private fun setGestureAction(
        gesture: RemotePressPatternDetector.Gesture,
        action: GestureActionConfig.Action
    ) {
        GestureActionConfig.setAction(this, gesture, action)
        refreshGestureActions()
    }

    private fun resetGestureActions() {
        GestureActionConfig.reset(this)
        refreshGestureActions()
        remoteSetupStatus.value = "Gesture actions reset to Beauty-R1 defaults"
    }

    private fun playOrPauseNote(note: SavedVoiceNote) {
        if (note.textOnly) return
        if (playingFileName.value == note.audioFile.name || note.audioFile.isFile) {
            playOrPauseNoteFile(note, note.audioFile)
            return
        }
        if (downloadingRecording.value != null) return
        val state = ControlOwnership.snapshot
        if (state.lease != null) {
            mediaPlaybackMessage.value = "Another control operation is active. Try again when it finishes."
            return
        }
        val request = DeferredNotePlaybackRequest(++notePlaybackRequestGeneration, state.revision)
        pendingNotePlaybackDownload = request
        downloadingRecording.value = note.audioFile.name
        mediaPlaybackMessage.value = "Downloading ${note.title}…"
        // Network transfer holds no control lease. Other operations remain usable.
        Thread {
            val result = runCatching { PhoneMediaStorage.obtain(this, note.audioFile) }
            runOnUiThread {
                if (pendingNotePlaybackDownload !== request) return@runOnUiThread
                pendingNotePlaybackDownload = null
                downloadingRecording.value = null
                if (isDestroyed || isFinishing) return@runOnUiThread
                result.onSuccess {
                    if (request.canRequestPlayback(notePlaybackRequestGeneration, ControlOwnership.snapshot)) {
                        playOrPauseNoteFile(note, it, request)
                    } else if (request.generation == notePlaybackRequestGeneration) {
                        mediaPlaybackMessage.value = "Download complete. Tap Play when you're ready."
                    }
                }.onFailure {
                    PhoneStorageFeedback.report(this, it)
                    if (request.generation == notePlaybackRequestGeneration) {
                        mediaPlaybackMessage.value = it.message ?: "Download failed. Tap Play to try again."
                    }
                }
            }
        }.start()
    }

    private fun withNotePlaybackOwnership(
        request: DeferredNotePlaybackRequest? = null,
        operation: () -> Unit
    ) {
        val lease = ControlOwnership.tryAcquire(ControlOwner.MANUAL, ControlOperation.PLAYBACK)
        if (lease == null) {
            mediaPlaybackMessage.value = if (request == null) {
                "Another control operation is active. Try again when it finishes."
            } else {
                "Download complete. Tap Play when you're ready."
            }
            return
        }
        try {
            // Revalidate after admission too: another operation could have
            // started and finished between the completion check and this claim.
            if (request != null && !request.matchesAdmission(
                    notePlaybackRequestGeneration, ControlOwnership.snapshot, lease
                )) {
                if (request.generation == notePlaybackRequestGeneration) {
                    mediaPlaybackMessage.value = "Download complete. Tap Play when you're ready."
                }
                return
            }
            if (!ControlOwnership.markActive(lease) || !MediaControlGateway.cancelPendingResumeForPlayback(lease)) return
            notePlaybackRequestGeneration++
            mediaPlaybackMessage.value = null
            operation()
        } finally {
            ControlOwnership.markFinishing(lease)
            ControlOwnership.release(lease)
        }
    }

    private fun playOrPauseNoteFile(
        note: SavedVoiceNote,
        audio: File,
        request: DeferredNotePlaybackRequest? = null
    ) {
        withNotePlaybackOwnership(request) {
            try {
                if (playingFileName.value == note.audioFile.name) {
                    val player = notePlayer ?: return@withNotePlaybackOwnership
                    if (player.isPlaying) {
                        player.pause()
                        playbackPaused.value = true
                        playbackHandler.removeCallbacks(playbackProgress)
                    } else {
                        player.start()
                        playbackPaused.value = false
                        playbackHandler.post(playbackProgress)
                    }
                    return@withNotePlaybackOwnership
                }

                stopNotePlayback(invalidatePendingRequest = false)
                PhoneMediaStorage.protectPlayback(audio)
                val player = MediaPlayer()
                notePlayer = player
                player.apply {
                    setDataSource(audio.absolutePath)
                    setOnCompletionListener { completed ->
                        if (notePlayer === completed) stopNotePlayback(invalidatePendingRequest = false)
                    }
                    setOnErrorListener { failed, _, _ ->
                        if (notePlayer === failed) stopNotePlayback(invalidatePendingRequest = false)
                        true
                    }
                    prepare()
                    playingDurationMs.value = duration.toLong()
                    playingPositionMs.value = 0L
                    start()
                }
                playingFileName.value = note.audioFile.name
                playbackPaused.value = false
                playbackHandler.removeCallbacks(playbackProgress)
                playbackHandler.post(playbackProgress)
            } catch (_: Exception) {
                stopNotePlayback(invalidatePendingRequest = false)
                mediaPlaybackMessage.value = "Audio could not play. Tap Play to try again."
            }
        }
    }

    private fun seekNotePlayback(positionMs: Long) {
        val player = notePlayer ?: return
        withNotePlaybackOwnership {
            val bounded = positionMs.coerceIn(0L, playingDurationMs.value)
            runCatching { player.seekTo(bounded.toInt()) }
                .onSuccess { playingPositionMs.value = bounded }
                .onFailure { mediaPlaybackMessage.value = "Audio position could not change. Try again." }
        }
    }

    private fun stopNotePlaybackFromControl() {
        withNotePlaybackOwnership { stopNotePlayback(invalidatePendingRequest = false) }
    }

    private fun stopNotePlayback(invalidatePendingRequest: Boolean = true) {
        if (invalidatePendingRequest) notePlaybackRequestGeneration++
        playbackHandler.removeCallbacks(playbackProgress)
        val player = notePlayer
        notePlayer = null
        if (player != null) {
            runCatching { if (player.isPlaying) player.stop() }
            runCatching { player.release() }
        }
        playingFileName.value = null
        playingPositionMs.value = 0L
        playingDurationMs.value = 0L
        playbackPaused.value = false
        PhoneMediaStorage.protectPlayback(null)
    }

    private fun requestExport(notes: List<SavedVoiceNote>) {
        if (notes.isEmpty()) return
        pendingExportNotes = notes
        val timestamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
        exportBackupLauncher.launch("RiderNotes_Backup_$timestamp.zip")
    }

    private fun exportPendingNotes(destination: android.net.Uri) {
        val selected = pendingExportNotes
        pendingExportNotes = emptyList()
        if (selected.isEmpty()) return
        backupStatus.value = "Preparing export…"
        Thread {
            val result = runCatching {
                DeviceStorage.requireSpace(cacheDir)
                val staged = File.createTempFile("rider-note-export-", ".zip", cacheDir)
                try {
                    ZipOutputStream(staged.outputStream().buffered()).use { zip ->
                        val added = mutableSetOf<String>()
                        selected.forEach { note ->
                            val parent = note.audioFile.parentFile ?: return@forEach
                            val base = note.audioFile.nameWithoutExtension
                            val extensions = listOf(note.audioFile.extension.lowercase(), "json", "txt", "vtt", "srt")
                            extensions.distinct().forEach { extension ->
                                val file = File(parent, "$base.$extension")
                                if (extension == "txt" && added.add("$base.txt")) {
                                    zip.putNextEntry(ZipEntry("$base.txt"))
                                    zip.write(exportText(note).toByteArray(Charsets.UTF_8))
                                    zip.closeEntry()
                                } else if ((file.isFile || PhoneMediaStorage.isCloudOnly(this, file)) && added.add(file.name)) {
                                    zip.putNextEntry(ZipEntry(file.name))
                                    PhoneMediaStorage.obtain(this, file).inputStream().use { it.copyTo(zip) }
                                    zip.closeEntry()
                                }
                            }
                        }
                    }
                    contentResolver.openOutputStream(destination)?.use { stream ->
                        staged.inputStream().use { it.copyTo(stream) }
                    } ?: error("The export destination could not be opened.")
                } finally {
                    staged.delete()
                }
            }
            runOnUiThread {
                result.exceptionOrNull()?.let { PhoneStorageFeedback.report(this, it) }
                backupStatus.value = result.fold(
                    onSuccess = { "Exported ${selected.size} note(s)." },
                    onFailure = { "Export failed. ${it.message ?: "Try again."}" }
                )
            }
        }.start()
    }

    private fun requestImport() {
        if (importingNotesBackup || blockWriteForPendingCloud("importing a backup")) return
        importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
    }

    private fun importBackup(source: android.net.Uri) {
        if (importingNotesBackup || transcriptionSnapshotChange || blockWriteForPendingCloud("importing a backup")) return
        importingNotesBackup = true
        backupStatus.value = "Restoring Notes backup…"
        beginTranscriptionSnapshotChange()
        Thread {
            val result = runCatching {
                transcriptionBacklog.awaitIdleIo()
                val staged = Files.createTempDirectory(filesDir.toPath(), "rider-note-import-").toFile()
                try {
                    contentResolver.openInputStream(source)?.use { NoteBackupRestore.stageZip(it, staged) }
                        ?: error("Backup could not be opened")
                    synchronized(TopicLibraryRepository) {
                        if (SyncRevisionStore.pendingRemote(this) != null) return@synchronized null
                        val folder = File(filesDir, "voice_notes").apply { mkdirs() }
                        val evictedNotes = PhoneMediaStorage.evictedRecordings(this)
                            .mapTo(hashSetOf()) { it.nameWithoutExtension }
                        NoteBackupRestore.install(staged, folder, evictedNotes).also {
                            if (it.notes > 0) SyncRevisionStore.markLocalModified(this)
                        }
                    }
                } finally {
                    staged.deleteRecursively()
                }
            }
            runOnUiThread {
                endTranscriptionSnapshotChange()
                importingNotesBackup = false
                result.onSuccess { restored ->
                    if (restored == null) {
                        if (!blockWriteForPendingCloud("importing a backup")) {
                            backupStatus.value = "Cloud version changed. Import the backup again."
                        }
                    } else {
                        refreshSavedNotes()
                        backupStatus.value =
                            "Backup restored: ${restored.notes} note(s), ${restored.files} file(s). " +
                                "Expand its source heading to view it."
                    }
                }.onFailure { error ->
                    PhoneStorageFeedback.report(this, error)
                    backupStatus.value = "Import failed: ${error.javaClass.simpleName}"
                }
                if (transcriptionForeground) transcriptionBacklog.start()
                transcriptionBacklog.requestScan()
            }
        }.start()
    }

    private fun exportText(note: SavedVoiceNote): String = buildString {
        appendLine("RIDER NOTES RECORDING")
        appendLine("Source: ${note.sourceApp}")
        appendLine("Title: ${note.title}")
        note.module?.let { appendLine("Module: $it") }
        note.author?.let { appendLine("${creatorLabel(note.sourceApp)}: $it") }
        note.chapter?.let { appendLine("Chapter / episode: $it") }
        note.playbackPositionLabel?.let { appendLine("Media position: $it") }
        note.sourceUrlAtPlaybackPosition?.let { appendLine("Open source at this time: $it") }
        if (note.sourceUrlAtPlaybackPosition == null) {
            note.sourceSearchUrl?.let { appendLine("Search source by title: $it") }
        }
        appendLine("Recorded: ${note.recordedAtLabel}")
        appendLine("Audio file: ${note.audioFile.name}")
        appendLine("Transcription status: ${note.transcriptionStatus}")
        appendLine()
        appendLine("TRANSCRIPT")
        appendLine(note.transcript ?: "Transcript not available.")
    }

    private fun openSourceAtTimestamp(note: SavedVoiceNote) {
        val url = note.sourceUrlAtPlaybackPosition ?: return
        openMediaUrl(note, url)
    }

    private fun searchSourceTitle(note: SavedVoiceNote) {
        val url = note.sourceSearchUrl ?: return
        openMediaUrl(note, url)
    }

    private fun openMediaUrl(note: SavedVoiceNote, url: String) {
        val preferredPackage = when (note.sourceApp) {
            "YouTube" -> "com.google.android.youtube"
            "YouTube Music" -> "com.google.android.apps.youtube.music"
            else -> null
        }
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
            if (preferredPackage != null) intent.setPackage(preferredPackage)
            startActivity(intent)
        }.recoverCatching {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        }.onFailure { error ->
            backupStatus.value = "Could not open source: ${error.javaClass.simpleName}"
        }
    }

    private fun copyNoteTitle(note: SavedVoiceNote) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Rider Notes title", note.title))
        backupStatus.value = "Title copied: ${note.title}"
    }

    private fun setManualSourceLink(note: SavedVoiceNote, enteredUrl: String): Boolean {
        if (blockWriteForPendingCloud("editing a media link")) return false
        val canonicalUrl = YouTubeSourceLink.canonicalUrl(note.sourceApp, enteredUrl)
        if (canonicalUrl == null) {
            backupStatus.value = "Please enter a valid ${note.sourceApp} video link."
            return false
        }
        val updated = SavedVoiceNoteRepository.applySourceUrlToMatchingNotes(
            context = this,
            sourceApp = note.sourceApp,
            title = note.title,
            author = note.author,
            sourceUrl = canonicalUrl
        )
        val savedUrl = SavedVoiceNoteRepository.findReusableSourceUrl(
            context = this,
            sourceApp = note.sourceApp,
            title = note.title,
            author = note.author
        )
        if (savedUrl != canonicalUrl) {
            backupStatus.value = "The link could not be saved to this title group."
            return false
        }
        refreshSavedNotes()
        if (updated > 0) SyncRevisionStore.markLocalModified(this)
        backupStatus.value = if (updated > 0) {
            "Link saved to $updated ${note.sourceApp} recording(s) with the same title and channel."
        } else {
            "This link is already saved for the title and channel."
        }
        return true
    }

    private fun blockWriteForPendingCloud(action: String): Boolean {
        val revision = SyncRevisionStore.pendingRemote(this) ?: return false
        cloudConflict.value = revision
        backupStatus.value =
            "Read-only: resolve the newer cloud version from ${revision.deviceName} before $action"
        return true
    }

    private fun handleSharedMediaIntent(sharedIntent: Intent?) {
        if (sharedIntent?.action != Intent.ACTION_SEND || sharedIntent.type != "text/plain") return
        val sharedText = sharedIntent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            ?.toString()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        if (sharedText == null) {
            sharedLinkStatus.value = "No YouTube link was included in the shared item."
            return
        }

        val identity = MediaControlGateway.currentYouTubeIdentity(this)
        val sharedSource = YouTubeSourceLink.fromSharedText(
            sharedText,
            identity?.packageName
        )
        if (sharedSource == null) {
            sharedLinkStatus.value =
                "The shared text did not contain a supported YouTube link."
            return
        }

        val currentlyPlayingIdentity = identity?.takeIf {
            it.packageName == sharedSource.packageName && it.isPlaying
        }
        val sharedTitle = sharedIntent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)
            ?.toString()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: identity
                ?.takeIf { it.packageName == sharedSource.packageName }
                ?.title
        SharedMediaLinkStore.stage(
            context = this,
            packageName = sharedSource.packageName,
            sourceUrl = sharedSource.sourceUrl,
            currentlyPlayingTitle = currentlyPlayingIdentity?.title,
            currentlyPlayingAuthor = currentlyPlayingIdentity?.author,
            sharedTitle = sharedTitle
        )
        refreshSharedLinkStatus()
    }

    private fun refreshSharedLinkStatus() {
        sharedLinkStatus.value = SharedMediaLinkStore.currentLinks(this)
            .joinToString("\n\n") { link ->
                val source = if (
                    link.packageName == YouTubeSourceLink.YOUTUBE_MUSIC_PACKAGE
                ) {
                    "YouTube Music"
                } else {
                    "YouTube"
                }
                val state = if (link.isBoundToCurrentItem) "Current" else "Queued"
                val title = link.title ?: "Waiting for playback title"
                "$state $source link\nTitle: $title\nLink: ${link.sourceUrl}"
            }
    }

    private fun enableScrib() {
        scribStatus.value = ScribTranscriber.enableScrib(this)
        transcriptionBacklog.requestScan(manual = true)
    }

    private fun setAutoTranscriptionRetry(enabled: Boolean) {
        ScribTranscriber.setAutoRetryEnabled(this, enabled)
        autoTranscriptionRetry.value = enabled
        transcriptionBacklog.requestScan()
    }

    private fun processTranscriptionBacklog() {
        if (blockWriteForPendingCloud("processing transcriptions")) return
        transcriptionBacklog.requestScan(manual = true)
    }

    private fun selectTranscriptionLanguage(mode: String) {
        ScribTranscriber.setLanguageMode(this, mode)
        transcriptionLanguage.value = mode
    }

    private fun startRemoteSetup() {
        remoteTraining = true
        RemoteButtonConfig.setTraining(this, true)
        remoteTrainingDevice = null
        remoteTrainingSignals.clear()
        remoteTrainingPresses = 0
        remoteSetupStatus.value =
            "Press your chosen Bluetooth button four times within 15 seconds"
        remoteSetupHandler.removeCallbacks(remoteTrainingTimeout)
        remoteSetupHandler.postDelayed(remoteTrainingTimeout, REMOTE_TRAINING_TIMEOUT_MS)
    }

    private fun resetRemoteToBeauty() {
        remoteSetupHandler.removeCallbacks(remoteTrainingTimeout)
        remoteTraining = false
        RemoteButtonConfig.resetToBeauty(this)
        remoteSetupStatus.value = "Reset complete: Beauty-R1 is the active remote"
    }

    private fun copyResults() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = ButtonEventStore.asShareableText()
            .ifBlank { "No Beauty-R1 signals captured yet." }
        clipboard.setPrimaryClip(ClipData.newPlainText("Beauty-R1 signal test", text))
    }

    private enum class VoiceLaunch { REGULAR, ASSISTANT }

    private class VoiceCommandSession(
        val lease: ControlLease,
        val playbackTarget: MediaControlGateway.VoicePlaybackTarget,
        val volumeTarget: MediaControlGateway.VoicePlaybackTarget,
        val playingAtEntry: MediaControlGateway.VoiceCommandMedia?,
        val assistantId: String?
    ) {
        var retryAvailable = true
        var awaitingRewindDuration = false
        var rewindAnswerAttempted = false
    }

    private data class CloudResolutionFailure(
        val revisionId: String,
        val message: String,
        val missingRecording: String?
    )

    companion object {
        private val cloudResolutionProgress = mutableStateOf<String?>(null)
        private val cloudResolutionError = mutableStateOf<CloudResolutionFailure?>(null)
        private var requestedCloudRecording: Pair<String, String>? = null
        private var downloadedRecordingsRevision: String? = null
        private val downloadedRecordings = mutableMapOf<String, Uri>()
        private const val RECORDING_PERMISSION_REQUEST = 4102
        private const val VOICE_ON_OPEN = "listen_on_launch"
        private const val VOICE_ASSISTANT_HANDOFF_MS = 400L
        private const val REMOTE_TRAINING_TIMEOUT_MS = 15_000L
        private const val PLAYBACK_PROGRESS_STEP_MS = 250L
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DetectorScreen(
    uploadMail: UploadMailState,
    detectorEnabled: State<Boolean>,
    onOpenAccessibilitySettings: () -> Unit,
    microphoneEnabled: State<Boolean>,
    onRequestMicrophone: () -> Unit,
    scribStatus: State<String>,
    onEnableScrib: () -> Unit,
    transcriptionLanguage: State<String>,
    onSelectTranscriptionLanguage: (String) -> Unit,
    autoTranscriptionRetry: State<Boolean>,
    onAutoTranscriptionRetryChange: (Boolean) -> Unit,
    transcriptionQueueSummary: State<TranscriptionQueueSummary>,
    transcriptionBacklogMessage: State<String>,
    transcriptionBacklogBusy: State<Boolean>,
    onProcessTranscriptionBacklog: () -> Unit,
    savedNotes: State<List<SavedVoiceNote>>,
    topicNotes: State<List<SavedVoiceNote>>,
    initialNotes: State<InitialNotes>,
    launchScan: LaunchScan,
    playingFileName: State<String?>,
    playingPositionMs: State<Long>,
    playingDurationMs: State<Long>,
    playbackPaused: State<Boolean>,
    mediaPlaybackMessage: androidx.compose.runtime.MutableState<String?>,
    onRefreshNotes: () -> Unit,
    onPlayNote: (SavedVoiceNote) -> Unit,
    onStopNote: () -> Unit,
    onSeekNote: (Long) -> Unit,
    onDeleteNotes: (List<SavedVoiceNote>) -> Boolean,
    backupStatus: State<String>,
    sharedLinkStatus: State<String>,
    onExportNotes: (List<SavedVoiceNote>) -> Unit,
    onImportBackup: () -> Unit,
    onClear: () -> Unit,
    onCopy: () -> Unit,
    remoteSetupStatus: State<String>,
    onStartRemoteSetup: () -> Unit,
    onResetRemote: () -> Unit,
    gestureActions: State<Map<RemotePressPatternDetector.Gesture, GestureActionConfig.Action>>,
    onSetGestureAction: (RemotePressPatternDetector.Gesture, GestureActionConfig.Action) -> Unit,
    onResetGestureActions: () -> Unit,
    onStopTranscription: (SavedVoiceNote) -> Unit,
    onRetryTranscription: (SavedVoiceNote) -> Unit,
    onCopyTitle: (SavedVoiceNote) -> Unit,
    onOpenSource: (SavedVoiceNote) -> Unit,
    onSearchSource: (SavedVoiceNote) -> Unit,
    onSetManualSourceLink: (SavedVoiceNote, String) -> Boolean,
    cloudSyncStatus: State<CloudSyncManager.Status>,
    onChooseCloudFolder: () -> Unit,
    onChooseSecondaryCloudFolder: () -> Unit,
    onOpenCloudFolder: () -> Unit,
    onOpenSecondaryCloudFolder: () -> Unit,
    onCopyCloudFolder: () -> Unit,
    onCopySecondaryCloudFolder: () -> Unit,
    onSetCloudWebLink: (String) -> Boolean,
    onSetSecondaryCloudWebLink: (String) -> Boolean,
    onRemoveCloudFolder: () -> Unit,
    onRemoveSecondaryCloudFolder: () -> Unit,
    onReplaceLocalFromCloud: () -> Unit,
    onSetCloudSyncMode: (CloudSyncManager.Mode) -> Unit,
    onSyncNow: () -> Unit,
    onCheckCloud: () -> Unit,
    onCreateFreshBackup: () -> Unit,
    onStartTopicRecording: (String, Int?) -> Unit,
    onStopTopicRecording: () -> Unit,
    topicRecordingActive: State<Boolean>,
    topicRecordingStartedAtElapsedMs: State<Long?>,
    quickTileSetupStatus: State<String>,
    onAddQuickTile: () -> Unit,
    fnTileSetupStatus: State<String>,
    onAddFnTile: () -> Unit,
    handsFreeStatus: @Composable () -> Unit,
    voiceModeSettings: @Composable () -> Unit,
    voiceModeStatus: @Composable () -> Unit
) {
    val events = ButtonEventStore.events.collectAsState()
    val readingPreferences = LocalReadingPreferences.current
    val readingSettings = readingPreferences.settings
    val selectedTab = remember { mutableStateOf(readingSettings.startTab) }
    // Restoring Home keeps the launch flag but never requests another visit animation.
    var homeVisit by remember { mutableIntStateOf(0) }
    var entrancePlayed by rememberSaveable { mutableStateOf(false) }
    val entrance = rememberBrandEntrance(
        alreadyPlayed = entrancePlayed,
        onStarted = { entrancePlayed = true },
        dataReady = initialNotes.value == InitialNotes.READY,
        loadFailed = initialNotes.value == InitialNotes.FAILED,
        scan = launchScan,
        startupMusicEnabled = readingSettings.startupMusic
    )
    val expandedSources = remember { mutableStateOf(readingPreferences.expandedNoteSources()) }
    val expandedTitles = remember { mutableStateOf(readingPreferences.expandedNoteTitles()) }
    var showAppearance by remember { mutableStateOf(false) }
    var showNotesDisplay by remember { mutableStateOf(false) }
    var showNoteSearch by remember { mutableStateOf(false) }
    var showNotesMenu by remember { mutableStateOf(false) }
    var showFullBackupStatus by remember { mutableStateOf(false) }
    if (showFullBackupStatus) {
        AlertDialog(onDismissRequest = { showFullBackupStatus = false },
            title = { Text("Backup status") },
            text = { Text(backupStatus.value, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TactileTextButton(onClick = { showFullBackupStatus = false }) { Text("Close") } })
    }
    LaunchedEffect(selectedTab.value) {
        readingPreferences.update { it.copy(startTab = selectedTab.value) }
    }
    LaunchedEffect(expandedSources.value, expandedTitles.value) {
        readingPreferences.saveNoteGroups(expandedSources.value, expandedTitles.value)
    }
    if (showAppearance) AppearanceDialog { showAppearance = false }
    if (showNotesDisplay) ReadingOptionsDialog(notes = true) { showNotesDisplay = false }
    val selectedNotePaths = remember { mutableStateOf<Set<String>>(emptySet()) }
    var requestedNote by remember { mutableStateOf<NoteNavigation?>(null) }
    var highlightedNote by remember { mutableStateOf<NoteNavigation?>(null) }
    var requestedTopicPointId by remember { mutableStateOf<String?>(null) }
    val notesListState = rememberLazyListState()
    val showDeleteConfirmation = remember { mutableStateOf(false) }
    val showLinkGuide = remember { mutableStateOf(false) }
    val showSharedLinkDetails = remember { mutableStateOf(false) }
    val manualLinkTarget = remember { mutableStateOf<SavedVoiceNote?>(null) }
    val manualLinkText = remember { mutableStateOf("") }
    val showCloudWebLinkDialog = remember { mutableStateOf(false) }
    val cloudWebLinkDestination = remember {
        mutableStateOf(CloudSyncManager.Destination.PRIMARY)
    }
    val cloudWebLinkText = remember { mutableStateOf("") }
    val cloudWebLinkError = remember { mutableStateOf(false) }
    val addToTopicNote = remember { mutableStateOf<SavedVoiceNote?>(null) }
    val showTopChanges = remember { mutableStateOf(false) }
    val notesSearchQuery = remember { mutableStateOf("") }
    fun showNote(note: SavedVoiceNote, area: NoteArea? = null) {
        notesSearchQuery.value = ""
        val source = NoteGrouping.sourceLabel(note.sourceApp)
        expandedSources.value = NoteGrouping.setExpanded(expandedSources.value, source, true)
        if (NoteGrouping.hasTitleGroups(source)) {
            val groupKey = NoteGrouping.titleKey(source, note.title, note.author)
            expandedTitles.value = NoteGrouping.setExpanded(expandedTitles.value, "$source::$groupKey", true)
        }
        requestedTopicPointId = null
        highlightedNote = null
        requestedNote = NoteNavigation(note.audioFile.absolutePath, area)
        selectedTab.value = 1
    }
    fun openChangeTarget(target: PendingChangeTarget): Boolean {
        when (target) {
            is PendingChangeTarget.Note -> {
                val note = savedNotes.value.firstOrNull { it.audioFile.name == target.audioFileName } ?: return false
                showNote(note, target.area)
            }
            is PendingChangeTarget.TopicPoint -> {
                requestedNote = null
                highlightedNote = null
                requestedTopicPointId = target.placementId
                selectedTab.value = 3
            }
        }
        return true
    }
    val context = LocalContext.current
    val appliedVersion by PendingChangeSummaryBuilder.appliedVersion.collectAsState()
    val appliedChanges = remember(context, appliedVersion) { PendingChangeSummaryBuilder.visibleApplied(context) }
    var showSyncedChanges by remember(appliedChanges) { mutableStateOf(false) }
    val otherDeviceNotices by PendingDeviceSignals.notices.collectAsState()
    val otherDeviceStatuses by PendingDeviceSignals.deviceStatuses.collectAsState()
    var showDeviceStatuses by remember { mutableStateOf(false) }
    var deviceStatusClock by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(context) {
        while (true) {
            delay(60_000L)
            deviceStatusClock = System.currentTimeMillis()
        }
    }
    var lowBattery by remember(context) { mutableStateOf(PhoneBattery.lowPercent(context)) }
    fun storageIsLow() = DeviceStorage.almostFull(context.filesDir) || DeviceStorage.almostFull(context.cacheDir)
    var lowDeviceStorage by remember(context) { mutableStateOf(storageIsLow()) }
    LaunchedEffect(context) {
        while (true) {
            lowBattery = PhoneBattery.lowPercent(context)
            lowDeviceStorage = storageIsLow()
            delay(3_000)
        }
    }
    val mediaScope = rememberCoroutineScope()
    var showMediaStorage by remember { mutableStateOf(false) }
    var storageSettings by remember { mutableStateOf(PhoneMediaStorage.settings(context)) }
    var storageStatus by remember { mutableStateOf(PhoneMediaStorage.status(context)) }
    var storageStats by remember { mutableStateOf(emptyList<String>()) }
    var restoringAll by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        while (true) {
            withContext(Dispatchers.IO) { PhoneMediaStorage.pruneCache(context) }
            delay(60_000)
        }
    }
    LaunchedEffect(mediaPlaybackMessage.value) {
        while (mediaPlaybackMessage.value?.startsWith("No allowed internet") == true) {
            if (PhoneMediaStorage.connected(context)) mediaPlaybackMessage.value = null
            else delay(2_000)
        }
    }
    LaunchedEffect(showMediaStorage) {
        if (!showMediaStorage) return@LaunchedEffect
        while (true) {
            storageStats = withContext(Dispatchers.IO) { PhoneMediaStorage.statistics(context) }
            storageStatus = if (storageSettings.enabled && !PhoneMediaStorage.connected(context)) {
                "Waiting for the selected connection. Local copies are safe."
            } else PhoneMediaStorage.status(context)
            delay(2_000)
        }
    }
    if (showMediaStorage) {
        MediaStorageDialog(
            settings = storageSettings,
            statistics = storageStats,
            status = storageStatus,
            busy = restoringAll || storageStatus.startsWith("Verifying"),
            unmeteredLabel = "Wi‑Fi or unmetered only",
            anyNetworkLabel = "Wi‑Fi or mobile data",
            onSave = {
                PhoneMediaStorage.saveSettings(context, it)
                storageSettings = it
            },
            onRun = {
                PhoneMediaStorage.runNow(context)
                storageStatus = PhoneMediaStorage.status(context)
            },
            onDownloadAll = {
                mediaScope.launch {
                    restoringAll = true
                    withContext(Dispatchers.IO) { runCatching { PhoneMediaStorage.restoreAll(context) } }
                        .onFailure { PhoneStorageFeedback.report(context, it) }
                    restoringAll = false
                    onRefreshNotes()
                }
            },
            onDismiss = { showMediaStorage = false }
        )
    }
    var showLastApplied by remember { mutableStateOf(false) }
    if (showLastApplied) {
        val last = PendingChangeSummaryBuilder.lastApplied(context)
        AlertDialog(onDismissRequest = { showLastApplied = false },
            title = { Text("Last applied cloud update") },
            text = { if (last == null) Text("No update has been recorded yet.") else ChangeDetails(last.notes, last.topics) },
            confirmButton = { TextButton(onClick = { showLastApplied = false }) { Text("Close") } })
    }
    val cloudWriteLocked = cloudSyncStatus.value.pendingRemote != null ||
        cloudSyncStatus.value.syncState == CloudSyncManager.SyncState.CLOUD_UPDATE_AVAILABLE
    // The long-press action loads the current snapshot before it opens the picker.
    val topicPickerLibrary = remember { mutableStateOf(TopicLibrary()) }
    val topicPickerGroupId = remember { mutableStateOf<String?>(null) }
    val topicPickerCreatingFolder = remember { mutableStateOf(false) }
    val topicPickerNewFolderName = remember { mutableStateOf("") }
    val setupPreferences = remember {
        context.getSharedPreferences("rider_notes_first_run_guide", Context.MODE_PRIVATE)
    }
    val setupGuideStep = remember {
        mutableIntStateOf(
            if (setupPreferences.getBoolean("completed", false)) -1
            else setupPreferences.getInt("step", 0).coerceIn(0, 5)
        )
    }
    val setupGuideIsDemo = remember { mutableStateOf(false) }
    val selectedNotes = remember(savedNotes.value, selectedNotePaths.value) {
        if (selectedNotePaths.value.isEmpty()) emptyList()
        else savedNotes.value.filter { it.audioFile.absolutePath in selectedNotePaths.value }
    }

    fun advanceSetupGuide() {
        var next = setupGuideStep.intValue + 1
        if (setupGuideIsDemo.value && next == 1 && detectorEnabled.value) next = 2
        if (next > 5) {
            if (!setupGuideIsDemo.value) {
                setupPreferences.edit().putBoolean("completed", true).remove("step").apply()
            }
            setupGuideStep.intValue = -1
            setupGuideIsDemo.value = false
        } else {
            setupGuideStep.intValue = next
            if (!setupGuideIsDemo.value) setupPreferences.edit().putInt("step", next).apply()
        }
    }

    if (setupGuideStep.intValue >= 0) {
        val step = setupGuideStep.intValue
        val titles = listOf(
            "Add Quick Settings tiles",
            "Enable the Rider Notes button service",
            "Choose your cloud-sync folder",
            "Review gesture actions",
            "Choose transcription language",
            "Train your Bluetooth button"
        )
        val descriptions = listOf(
            "Rider Record starts or stops a note. Rider FN saves a missed wake while hands-free listening is on. Add each tile separately.",
            "Android Accessibility must allow Rider Notes to receive the configured remote-button events while another media app is open.",
            "Choose a Google Drive, OneDrive, or other Android document-provider folder, then select Off, Wi-Fi only, or any network on the Home page.",
            "The defaults are single: play/pause, double: record, triple: rewind, and four presses: forward. You can change every mapping later on Home.",
            "Choose Auto, English, or Kannada. This controls the language request sent to Scrib for future transcripts.",
            "Optional: train another Bluetooth remote by pressing its button four times within 15 seconds. Beauty-R1 remains the default until training succeeds."
        )
        AlertDialog(
            onDismissRequest = { },
            title = { Text("First-time setup ${step + 1} of 6\n${titles[step]}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(descriptions[step])
                    when (step) {
                        0 -> {
                            Button(onClick = onAddQuickTile, modifier = Modifier.fillMaxWidth()) {
                                Text("Add Rider Record tile")
                            }
                            Text(quickTileSetupStatus.value, style = MaterialTheme.typography.bodySmall)
                            Button(onClick = onAddFnTile, modifier = Modifier.fillMaxWidth()) {
                                Text("Add Rider FN tile")
                            }
                            if (fnTileSetupStatus.value.isNotBlank()) {
                                Text(fnTileSetupStatus.value, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        1 -> Button(onClick = onOpenAccessibilitySettings, modifier = Modifier.fillMaxWidth()) {
                            Text("Open Accessibility settings")
                        }
                        2 -> Button(onClick = onChooseCloudFolder, modifier = Modifier.fillMaxWidth()) {
                            Text("Choose cloud folder")
                        }
                        3 -> Text(
                            "Current mappings are shown in Gesture action settings on Home after this guide.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        4 -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                ScribTranscriber.LANGUAGE_AUTO to "Auto",
                                ScribTranscriber.LANGUAGE_ENGLISH to "English",
                                ScribTranscriber.LANGUAGE_KANNADA to "Kannada"
                            ).forEach { (mode, label) ->
                                val selected = transcriptionLanguage.value == mode
                                if (selected) Button(
                                    onClick = { onSelectTranscriptionLanguage(mode) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("✓ $label") }
                                else OutlinedButton(
                                    onClick = { onSelectTranscriptionLanguage(mode) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(label) }
                            }
                        }
                        5 -> Button(onClick = onStartRemoteSetup, modifier = Modifier.fillMaxWidth()) {
                            Text("Start 15-second remote training")
                        }
                    }
                    Text(
                        if (setupGuideIsDemo.value) {
                            "Demo mode: configured Accessibility is skipped automatically. No existing setting is reset."
                        } else {
                            "This guide is shown only after a new installation. Skipping affects only this step; every option remains available on Home."
                        },
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = ::advanceSetupGuide) {
                    Text(if (step == 5) "Finish setup" else "Next")
                }
            },
            dismissButton = {
                TextButton(onClick = ::advanceSetupGuide) { Text("Skip this step") }
            }
        )
    }

    if (showCloudWebLinkDialog.value) {
        AlertDialog(
            onDismissRequest = { showCloudWebLinkDialog.value = false },
            title = { Text("${cloudWebLinkDestination.value.label} browser link") },
            text = {
                Column {
                    Text(
                        "Paste the browser link for the same folder used by cloud backup " +
                            "(Google Drive, OneDrive, Dropbox, or another provider)."
                    )
                    OutlinedTextField(
                        value = cloudWebLinkText.value,
                        onValueChange = {
                            cloudWebLinkText.value = it
                            cloudWebLinkError.value = false
                        },
                        label = { Text("https://…") },
                        isError = cloudWebLinkError.value
                    )
                    if (cloudWebLinkError.value) {
                        Text("Enter a valid web link", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val saved = if (
                        cloudWebLinkDestination.value == CloudSyncManager.Destination.PRIMARY
                    ) {
                        onSetCloudWebLink(cloudWebLinkText.value)
                    } else {
                        onSetSecondaryCloudWebLink(cloudWebLinkText.value)
                    }
                    if (saved) {
                        showCloudWebLinkDialog.value = false
                    } else cloudWebLinkError.value = true
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showCloudWebLinkDialog.value = false }) { Text("Cancel") }
            }
        )
    }
    val noteCard: @Composable (SavedVoiceNote) -> Unit = { note ->
        val highlight = highlightedNote?.takeIf { it.path == note.audioFile.absolutePath }
        SavedNoteCard(
            note = note,
            displaySettings = readingSettings,
            isPlaying = playingFileName.value == note.audioFile.name,
            isSelected = note.audioFile.absolutePath in selectedNotePaths.value,
            isHighlighted = highlight != null && highlight.area == null,
            pendingChangeArea = highlight?.area,
            onSelectionChange = { selected ->
                selectedNotePaths.value = if (selected) {
                    selectedNotePaths.value + note.audioFile.absolutePath
                } else {
                    selectedNotePaths.value - note.audioFile.absolutePath
                }
            },
            playbackPositionMs = if (playingFileName.value == note.audioFile.name) {
                playingPositionMs.value
            } else 0L,
            playbackDurationMs = if (playingFileName.value == note.audioFile.name) {
                playingDurationMs.value
            } else 0L,
            isPaused = playingFileName.value == note.audioFile.name && playbackPaused.value,
            onPlay = { onPlayNote(note) },
            onStop = onStopNote,
            onSeek = onSeekNote,
            onStopTranscription = { onStopTranscription(note) },
            onRetryTranscription = { onRetryTranscription(note) },
            allowTranscriptEdits = !cloudWriteLocked,
            onTranscriptSaved = onRefreshNotes,
            onCopyTitle = { onCopyTitle(note) },
            onOpenSource = { onOpenSource(note) },
            onSearchSource = { onSearchSource(note) },
            onEditLink = if (!cloudWriteLocked && YouTubeSourceLink.isSupportedSourceApp(note.sourceApp)) ({
                manualLinkTarget.value = note
                manualLinkText.value = note.sourceUrl.orEmpty()
            }) else null,
            onLongPress = {
                if (!cloudWriteLocked) {
                    topicPickerLibrary.value = TopicLibraryRepository.load(context)
                    topicPickerGroupId.value = null
                    topicPickerCreatingFolder.value = false
                    topicPickerNewFolderName.value = ""
                    addToTopicNote.value = note
                }
            }
        )
    }

    addToTopicNote.value?.let { note ->
        val library = topicPickerLibrary.value
        val currentFolder = library.groups.firstOrNull { it.id == topicPickerGroupId.value }
        val visibleFolders = library.childGroupsByName(topicPickerGroupId.value)
        AlertDialog(
            onDismissRequest = { addToTopicNote.value = null },
            title = {
                Text(currentFolder?.let { topicGroupPath(library, it) } ?: "Choose topic folder")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (currentFolder != null) {
                        TactileButton(
                            enabled = !cloudWriteLocked,
                            onClick = {
                                TopicLibraryRepository.addRecording(
                                    context, currentFolder.id, note.audioFile.name, note.title
                                )
                                addToTopicNote.value = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Save in this folder") }
                    }
                    if (topicPickerCreatingFolder.value) {
                        val folderNameAvailable = TopicLibraryRepository.isGroupNameAvailable(
                            library,
                            topicPickerNewFolderName.value,
                            currentFolder?.id
                        )
                        OutlinedTextField(
                            value = topicPickerNewFolderName.value,
                            onValueChange = { topicPickerNewFolderName.value = it },
                            label = { Text(if (currentFolder == null) "New main folder" else "New subfolder") }
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TactileButton(enabled = !cloudWriteLocked && folderNameAvailable, onClick = {
                                if (topicPickerNewFolderName.value.isNotBlank()) {
                                    val created = TopicLibraryRepository.createGroup(
                                        context,
                                        topicPickerNewFolderName.value,
                                        currentFolder?.id
                                    )
                                    topicPickerLibrary.value = TopicLibraryRepository.load(context)
                                    topicPickerGroupId.value = created.id
                                    topicPickerNewFolderName.value = ""
                                    topicPickerCreatingFolder.value = false
                                }
                            }) { Text("Create") }
                            TactileTextButton(onClick = { topicPickerCreatingFolder.value = false }) {
                                Text("Cancel")
                            }
                        }
                        if (topicPickerNewFolderName.value.isNotBlank() && !folderNameAvailable) {
                            Text(
                                "A folder with this name already exists here",
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    } else {
                        TactileTextButton(enabled = !cloudWriteLocked, onClick = { topicPickerCreatingFolder.value = true }) {
                            Text(if (currentFolder == null) "+ New main folder" else "+ New subfolder")
                        }
                    }
                    LazyColumn {
                        items(visibleFolders, key = { it.id }) { group ->
                            TactileTextButton(
                                onClick = { topicPickerGroupId.value = group.id },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("📁 ${group.name}") }
                        }
                    }
                }
            },
            confirmButton = {
                TactileTextButton(onClick = { addToTopicNote.value = null }) { Text("Cancel") }
            },
            dismissButton = {
                if (currentFolder != null) {
                    TactileTextButton(onClick = { topicPickerGroupId.value = currentFolder.parentId }) {
                        Text("← Back")
                    }
                }
            }
        )
    }

    if (showDeleteConfirmation.value) {
        val sound = LocalTapFeedbackOutput.current
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation.value = false },
            title = { Text("Delete selected notes?") },
            text = {
                Text(
                    "Delete ${selectedNotes.size} recording(s) from Notes? Recordings linked in Topics " +
                        "stay there with their transcripts and metadata. Other recordings are permanently deleted."
                )
            },
            confirmButton = {
                TactileTextButton(
                    enabled = !cloudWriteLocked,
                    playTapSound = false,
                    onClick = {
                        val deleted = onDeleteNotes(selectedNotes)
                        selectedNotePaths.value = emptySet()
                        showDeleteConfirmation.value = false
                        if (deleted) sound.playDelete(soundEnabled = readingSettings.tapSound)
                    }
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TactileTextButton(onClick = { showDeleteConfirmation.value = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showLinkGuide.value) {
        AlertDialog(
            onDismissRequest = { showLinkGuide.value = false },
            title = { Text("📝 YouTube link guide") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("• Share a YouTube or YT Music item to Rider Notes before playing it. Rider Notes temporarily keeps that exact link.")
                    Text("• Sharing another item from the same service replaces its previous temporary link.")
                    Text("• Playing another item in that same service without sharing clears its temporary link.")
                    Text("• YouTube and YT Music have separate temporary slots, so both links can be kept at the same time.")
                    Text("• Audible, Play Books and other media do not clear either temporary link.")
                    Text("• Saved links are reused for recordings with the same YouTube/YT Music title and channel; every recording keeps its own timestamp.")
                    Text("• A missing link can be added manually from its title heading in Notes.")
                }
            },
            confirmButton = {
                TextButton(onClick = { showLinkGuide.value = false }) {
                    Text("Got it")
                }
            }
        )
    }

    if (showSharedLinkDetails.value && sharedLinkStatus.value.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { showSharedLinkDetails.value = false },
            title = { Text("Temporary YouTube links") },
            text = { Text(sharedLinkStatus.value) },
            confirmButton = {
                TactileTextButton(onClick = { showSharedLinkDetails.value = false }) {
                    Text("Close")
                }
            }
        )
    }

    manualLinkTarget.value?.let { note ->
        AlertDialog(
            onDismissRequest = {
                manualLinkTarget.value = null
                manualLinkText.value = ""
            },
            title = { Text("🔗 Add link for this title") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(note.title, fontWeight = FontWeight.Bold)
                    note.author?.let { Text("Channel: $it") }
                    Text(
                        "The base link will be applied to all matching recordings. " +
                            "Each recording keeps its own playback timestamp."
                    )
                    OutlinedTextField(
                        value = manualLinkText.value,
                        onValueChange = { manualLinkText.value = it },
                        label = { Text("YouTube or YT Music link") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TactileTextButton(
                    enabled = !cloudWriteLocked,
                    onClick = {
                        if (onSetManualSourceLink(note, manualLinkText.value)) {
                            manualLinkTarget.value = null
                            manualLinkText.value = ""
                        }
                    }
                ) {
                    Text("Save link")
                }
            },
            dismissButton = {
                TactileTextButton(
                    onClick = {
                        manualLinkTarget.value = null
                        manualLinkText.value = ""
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    DeviceStorageDialog()
    RiderOpeningScaffold(entrance) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val actionCount = 1 + (if (otherDeviceStatuses.isNotEmpty()) 1 else 0) +
                    (if (selectedTab.value == 0) 1 else 0)
                val fontScale = LocalDensity.current.fontScale
                val actions: @Composable () -> Unit = {
                    if (otherDeviceStatuses.isNotEmpty()) ReadingAction("Devices", onClick = { showDeviceStatuses = true })
                    ReadingAction("Themes", onClick = { showAppearance = true })
                    if (selectedTab.value == 0) ReadingAction("Demo", onClick = {
                        setupGuideIsDemo.value = true
                        setupGuideStep.intValue = 0
                    })
                }
                if (maxWidth < ((148f + 64f * actionCount) * fontScale).dp) {
                    // Give the brand and enlarged system text room instead of squeezing the title.
                    Column {
                        RiderBrandHeader(entrance.header, Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        RiderBrandHeader(entrance.header, Modifier.weight(1f))
                        actions()
                    }
                }
            }

            handsFreeStatus()
            // Keep the manual recording Stop visible above expandable cloud notices on every tab.
            voiceModeStatus()

            lowBattery?.let { percent ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Text(
                        "Low battery ($percent%). Connect a charger before adding new items or syncing. " +
                            "Recording and new attachments are paused.",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            if (lowDeviceStorage) DeviceStorageWarning(Modifier.padding(top = 8.dp))

            if (cloudSyncStatus.value.destinationName == null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Cloud 1 not linked · local mode",
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ReadingAction("Add cloud", onClick = onChooseCloudFolder)
                }
            }

            if (otherDeviceNotices.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = adaptiveStatusColor(Color(0xFFFFF3D0), Color(0xFF493A1D)),
                        contentColor = adaptiveStatusColor(Color(0xFF795300), Color(0xFFFFE3A2))
                    ),
                    onClick = { showDeviceStatuses = true }
                ) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Other devices: local changes reported", fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.labelMedium)
                            Text(otherDeviceNotices.joinToString(" · ", limit = 2, truncated = "and others") {
                                "${it.displayName}: ${it.statusLabel(deviceStatusClock)}"
                            }, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        PendingSyncIndicator(otherDeviceNotices.filterNot { it.isStale(deviceStatusClock) }
                            .mapTo(mutableSetOf()) { it.episodeId })
                    }
                }
            }

            if (showDeviceStatuses) {
                AlertDialog(
                    onDismissRequest = { showDeviceStatuses = false },
                    title = { Text("Other devices") },
                    text = {
                        Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (otherDeviceStatuses.isEmpty()) Text("No other devices reported yet.")
                            otherDeviceStatuses.forEach { notice ->
                                Text("${notice.displayName}: ${notice.statusLabel(deviceStatusClock)}",
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                            Text("These notices are informational. You can continue editing here.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    confirmButton = { TextButton(onClick = { showDeviceStatuses = false }) { Text("Close") } }
                )
            }

            if (cloudWriteLocked) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Text(
                        "Read-only until the newer Cloud 1 revision is resolved. Reading, navigation and playback remain available.",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.fillMaxWidth().padding(10.dp)
                    )
                }
            }

            val topSyncState = cloudSyncStatus.value.syncState
            val fullClouds = listOf(
                "Cloud 1" to cloudSyncStatus.value.primaryUpload,
                "Cloud 2" to cloudSyncStatus.value.secondaryUpload
            ).filter { (_, status) ->
                status.state == CloudSyncManager.DestinationSyncState.STORAGE_FULL
            }.joinToString(" and ") { (label, _) -> label }
            val showTopSyncAction = topSyncState in setOf(
                CloudSyncManager.SyncState.RECOMMENDED,
                CloudSyncManager.SyncState.OFFLINE_PENDING,
                CloudSyncManager.SyncState.QUEUED,
                CloudSyncManager.SyncState.SYNCING,
                CloudSyncManager.SyncState.FAILED,
                CloudSyncManager.SyncState.COMPLETED
            )
            if (showTopSyncAction) {
                val topSyncEnabled = topSyncState in setOf(
                    CloudSyncManager.SyncState.RECOMMENDED,
                    CloudSyncManager.SyncState.OFFLINE_PENDING,
                    CloudSyncManager.SyncState.FAILED
                )
                val topSyncColor = when (topSyncState) {
                    CloudSyncManager.SyncState.OFFLINE_PENDING -> Color(0xFFFFC107)
                    CloudSyncManager.SyncState.QUEUED,
                    CloudSyncManager.SyncState.SYNCING -> Color(0xFFD81B60)
                    CloudSyncManager.SyncState.COMPLETED -> Color(0xFF2E7D32)
                    else -> Color(0xFFC62828)
                }
                val topSyncLabel = when (topSyncState) {
                    CloudSyncManager.SyncState.RECOMMENDED ->
                        "⚠ Phone changes need upload · tap to upload"
                    CloudSyncManager.SyncState.OFFLINE_PENDING ->
                        "⚠ Phone changes not uploaded · offline · tap to retry"
                    CloudSyncManager.SyncState.QUEUED -> "Upload queued…"
                    CloudSyncManager.SyncState.SYNCING -> "Uploading local changes…"
                    CloudSyncManager.SyncState.FAILED -> if (fullClouds.isNotEmpty()) {
                        "$fullClouds full · free space, then tap to retry"
                    } else "Cloud upload incomplete · tap to retry"
                    CloudSyncManager.SyncState.COMPLETED -> "✓ Upload completed"
                    else -> ""
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onSyncNow,
                        enabled = topSyncEnabled,
                        modifier = Modifier.weight(1f)
                            .uploadMailOrigin(uploadMail, green = topSyncState == CloudSyncManager.SyncState.COMPLETED)
                            .syncNowSparkles(topSyncState.sparkleStyle),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = topSyncColor,
                            contentColor = if (topSyncState == CloudSyncManager.SyncState.OFFLINE_PENDING) {
                                Color(0xFF1F1F1F)
                            } else Color.White,
                            disabledContainerColor = topSyncColor,
                            disabledContentColor = Color.White
                        )
                    ) {
                        Text(topSyncLabel)
                    }
                    OutlinedButton(
                        enabled = topSyncState in setOf(
                            CloudSyncManager.SyncState.RECOMMENDED,
                            CloudSyncManager.SyncState.FAILED
                        ),
                        onClick = { showTopChanges.value = !showTopChanges.value }
                    ) {
                        Text(if (showTopChanges.value) "▴" else "▾")
                    }
                }
                if (topSyncState == CloudSyncManager.SyncState.FAILED && cloudSyncStatus.value.message.isNotBlank()) {
                    Text(
                        cloudSyncStatus.value.message,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (showTopChanges.value && topSyncState in setOf(
                        CloudSyncManager.SyncState.RECOMMENDED,
                        CloudSyncManager.SyncState.FAILED
                    )
                ) {
                    val journalVersion by DeltaChangeJournal.changeVersion.collectAsState()
                    val changes = remember(cloudSyncStatus.value, savedNotes.value, journalVersion) {
                        PendingChangeSummaryBuilder.build(context)
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer)
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("Changes waiting for upload", fontWeight = FontWeight.Bold)
                            PendingChangeDetails(changes.noteRows, changes.topicRows) { target ->
                                if (openChangeTarget(target)) showTopChanges.value = false
                            }
                        }
                    }
                }
            }

            appliedChanges?.let { changes ->
                OutlinedButton(
                    onClick = { showSyncedChanges = !showSyncedChanges },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                ) {
                    Text(if (showSyncedChanges) "Synced changes ▴" else "Synced changes ▾")
                }
                if (showSyncedChanges) {
                    PendingChangeDetails(changes.noteRows, changes.topicRows) { target ->
                        if (openChangeTarget(target)) showSyncedChanges = false
                    }
                }
            }

            mediaPlaybackMessage.value?.let { message ->
                Text(message, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                listOf(1 to "Notes", 3 to "Topics", 0 to "Home", 2 to "Log").forEach { (tab, label) ->
                    ReadingAction(
                        label,
                        onClick = {
                            homeVisit = nextHomeLogoVisit(homeVisit, selectedTab.value, tab)
                            selectedTab.value = tab
                        },
                        modifier = Modifier.weight(1f),
                        selected = selectedTab.value == tab
                    )
                }
            }
            Spacer(Modifier.height(2.dp))

            if (initialNotes.value != InitialNotes.READY && (selectedTab.value == 1 ||
                (selectedTab.value == 3 && !topicRecordingActive.value))) {
                if (initialNotes.value == InitialNotes.LOADING) {
                    Text("Loading saved notes…", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text("Saved notes could not be loaded.")
                    ReadingAction("Retry", onClick = onRefreshNotes)
                }
            } else when (selectedTab.value) {
                0 -> {
                    // Own the animation at tab level so recycling the first row cannot replay it.
                    val logoProgress = rememberHomeLogoProgress(entrance.logo, homeVisit)
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        item {
                            RiderArrivalLogo(
                                progress = logoProgress,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(170.dp)
                            )
                        }
                        item {
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(horizontal = 14.dp)) {
                                    ToggleChoice("Tap sound", readingSettings.tapSound) { enabled ->
                                        readingPreferences.update { it.copy(tapSound = enabled) }
                                    }
                                    ToggleChoice("Tap vibration", readingSettings.tapVibration) { enabled ->
                                        readingPreferences.update { it.copy(tapVibration = enabled) }
                                    }
                                    ToggleChoice("Startup music", readingSettings.startupMusic) { enabled ->
                                        readingPreferences.update { it.copy(startupMusic = enabled) }
                                    }
                                    Text("Play the Kadanakutuhalam theme with the opening animation. Skipped during other audio or recording.",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        item { voiceModeSettings() }
                        // Always offer the tile, including on upgrades and before opting in to audio capture.
                        item {
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Quick Settings · Missed wake (FN)", fontWeight = FontWeight.Bold)
                                    Text("Tap Rider FN right after a missed wake to save up to five seconds of recent audio. Listening continues without starting a note.")
                                    Button(onClick = onAddFnTile) { Text("Add Rider FN tile") }
                                    if (fnTileSetupStatus.value.isNotBlank()) {
                                        Text(fnTileSetupStatus.value, color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.SemiBold)
                                    }
                                    Text("Before listening, open Show wake log and enable Log hands-free wake events and Save missed wakes (FN). Adding the tile alone leaves logging unchanged.",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        item {
                            Card {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("Quick Settings recording", fontWeight = FontWeight.Bold)
                                    Text(
                                        "Use Rider Record on any Android phone when Beauty-R1 is not " +
                                            "connected. Tap once to start, tap again to stop, or tap " +
                                            "during the final warning beeps to extend by 40 seconds. " +
                                            "A small blinking red dot confirms that recording is active."
                                    )
                                    Button(onClick = onAddQuickTile) {
                                        Text("Add Rider Record tile")
                                    }
                                    Text(
                                        quickTileSetupStatus.value,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        "The tile works while another app is visible and from the lock " +
                                            "screen after waking it. It does not listen continuously.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                        item {
                            Card {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("How Rider Notes works", fontWeight = FontWeight.Bold)
                                    Text("1. Pair your Bluetooth remote and headset in Android settings.")
                                    Text("2. Enable the Rider Notes accessibility detector and microphone.")
                                    Text("3. Single press: play/pause; double: voice note.")
                                    Text("4. Triple press: rewind 10 seconds; four presses: forward 10 seconds.")
                                    Text("5. During the final recording warning, single stops and double extends by 40 seconds.")
                                    Text("6. Notes and offline Scrib transcripts appear under the Notes tab.")
                                    Text("7. For an exact YouTube or YT Music link, share the item to Rider Notes before playing it. Temporary-link status is shown in Notes.")
                                    TextButton(onClick = { showLinkGuide.value = true }) {
                                        Text("📝 Link guide: cleared vs replaced")
                                    }
                                }
                            }
                        }
                        item {
                            Card {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("Remote setup", fontWeight = FontWeight.Bold)
                                    Text("After pairing, tap Train and press the chosen button four times within 15 seconds.")
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Button(onClick = onStartRemoteSetup) {
                                            Text("Train button")
                                        }
                                        OutlinedButton(onClick = onResetRemote) {
                                            Text("Reset to Beauty-R1")
                                        }
                                    }
                                    if (remoteSetupStatus.value.isNotBlank()) {
                                        Text(remoteSetupStatus.value, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                        item {
                            StatusCard(
                                enabled = detectorEnabled.value,
                                onOpenSettings = onOpenAccessibilitySettings
                            )
                        }
                        item {
                            MicrophoneCard(
                                enabled = microphoneEnabled.value,
                                onRequestPermission = onRequestMicrophone
                            )
                        }
                        item {
                            TranscriptionLanguageCard(
                                selectedMode = transcriptionLanguage.value,
                                onSelectMode = onSelectTranscriptionLanguage
                            )
                        }
                        item {
                            Card {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        "Free offline transcription with Scrib",
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text("1. Install the regular Scrib app from F-Droid.")
                                    Text("2. Open Scrib and download/select a multilingual model.")
                                    Text("3. Return here and tap Enable Scrib.")
                                    Text("4. New recordings are transcribed automatically offline.")
                                    Text(
                                        scribStatus.value,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    if (!scribStatus.value.startsWith("Scrib enabled")) {
                                        Button(onClick = onEnableScrib) {
                                            Text("Enable Scrib transcription")
                                        }
                                    }
                                    val queue = transcriptionQueueSummary.value
                                    Text("Transcription backlog", fontWeight = FontWeight.SemiBold)
                                    Text("Failed: ${queue.failed} · Pending from PC: ${queue.pendingPc}")
                                    Text("Other pending: ${queue.otherPending} · Queued: ${queue.queued} · Transcribing: ${queue.transcribing}",
                                        style = MaterialTheme.typography.bodySmall)
                                    if (queue.missingLocal > 0) {
                                        Text("Waiting for audio download: ${queue.missingLocal}",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (queue.setupRequired > 0 || queue.noSpeech > 0) {
                                        Text("Scrib setup needed: ${queue.setupRequired} · No speech detected: ${queue.noSpeech}",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    ToggleChoice("Automatically retry failed transcriptions", autoTranscriptionRetry.value,
                                        onAutoTranscriptionRetryChange)
                                    Text("Collects failed or timed-out jobs and pending recordings into one queue. Checks when this app opens and after sync; retries wait 1, 5 and 30 minutes while the app stays open. Jobs you stopped remain stopped.",
                                        style = MaterialTheme.typography.bodySmall)
                                    Text("Pending counts include queued and transcribing recordings. Audio kept only in the cloud is downloaded when needed. After fixing Scrib setup or a no-speech result, use Process now.",
                                        style = MaterialTheme.typography.bodySmall)
                                    TactileOutlinedButton(onClick = onProcessTranscriptionBacklog,
                                        enabled = !cloudWriteLocked && !transcriptionBacklogBusy.value) {
                                        Text(if (transcriptionBacklogBusy.value) "Collecting transcriptions…" else "Process failed and pending now")
                                    }
                                    if (transcriptionBacklogMessage.value.isNotBlank()) {
                                        Text(transcriptionBacklogMessage.value, style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                        item {
                            Card {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text("Beauty-R1 controls", fontWeight = FontWeight.Bold)
                                    Text("Single press · Play or pause")
                                    Text("Double press · Record voice note")
                                    Text("Triple press · Rewind")
                                    Text("Four presses · Forward")
                                }
                            }
                        }
                        item {
                            Card {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Text("Gesture action settings", fontWeight = FontWeight.Bold)
                                    Text("Tap an action to cycle through the available choices.")
                                    RemotePressPatternDetector.Gesture.values().forEach { gesture ->
                                        val action = gestureActions.value[gesture]
                                            ?: GestureActionConfig.defaultFor(gesture)
                                        OutlinedButton(
                                            onClick = {
                                                val choices = GestureActionConfig.Action.values()
                                                val next = choices[(action.ordinal + 1) % choices.size]
                                                onSetGestureAction(gesture, next)
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("${gestureLabel(gesture)}: ${action.label}")
                                        }
                                    }
                                    TextButton(onClick = onResetGestureActions) {
                                        Text("Reset gesture actions")
                                    }
                                    Text("Acknowledgement: 1–4 short beeps match the detected press count.")
                                }
                            }
                        }
                        item {
                            Card {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        "Google Drive backup",
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        "In Notes, select recordings and tap Export. " +
                                            "Choose Google Drive in Android's save screen."
                                    )
                                    Text(
                                        "On a new phone signed into the same Google account, " +
                                            "tap Import backup and choose the saved ZIP."
                                    )
                                }
                            }
                        }
                        item {
                            Card {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Text("Cloud backup and manual upload", fontWeight = FontWeight.Bold)
                                    Text(
                                        cloudSyncStatus.value.destinationName?.let {
                                            "Cloud 1 (primary): $it"
                                        } ?: "Cloud 1 (primary): not selected"
                                    )
                                    CloudDestinationStatus(
                                        label = "Cloud 1",
                                        status = cloudSyncStatus.value.primaryUpload
                                    )
                                    val revisionFormatter = SimpleDateFormat(
                                        "dd MMM yyyy, h:mm a",
                                        Locale.getDefault()
                                    )
                                    cloudSyncStatus.value.localRevision?.let { revision ->
                                        Text(
                                            "Phone copy: ${revision.deviceName} · " +
                                                revisionFormatter.format(Date(revision.modifiedAtEpochMs)),
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    cloudSyncStatus.value.cloudRevision?.let { revision ->
                                        Text(
                                            "Cloud copy: ${revision.deviceName} · " +
                                                revisionFormatter.format(Date(revision.modifiedAtEpochMs)),
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    cloudSyncStatus.value.destinationWebUrl?.let { webUrl ->
                                        TextButton(onClick = onOpenCloudFolder) {
                                            Text(
                                                "📁 $webUrl",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                        OutlinedButton(onClick = onCopyCloudFolder) {
                                            Text("Copy folder link")
                                        }
                                    } ?: cloudSyncStatus.value.destinationName?.let {
                                        Text(
                                            "Android folder access is saved securely. " +
                                                "Add the browser link below for opening and copying."
                                        )
                                    }
                                    if (cloudSyncStatus.value.destinationName != null) {
                                        OutlinedButton(onClick = {
                                            cloudWebLinkText.value =
                                                cloudSyncStatus.value.destinationWebUrl.orEmpty()
                                            cloudWebLinkDestination.value =
                                                CloudSyncManager.Destination.PRIMARY
                                            cloudWebLinkError.value = false
                                            showCloudWebLinkDialog.value = true
                                        }) {
                                            Text(
                                                if (cloudSyncStatus.value.destinationWebUrl == null) {
                                                    "Add cloud folder web link"
                                                } else {
                                                    "Edit cloud folder web link"
                                                }
                                            )
                                        }
                                    }
                                    Text(
                                        "Choose a folder from Google Drive, OneDrive, or another " +
                                            "provider shown by Android. The choice remains after restart."
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = onChooseCloudFolder) {
                                            Text(if (cloudSyncStatus.value.destinationName == null) "Choose folder" else "Replace folder")
                                        }
                                        if (cloudSyncStatus.value.destinationName != null) {
                                            OutlinedButton(onClick = onRemoveCloudFolder) {
                                                Text("Remove")
                                            }
                                        }
                                    }
                                    if (cloudSyncStatus.value.secondaryDestinationName == null) {
                                        Text(
                                            "If OneDrive is absent from Android's folder menu, its app is " +
                                                "not exposing a writable folder to Rider Notes. Cloud 1 can " +
                                                "still upload from this phone and the PC app can mirror it to " +
                                                "OneDrive. Direct phone-to-OneDrive sync requires Microsoft " +
                                                "account/API integration.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = adaptiveStatusColor(Color(0xFF8A6D00), Color(0xFFFFD466))
                                        )
                                    }
                                    Text(
                                        cloudSyncStatus.value.secondaryDestinationName?.let {
                                            "Cloud 2 (secondary mirror): $it"
                                        } ?: "Cloud 2 (secondary mirror): not selected",
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    CloudDestinationStatus(
                                        label = "Cloud 2",
                                        status = cloudSyncStatus.value.secondaryUpload
                                    )
                                    cloudSyncStatus.value.secondaryDestinationWebUrl?.let { webUrl ->
                                        TextButton(onClick = onOpenSecondaryCloudFolder) {
                                            Text("📁 $webUrl", style = MaterialTheme.typography.bodySmall)
                                        }
                                        OutlinedButton(onClick = onCopySecondaryCloudFolder) {
                                            Text("Copy Cloud 2 link")
                                        }
                                    }
                                    if (cloudSyncStatus.value.secondaryDestinationName != null) {
                                        OutlinedButton(onClick = {
                                            cloudWebLinkText.value =
                                                cloudSyncStatus.value.secondaryDestinationWebUrl.orEmpty()
                                            cloudWebLinkDestination.value =
                                                CloudSyncManager.Destination.SECONDARY
                                            cloudWebLinkError.value = false
                                            showCloudWebLinkDialog.value = true
                                        }) {
                                            Text(
                                                if (cloudSyncStatus.value.secondaryDestinationWebUrl == null) {
                                                    "Add Cloud 2 web link"
                                                } else {
                                                    "Edit Cloud 2 web link"
                                                }
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = onChooseSecondaryCloudFolder) {
                                            Text(
                                                if (cloudSyncStatus.value.secondaryDestinationName == null) {
                                                    "Choose Cloud 2"
                                                } else {
                                                    "Replace Cloud 2"
                                                }
                                            )
                                        }
                                        if (cloudSyncStatus.value.secondaryDestinationName != null) {
                                            OutlinedButton(onClick = onRemoveSecondaryCloudFolder) {
                                                Text("Remove Cloud 2")
                                            }
                                        }
                                    }
                                    Text(
                                        "Uploads are mirrored to both folders. Automatic update checks and " +
                                            "ordinary cloud reading always use Cloud 1.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    CloudSyncManager.Mode.values().forEach { mode ->
                                        val selected = cloudSyncStatus.value.mode == mode
                                        if (selected) {
                                            Button(
                                                onClick = { onSetCloudSyncMode(mode) },
                                                modifier = Modifier.fillMaxWidth()
                                            ) { Text(mode.label) }
                                        } else {
                                            OutlinedButton(
                                                onClick = { onSetCloudSyncMode(mode) },
                                                modifier = Modifier.fillMaxWidth()
                                            ) { Text(mode.label) }
                                        }
                                    }
                                    val syncState = cloudSyncStatus.value.syncState
                                    val destinationUploadPending = listOf(
                                        cloudSyncStatus.value.primaryUpload,
                                        cloudSyncStatus.value.secondaryUpload
                                    ).any {
                                        it.state == CloudSyncManager.DestinationSyncState.PENDING
                                    }
                                    val syncEnabled = syncState in setOf(
                                        CloudSyncManager.SyncState.RECOMMENDED,
                                        CloudSyncManager.SyncState.OFFLINE_PENDING,
                                        CloudSyncManager.SyncState.FAILED
                                    )
                                    val syncContainerColor = when (syncState) {
                                        CloudSyncManager.SyncState.RECOMMENDED,
                                        CloudSyncManager.SyncState.QUEUED,
                                        CloudSyncManager.SyncState.SYNCING -> Color(0xFFD81B60)
                                        CloudSyncManager.SyncState.OFFLINE_PENDING -> Color(0xFFFFC107)
                                        CloudSyncManager.SyncState.FAILED -> Color(0xFFC62828)
                                        CloudSyncManager.SyncState.COMPLETED -> Color(0xFF2E7D32)
                                        else -> Color(0xFF9E9E9E)
                                    }
                                    val syncLabel = when (syncState) {
                                        CloudSyncManager.SyncState.UP_TO_DATE -> "Local changes uploaded — up to date"
                                        CloudSyncManager.SyncState.RECOMMENDED ->
                                            if (destinationUploadPending &&
                                                !cloudSyncStatus.value.syncRecommended
                                            ) {
                                                "Verify pending cloud upload"
                                            } else {
                                                "Upload local changes — recommended"
                                            }
                                        CloudSyncManager.SyncState.OFFLINE_PENDING -> "Upload local changes — offline"
                                        CloudSyncManager.SyncState.QUEUED -> "Upload queued…"
                                        CloudSyncManager.SyncState.SYNCING -> "Uploading local changes…"
                                        CloudSyncManager.SyncState.FAILED -> "Retry incomplete cloud upload"
                                        CloudSyncManager.SyncState.COMPLETED -> "Upload completed"
                                        CloudSyncManager.SyncState.CLOUD_UPDATE_AVAILABLE -> "Cloud update available"
                                        CloudSyncManager.SyncState.DISABLED -> "Upload local changes"
                                    }
                                    Button(
                                        onClick = onSyncNow,
                                        enabled = syncEnabled,
                                        modifier = Modifier.fillMaxWidth().uploadMailOrigin(
                                            uploadMail, green = syncState == CloudSyncManager.SyncState.COMPLETED,
                                            secondary = true
                                        ).syncNowSparkles(syncState.sparkleStyle),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = syncContainerColor,
                                            contentColor = if (syncState == CloudSyncManager.SyncState.OFFLINE_PENDING) {
                                                Color(0xFF1F1F1F)
                                            } else Color.White,
                                            disabledContainerColor = syncContainerColor,
                                            disabledContentColor = Color.White
                                        )
                                    ) {
                                        Text(syncLabel)
                                    }
                                    OutlinedButton(
                                        onClick = onCheckCloud,
                                        enabled = cloudSyncStatus.value.destinationName != null,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            if (syncState == CloudSyncManager.SyncState.CLOUD_UPDATE_AVAILABLE) {
                                                "Review cloud update"
                                            } else {
                                                "Check cloud for updates"
                                            }
                                        )
                                    }
                                    Text(
                                        "Checks whether Rider Notes PC or another phone uploaded a newer " +
                                            "version. If found, you can merge it, use the cloud copy, or keep " +
                                            "this phone as the base.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    OutlinedButton(onClick = { showLastApplied = true }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Last applied cloud update")
                                    }
                                    OutlinedButton(onClick = { showMediaStorage = true }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Media storage")
                                    }
                                    OutlinedButton(
                                        onClick = onCreateFreshBackup,
                                        enabled = !backupStatus.value.startsWith("Creating fresh full backup") &&
                                            syncState != CloudSyncManager.SyncState.QUEUED && syncState != CloudSyncManager.SyncState.SYNCING,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            if (backupStatus.value.startsWith("Creating fresh full backup")) {
                                                "Creating fresh full backup…"
                                            } else {
                                                "Create fresh full backup"
                                            }
                                        )
                                    }
                                    Text(
                                        "Creates RiderNotes_Full_Backup.zip with every note, transcript, " +
                                            "recording, Topic folder, and attachment. When it is ready, " +
                                            "press Upload local changes to send it as the recovery checkpoint. " +
                                            "Ordinary later syncs send only delta changes; Rider Notes PC " +
                                            "automatically combines the checkpoint and delta folder.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    OutlinedButton(
                                        onClick = onReplaceLocalFromCloud,
                                        enabled = cloudSyncStatus.value.destinationName != null ||
                                            cloudSyncStatus.value.secondaryDestinationName != null,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Replace entire local copy from cloud…")
                                    }
                                    Text(
                                        "You will choose Cloud 1 or Cloud 2 and confirm Yes/No before any " +
                                            "local replacement. A safety backup is created first.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    if (cloudSyncStatus.value.message.isNotBlank()) {
                                        val statusColor = when (syncState) {
                                            CloudSyncManager.SyncState.FAILED -> Color(0xFFC62828)
                                            CloudSyncManager.SyncState.COMPLETED -> Color(0xFF2E7D32)
                                            CloudSyncManager.SyncState.OFFLINE_PENDING -> adaptiveStatusColor(Color(0xFF8A6D00), Color(0xFFFFD466))
                                            CloudSyncManager.SyncState.RECOMMENDED,
                                            CloudSyncManager.SyncState.QUEUED,
                                            CloudSyncManager.SyncState.SYNCING -> Color(0xFFD81B60)
                                            else -> MaterialTheme.colorScheme.primary
                                        }
                                        Text(
                                            cloudSyncStatus.value.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = statusColor
                                        )
                                    }
                                    cloudSyncStatus.value.lastUploadTiming?.takeIf { it.isNotBlank() }?.let { timing ->
                                        var showUploadTiming by rememberSaveable(timing) { mutableStateOf(false) }
                                        TactileTextButton(
                                            onClick = { showUploadTiming = !showUploadTiming },
                                            playTapSound = false
                                        ) {
                                            Text(if (showUploadTiming) "Hide last upload timings" else "Show last upload timings")
                                        }
                                        if (showUploadTiming) {
                                            Text(timing, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
                                        }
                                    }
                                    Text(
                                        "New and locally changed recordings, metadata, transcripts, and " +
                                            "Topics remain pending on this phone until you press Upload local " +
                                            "changes. Background checks only look for newer cloud versions."
                                    )
                                }
                            }
                        }
                        item {
                            Text(
                                text = "Created by Praveen Kumar V",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                1 -> {
                    val notesSearchActive = notesSearchQuery.value.isNotBlank()
                    val sortedNotes = remember(savedNotes.value, notesSearchQuery.value, readingSettings.noteOrder) {
                        val filteredNotes = if (!notesSearchActive) savedNotes.value else savedNotes.value.filter {
                            savedNoteSearchMatches(it, notesSearchQuery.value)
                        }
                        when (readingSettings.noteOrder) {
                            NoteOrder.NEWEST -> filteredNotes.sortedByDescending { it.recordedAtEpochMs }
                            NoteOrder.OLDEST -> filteredNotes.sortedBy { it.recordedAtEpochMs }
                            NoteOrder.TITLE -> filteredNotes.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
                        }
                    }
                    val notesBySource = remember(sortedNotes, readingSettings.notesGrouped) {
                        if (readingSettings.notesGrouped) {
                            NoteGrouping.byLabel(sortedNotes) { NoteGrouping.sourceLabel(it.sourceApp) }
                        } else emptyMap()
                    }
                    val titlesBySource = remember(notesBySource, readingSettings.noteOrder) {
                        notesBySource.filterKeys(NoteGrouping::hasTitleGroups).mapValues { (source, notes) ->
                            val titles = NoteGrouping.byLabel(notes) { NoteGrouping.titleKey(source, it.title, it.author) }
                            when (readingSettings.noteOrder) {
                                NoteOrder.TITLE -> titles.entries.toList()
                                NoteOrder.NEWEST, NoteOrder.OLDEST -> NoteGrouping.byLatestRecording(
                                    titles,
                                    newestFirst = readingSettings.noteOrder == NoteOrder.NEWEST,
                                    recordedAt = SavedVoiceNote::recordedAtEpochMs
                                )
                            }
                        }
                    }

                    LaunchedEffect(
                        requestedNote,
                        selectedTab.value,
                        notesBySource,
                        titlesBySource,
                        expandedSources.value,
                        expandedTitles.value,
                        readingSettings.notesGrouped,
                        sortedNotes
                    ) {
                        val navigation = requestedNote ?: return@LaunchedEffect
                        val requestedPath = navigation.path
                        var targetIndex: Int? = null
                        if (!readingSettings.notesGrouped) {
                            targetIndex = sortedNotes.indexOfFirst { it.audioFile.absolutePath == requestedPath }
                                .takeIf { it >= 0 }
                        }
                        var index = 0
                        if (readingSettings.notesGrouped) notesBySource.forEach { (source, sourceNotes) ->
                            index += 1 // source heading
                            if (notesSearchActive || NoteGrouping.isExpanded(expandedSources.value, source)) {
                                val notesByTitle = titlesBySource[source]
                                if (notesByTitle != null) {
                                    notesByTitle.forEach { (groupKey, titleNotes) ->
                                        index += 1 // title heading
                                        val titleKey = "$source::$groupKey"
                                        if (notesSearchActive || NoteGrouping.isExpanded(expandedTitles.value, titleKey)) {
                                            titleNotes.forEach { note ->
                                                if (note.audioFile.absolutePath == requestedPath) {
                                                    targetIndex = index
                                                }
                                                index += 1
                                            }
                                        }
                                    }
                                } else {
                                    sourceNotes.forEach { note ->
                                        if (note.audioFile.absolutePath == requestedPath) {
                                            targetIndex = index
                                        }
                                        index += 1
                                    }
                                }
                            }
                        }
                        targetIndex?.let {
                            if (navigation.area == null) {
                                delay(80)
                                notesListState.animateScrollToItem(it)
                            } else {
                                notesListState.scrollToItem(it)
                            }
                            highlightedNote = navigation
                            requestedNote = null
                        }
                    }

                    LaunchedEffect(highlightedNote) {
                        val highlight = highlightedNote ?: return@LaunchedEffect
                        delay(if (highlight.area == null) 3_000L else 1_000L)
                        if (highlightedNote == highlight) highlightedNote = null
                    }

                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            .background(noteHeadingBackground).padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            if (selectedNotes.isNotEmpty()) "${selectedNotes.size} selected" else "${sortedNotes.size} notes",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )
                        ReadingAction(if (showNoteSearch) "Hide search" else "Search", onClick = {
                            showNoteSearch = !showNoteSearch
                            if (!showNoteSearch) notesSearchQuery.value = ""
                        }, contentColor = noteHeadingActionColor)
                        ReadingAction("View", onClick = { showNotesDisplay = true }, contentColor = noteHeadingActionColor)
                        Box {
                            ReadingAction("More ⋮", onClick = { showNotesMenu = true }, contentColor = noteHeadingActionColor)
                            DropdownMenu(expanded = showNotesMenu, onDismissRequest = { showNotesMenu = false }) {
                                TactileDropdownMenuItem(text = { Text("Refresh notes") }, onClick = {
                                    showNotesMenu = false; selectedNotePaths.value = emptySet(); onRefreshNotes()
                                })
                                TactileDropdownMenuItem(text = { Text("Import backup") }, enabled = !cloudWriteLocked,
                                    onClick = { showNotesMenu = false; onImportBackup() })
                                TactileDropdownMenuItem(text = { Text("Export selected (${selectedNotes.size})") },
                                    enabled = !cloudWriteLocked && selectedNotes.isNotEmpty(),
                                    onClick = { showNotesMenu = false; onExportNotes(selectedNotes) })
                                TactileDropdownMenuItem(text = { Text("Delete selected (${selectedNotes.size})") },
                                    enabled = !cloudWriteLocked && selectedNotes.isNotEmpty(),
                                    onClick = { showNotesMenu = false; showDeleteConfirmation.value = true })
                                TactileDropdownMenuItem(text = { Text("Select all visible notes") }, onClick = {
                                    selectedNotePaths.value = selectedNotePaths.value + sortedNotes.map { it.audioFile.absolutePath }
                                    showNotesMenu = false
                                })
                                TactileDropdownMenuItem(text = { Text("Clear selection") }, enabled = selectedNotes.isNotEmpty(),
                                    onClick = { selectedNotePaths.value = emptySet(); showNotesMenu = false })
                                if (sharedLinkStatus.value.isNotBlank()) {
                                    TactileDropdownMenuItem(text = { Text("Temporary media link") }, onClick = {
                                        showSharedLinkDetails.value = true; showNotesMenu = false
                                    })
                                }
                                TactileDropdownMenuItem(text = { Text("Display settings") },
                                    onClick = { showNotesDisplay = true; showNotesMenu = false })
                            }
                        }
                    }
                    if (showNoteSearch || notesSearchActive) {
                        OutlinedTextField(
                            value = notesSearchQuery.value, onValueChange = { notesSearchQuery.value = it },
                            label = { Text("Search notes (* wildcard)") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (backupStatus.value.isNotBlank()) {
                        val feedback = rememberTactileFeedback()
                        Text(backupStatus.value, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                                .clickable(
                                    interactionSource = feedback.interactionSource,
                                    indication = LocalIndication.current,
                                    onClick = { feedback.activate { showFullBackupStatus = true } }
                                )
                                .then(feedback.motion(RoundedCornerShape(6.dp), pressedScale = .985f)))
                    }
                    if (sharedLinkStatus.value.isNotBlank()) {
                        val feedback = rememberTactileFeedback()
                        Text("Temporary media link available · tap to view", fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth()
                                .clickable(
                                    interactionSource = feedback.interactionSource,
                                    indication = LocalIndication.current,
                                    onClick = { feedback.activate { showSharedLinkDetails.value = true } }
                                )
                                .then(feedback.motion(RoundedCornerShape(6.dp), pressedScale = .985f))
                                .padding(3.dp))
                    }

                    if (savedNotes.value.isEmpty()) {
                        Card {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text("No saved notes yet", fontWeight = FontWeight.Bold)
                                Text("Double-press Beauty-R1 to record your first note.")
                            }
                        }
                    } else {
                        LazyColumn(
                            state = notesListState,
                            verticalArrangement = Arrangement.spacedBy(readingSettings.notesMode.gap.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            if (!readingSettings.notesGrouped) {
                                items(sortedNotes, key = { it.audioFile.absolutePath }) { note -> noteCard(note) }
                            } else notesBySource.forEach { (source, sourceNotes) ->
                                val sourceExpanded = notesSearchActive || NoteGrouping.isExpanded(expandedSources.value, source)
                                item(key = "heading-$source") {
                                    val paths = sourceNotes.mapTo(mutableSetOf()) { it.audioFile.absolutePath }
                                    val allSelected = paths.all { it in selectedNotePaths.value }
                                    NoteGroupHeader(
                                        label = "$source (${sourceNotes.size})", expanded = sourceExpanded,
                                        selected = allSelected, zoom = readingSettings.notesZoom.factor,
                                        onExpand = {
                                            expandedSources.value = NoteGrouping.setExpanded(
                                                expandedSources.value, source, !sourceExpanded
                                            )
                                        },
                                        onSelect = {
                                            selectedNotePaths.value = if (allSelected) selectedNotePaths.value - paths
                                            else selectedNotePaths.value + paths
                                        }
                                    )
                                }

                                if (sourceExpanded) {
                                    val notesByTitle = titlesBySource[source]
                                    if (notesByTitle != null) {
                                        notesByTitle.forEach { (groupKey, titleNotes) ->
                                            val title = NoteGrouping.titleLabel(source, groupKey)
                                            val titleKey = "$source::$groupKey"
                                            val titleExpanded = notesSearchActive || NoteGrouping.isExpanded(expandedTitles.value, titleKey)
                                            item(key = "title-$titleKey") {
                                                val paths = titleNotes.mapTo(mutableSetOf()) { it.audioFile.absolutePath }
                                                val allSelected = paths.all { it in selectedNotePaths.value }
                                                val linkAction: (() -> Unit)? = if (!cloudWriteLocked &&
                                                    NoteGrouping.isYouTube(source)) ({
                                                    manualLinkTarget.value = titleNotes.first()
                                                    manualLinkText.value = titleNotes.asSequence().mapNotNull { it.sourceUrl }.firstOrNull().orEmpty()
                                                }) else null
                                                NoteGroupHeader(
                                                    label = "$title (${titleNotes.size})",
                                                    expanded = titleExpanded, selected = allSelected,
                                                    zoom = readingSettings.notesZoom.factor,
                                                    indent = true, onLink = linkAction,
                                                    onExpand = {
                                                        expandedTitles.value = NoteGrouping.setExpanded(
                                                            expandedTitles.value, titleKey, !titleExpanded
                                                        )
                                                    },
                                                    onSelect = {
                                                        selectedNotePaths.value = if (allSelected) selectedNotePaths.value - paths
                                                        else selectedNotePaths.value + paths
                                                    }
                                                )
                                            }
                                            if (titleExpanded) {
                                                items(
                                                    items = titleNotes,
                                                    key = { it.audioFile.absolutePath }
                                                ) { note -> noteCard(note) }
                                            }
                                        }
                                    } else {
                                        items(
                                            items = sourceNotes,
                                            key = { it.audioFile.absolutePath }
                                        ) { note -> noteCard(note) }
                                    }
                                }
                            }
                        }
                    }
                }

                3 -> ReadingTextScale(readingSettings.topicsZoom.factor) {
                    TopicLibraryScreen(
                        savedNotes = topicNotes.value,
                        onPlayRecording = onPlayNote,
                        onStartRecording = onStartTopicRecording,
                        onStopRecording = onStopTopicRecording,
                        isRecording = topicRecordingActive.value,
                        recordingStartedAtElapsedMs = topicRecordingStartedAtElapsedMs.value,
                        playingFileName = playingFileName.value,
                        playbackPositionMs = playingPositionMs.value,
                        playbackDurationMs = playingDurationMs.value,
                        playbackPaused = playbackPaused.value,
                        onSeekRecording = onSeekNote,
                        onStopPlayback = onStopNote,
                        onRefreshNotes = onRefreshNotes,
                        onGoToOriginalNote = { note -> showNote(note) },
                        onOpenSource = onOpenSource,
                        onSearchSource = onSearchSource,
                        requestedPointId = requestedTopicPointId,
                        onPointRequestHandled = { id ->
                            if (requestedTopicPointId == id) requestedTopicPointId = null
                        },
                        readOnly = cloudSyncStatus.value.pendingRemote != null ||
                            cloudSyncStatus.value.syncState == CloudSyncManager.SyncState.CLOUD_UPDATE_AVAILABLE
                    )
                }

                else -> {
                    Text(
                        text = "Captured signals (${events.value.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(onClick = onClear) { Text("Clear") }
                        OutlinedButton(onClick = onCopy) { Text("Copy results") }
                    }
                    Spacer(Modifier.height(8.dp))

                    if (events.value.isEmpty()) {
                        EmptyInstructions()
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(
                                items = events.value,
                                key = { event ->
                                    "${event.eventTimeMillis}-${event.action}-${event.keyCode}-${event.scanCode}"
                                }
                            ) { event ->
                                EventCard(event)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun creatorLabel(source: String): String = when {
    NoteGrouping.isYouTube(source) -> "Channel"
    NoteGrouping.sameLabel(source, "Coursera") -> "University"
    NoteGrouping.sameLabel(source, "Udemy") || NoteGrouping.sameLabel(source, "Udemy Business") -> "Instructor"
    else -> "Author"
}

private fun compactSharedLinkStatus(status: String): String =
    status.lineSequence().joinToString("\n") { line ->
        if (line.startsWith("Link: ")) {
            val url = line.removePrefix("Link: ")
            "Link: " + if (url.length > 30) url.take(27) + "…" else url
        } else {
            line
        }
    }

private fun topicGroupPath(library: TopicLibrary, group: TopicGroup): String {
    val names = mutableListOf(group.name)
    var parentId = group.parentId
    while (parentId != null) {
        val parent = library.groups.firstOrNull { it.id == parentId } ?: break
        names.add(0, parent.name)
        parentId = parent.parentId
    }
    return names.joinToString(" › ")
}

private val noteHeadingBackground = Color.Black.copy(alpha = .68f)
private val noteTitleBackground = Color(0xFF203954).copy(alpha = .88f)
private val noteHeadingActionColor = Color(0xFFC9E5FF)

@Composable
private fun NoteGroupHeader(
    label: String, expanded: Boolean, selected: Boolean, zoom: Float,
    onExpand: () -> Unit, onSelect: () -> Unit, indent: Boolean = false,
    onLink: (() -> Unit)? = null
) {
    var menu by remember { mutableStateOf(false) }
    val feedback = rememberTactileFeedback()
    val shape = RoundedCornerShape(8.dp)
    Row(Modifier.fillMaxWidth().padding(start = if (indent) 10.dp else 0.dp)
        .clip(shape)
        .background(if (indent) noteTitleBackground else noteHeadingBackground),
        verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = (if (expanded) "▾  " else "▸  ") + label,
            modifier = Modifier.weight(1f)
                .clickable(
                    interactionSource = feedback.interactionSource,
                    indication = LocalIndication.current,
                    onClick = { feedback.activate(onExpand) }
                )
                .then(feedback.motion(shape, pressedScale = .985f))
                .padding(vertical = 12.dp, horizontal = 5.dp),
            color = if (!indent && expanded) noteHeadingActionColor else Color.White,
            fontWeight = FontWeight.SemiBold,
            fontSize = (if (indent) 13f * zoom else 15f * zoom).sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        Box {
            ReadingAction(if (selected) "✓ ⋮" else "⋮", onClick = { menu = true },
                description = "Note group options", contentColor = noteHeadingActionColor)
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                TactileDropdownMenuItem(text = { Text(if (selected) "Clear group selection" else "Select all in group") },
                    onClick = { menu = false; onSelect() })
                onLink?.let { action ->
                    TactileDropdownMenuItem(text = { Text("Add or edit source link") },
                        onClick = { menu = false; action() })
                }
            }
        }
    }
}

private data class NoteNavigation(val path: String, val area: NoteArea?)

@Composable
private fun PendingChangeDetails(
    notes: List<PendingChangeRow>,
    topics: List<PendingChangeRow>,
    onNavigate: (PendingChangeTarget) -> Unit
) {
    DialogScrollColumn(
        label = "Cloud change details scrollbar",
        modifier = Modifier.heightIn(max = 300.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (notes.isEmpty() && topics.isEmpty()) Text("No Notes or Topics changes found.")
        listOf("Notes" to notes, "Topics" to topics).forEach { (heading, changes) ->
            if (changes.isNotEmpty()) {
                Text(heading, fontWeight = FontWeight.SemiBold)
                changes.forEach { change ->
                    val target = change.target
                    val clickEffect = LocalButtonClickEffect.current(RoundedCornerShape(6.dp))
                    Text(
                        text = "• ${change.label}" + if (target != null) "  ›" else "",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = if (target == null) Modifier else Modifier.fillMaxWidth().clickable(
                            onClickLabel = "Go to change",
                            role = Role.Button,
                            onClick = { clickEffect.emit(); onNavigate(target) }
                        ).then(clickEffect.modifier)
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedNoteCard(
    note: SavedVoiceNote,
    displaySettings: ReadingSettings,
    isPlaying: Boolean,
    isSelected: Boolean,
    isHighlighted: Boolean,
    pendingChangeArea: NoteArea?,
    onSelectionChange: (Boolean) -> Unit,
    playbackPositionMs: Long,
    playbackDurationMs: Long,
    isPaused: Boolean,
    onPlay: () -> Unit,
    onStop: () -> Unit,
    onSeek: (Long) -> Unit,
    onStopTranscription: () -> Unit,
    onRetryTranscription: () -> Unit,
    allowTranscriptEdits: Boolean,
    onTranscriptSaved: () -> Unit,
    onCopyTitle: () -> Unit,
    onOpenSource: () -> Unit,
    onSearchSource: () -> Unit,
    onEditLink: (() -> Unit)?,
    onLongPress: () -> Unit
) {
    val context = LocalContext.current
    val mode = displaySettings.notesMode
    val zoom = displaySettings.notesZoom.factor
    var detailExpanded by remember(note.audioFile.absolutePath, mode) { mutableStateOf(mode == ReadingMode.DETAILED) }
    val jumpToTranscript = pendingChangeArea == NoteArea.TRANSCRIPT && !note.textOnly && !note.transcript.isNullOrBlank()
    val jumpToTypedText = pendingChangeArea == NoteArea.TYPED_TEXT && note.textOnly
    val jumpToSection = jumpToTranscript || jumpToTypedText
    val highlightCard = isHighlighted || (pendingChangeArea != null && !jumpToSection)
    val expanded = detailExpanded || isPlaying || highlightCard || jumpToSection
    val sectionRequester = remember { BringIntoViewRequester() }
    val sectionPreviewHeight = with(LocalDensity.current) { 108.dp.toPx() }
    LaunchedEffect(jumpToSection) {
        if (jumpToSection) {
            detailExpanded = true
            withFrameNanos { }
            sectionRequester.bringIntoView(Rect(0f, 0f, 1f, sectionPreviewHeight))
        }
    }
    val highlightSection = Modifier
        .fillMaxWidth()
        .bringIntoViewRequester(sectionRequester)
        .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(4.dp))
    val mediaScope = rememberCoroutineScope()
    var pinStatus by remember(note.audioFile.name) { mutableStateOf<String?>(null) }
    var pinned by remember(note.audioFile.name) { mutableStateOf(PhoneMediaStorage.isPinned(context, note.audioFile)) }
    val cloudOnly = PhoneMediaStorage.isCloudOnly(context, note.audioFile)
    val transcriptFile = File(note.audioFile.parentFile, "${note.audioFile.nameWithoutExtension}.json")
    var editing by remember(note.audioFile.name) { mutableStateOf<JSONObject?>(null) }
    if (allowTranscriptEdits) editing?.let { metadata ->
        val current = TranscriptEdits.lines(metadata)
        TranscriptEditor(
            current = current,
            original = TranscriptEdits.lines(metadata, edited = false),
            edited = metadata.has("editedTranscript"),
            onSave = { replacement ->
                runCatching {
                    check(SyncRevisionStore.pendingRemote(context) == null) { "Resolve the cloud revision before editing." }
                    TranscriptEdits.save(transcriptFile, current, replacement)
                    DeltaChangeJournal.recordFile(
                        context, "recording-metadata:${note.audioFile.nameWithoutExtension}",
                        DeltaEntityKind.RECORDING_METADATA, transcriptFile, "recordings/${transcriptFile.name}",
                        summary = "Transcript corrected · ${note.title}"
                    )
                    SyncRevisionStore.markLocalModified(context)
                    onTranscriptSaved()
                }.exceptionOrNull()?.let { it.message ?: "Could not save your edits." }
            },
            onDismiss = { editing = null }
        )
    }
    val playable = !note.textOnly && (note.audioFile.length() > 0L || cloudOnly || isPlaying)
    val titleFont = (if (mode == ReadingMode.COMPACT) 14f else 16f) * zoom
    val metadataFont = (12f * zoom).sp
    val bodyFont = (14f * zoom).sp
    val cardShape = RoundedCornerShape(if (mode == ReadingMode.COMPACT) 7.dp else 11.dp)
    val cardFeedback = rememberTactileFeedback()
    val titleFeedback = rememberTactileFeedback()
    val indication = LocalIndication.current
    Card(
        shape = cardShape,
        colors = CardDefaults.cardColors(
            containerColor = if (highlightCard) MaterialTheme.colorScheme.primaryContainer else readingCardColor(),
            contentColor = if (highlightCard) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
        ),
        border = if (isSelected || highlightCard) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            else if (mode == ReadingMode.COMPACT) null else readingBorder(),
        modifier = Modifier.fillMaxWidth()
            .combinedClickable(
                interactionSource = cardFeedback.interactionSource,
                indication = indication,
                onClick = { cardFeedback.activate { detailExpanded = !detailExpanded } },
                onLongClick = onLongPress
            )
            .then(cardFeedback.motion(cardShape, pressedScale = .985f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = mode.padding.dp, vertical = (mode.padding / 2).dp),
            verticalArrangement = Arrangement.spacedBy(mode.gap.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                TactileCheckbox(checked = isSelected, onCheckedChange = onSelectionChange)
                Column(
                    Modifier.weight(1f)
                        .clickable(
                            interactionSource = titleFeedback.interactionSource,
                            indication = indication,
                            onClick = { titleFeedback.activate { detailExpanded = !detailExpanded } }
                        )
                        .then(titleFeedback.motion(RoundedCornerShape(6.dp), pressedScale = .985f))
                ) {
                    Text(note.title, fontWeight = FontWeight.Bold, fontSize = titleFont.sp,
                        maxLines = if (expanded) Int.MAX_VALUE else if (mode == ReadingMode.COMPACT) 2 else 3,
                        overflow = TextOverflow.Ellipsis)
                    if (!expanded) {
                        val metadata = listOfNotNull(
                            note.sourceApp.takeIf { displaySettings.showSource },
                            note.recordedAtLabel.takeIf { displaySettings.showTimestamp },
                            if (note.textOnly) "Text" else if (cloudOnly) "Cloud audio" else "Audio",
                            if (!note.textOnly && note.transcript.isNullOrBlank()) note.transcriptionStatus.lowercase().replace('_', ' ') else null
                        ).joinToString(" · ")
                        Text(metadata, fontSize = metadataFont, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (playable) ReadingAction(if (!isPlaying) "▶ Play" else if (isPaused) "▶ Resume" else "Ⅱ Pause", onClick = onPlay)
                ReadingAction(if (expanded) "▴" else "▾", onClick = { detailExpanded = !detailExpanded },
                    description = if (expanded) "Collapse note details" else "Expand note details")
            }
            if (!expanded && displaySettings.showPreview) {
                val preview = if (note.textOnly) note.typedNote else note.transcript
                preview?.takeIf { it.isNotBlank() }?.let {
                    Text(it, fontSize = bodyFont,
                        maxLines = if (mode == ReadingMode.COMPACT) 1 else 3,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(horizontal = 5.dp))
                }
            }
            if (expanded) {
                ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(fontSize = bodyFont)) {
            Text("${note.sourceApp} · ${note.recordedAtLabel}")
            Text(
                "Origin: ${note.originDeviceName ?: "Legacy / unknown device"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            note.module?.let { Text("Module: $it") }
            note.author?.let { Text("${creatorLabel(note.sourceApp)}: $it") }
            note.chapter?.let {
                val label = if (note.sourceApp == "Audible") {
                    "Chapter / episode"
                } else {
                    "Chapter"
                }
                Text("$label: $it")
            }
            note.playbackPositionLabel?.let { Text("Media position: $it") }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                ReadingAction("Copy title", onClick = onCopyTitle)
                if (allowTranscriptEdits) ReadingAction("Add to topic", onClick = onLongPress)
                onEditLink?.let { ReadingAction("Edit source link", onClick = it) }
            }
            if (note.sourceUrlAtPlaybackPosition != null) {
                TactileOutlinedButton(onClick = onOpenSource) {
                    Text("Open video at this time")
                }
            }
            if (note.sourceSearchUrl != null) {
                TactileOutlinedButton(onClick = onSearchSource) {
                    Text(
                        if (note.sourceApp == "YouTube Music") {
                            "Search title in YouTube Music"
                        } else {
                            "Search title in YouTube"
                        }
                    )
                }
            }
            if (playable) {
                if (isPlaying) ReadingAction("■ Stop recording", onClick = onStop)
                if (cloudOnly) Text("Cloud only", style = MaterialTheme.typography.labelSmall)
                TactileTextButton(onClick = {
                    mediaScope.launch {
                        pinStatus = if (cloudOnly) "Downloading for offline use…" else null
                        withContext(Dispatchers.IO) { runCatching { PhoneMediaStorage.togglePin(context, note.audioFile) } }
                            .onSuccess {
                                pinned = PhoneMediaStorage.isPinned(context, note.audioFile)
                                pinStatus = null
                                onTranscriptSaved()
                            }.onFailure {
                                PhoneStorageFeedback.report(context, it)
                                pinStatus = it.message ?: "Offline copy could not be saved."
                            }
                    }
                }) { Text(if (pinned) "✓ Kept offline" else "Keep offline") }
                pinStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (isPlaying && playbackDurationMs > 0L) {
                Slider(
                    value = playbackPositionMs.toFloat(),
                    onValueChange = { onSeek(it.toLong()) },
                    valueRange = 0f..playbackDurationMs.toFloat()
                )
                Text(
                    "${formatPlaybackTime(playbackPositionMs)} / " +
                        formatPlaybackTime(playbackDurationMs),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (note.textOnly) {
                Text(
                    "Typed note",
                    fontWeight = FontWeight.SemiBold,
                    modifier = if (jumpToTypedText) highlightSection else Modifier,
                    color = if (jumpToTypedText) MaterialTheme.colorScheme.onPrimaryContainer else Color.Unspecified
                )
                Text(note.typedNote.orEmpty())
            } else {
                Text(
                    "Audio: ${note.audioFile.name}",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (!note.textOnly && !note.transcript.isNullOrBlank()) {
                Text(
                    "Transcript",
                    fontWeight = FontWeight.SemiBold,
                    modifier = if (jumpToTranscript) highlightSection else Modifier,
                    color = if (jumpToTranscript) MaterialTheme.colorScheme.onPrimaryContainer else Color.Unspecified
                )
                if (allowTranscriptEdits && note.transcriptionStatus !in setOf("QUEUED", "TRANSCRIBING")) {
                    TactileTextButton(onClick = {
                        editing = runCatching { JSONObject(transcriptFile.readText()) }.getOrNull()
                            ?.takeIf { TranscriptEdits.lines(it).isNotEmpty() }
                    }) { Text("Edit transcript") }
                }
                PlaybackHighlightedTranscript(
                    transcript = note.transcript,
                    segments = note.transcriptSegments,
                    positionMs = playbackPositionMs.takeIf { isPlaying && playbackDurationMs > 0L },
                    fontSize = bodyFont
                )
            } else if (!note.textOnly) {
                Text(
                    "Transcript: ${note.transcriptionStatus.lowercase().replace('_', ' ')}",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (note.transcriptionStatus in setOf("QUEUED", "TRANSCRIBING")) {
                        TactileOutlinedButton(onClick = onStopTranscription) {
                            Text("Stop transcription")
                        }
                    }
                    TactileOutlinedButton(onClick = onRetryTranscription) {
                        Text("Retry transcription")
                    }
                }
            }
                }
            }
        }
    }
}

private fun gestureLabel(gesture: RemotePressPatternDetector.Gesture): String = when (gesture) {
    RemotePressPatternDetector.Gesture.SINGLE -> "Single press"
    RemotePressPatternDetector.Gesture.DOUBLE -> "Double press"
    RemotePressPatternDetector.Gesture.TRIPLE -> "Triple press"
    RemotePressPatternDetector.Gesture.QUADRUPLE -> "Four presses"
}

private fun formatPlaybackTime(milliseconds: Long): String {
    val totalSeconds = milliseconds.coerceAtLeast(0L) / 1000L
    return String.format(
        Locale.US,
        "%d:%02d",
        totalSeconds / 60L,
        totalSeconds % 60L
    )
}

@Composable
private fun StatusCard(enabled: Boolean, onOpenSettings: () -> Unit) {
    val background = if (enabled) adaptiveStatusColor(Color(0xFFE7F4EA), Color(0xFF234537))
        else adaptiveStatusColor(Color(0xFFFFF3E0), Color(0xFF493A1D))
    Card(colors = CardDefaults.cardColors(containerColor = background, contentColor = MaterialTheme.colorScheme.onSurface)) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (enabled) "Global key detector enabled" else "Global key detector not enabled",
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (enabled) {
                    "While this screen is open, Rider Notes also captures and blocks external " +
                        "motion/media signals so the remote cannot press Clear accidentally."
                } else {
                    "Enable ‘Rider Notes button detector’ for background hardware-key observation."
                }
            )
            Text(
                text = "If a payment app asks, turn off Rider Notes button detector in Android Accessibility " +
                    "settings. You can still record with the Rider Record Quick Settings tile.",
                style = MaterialTheme.typography.bodySmall
            )
            Button(onClick = onOpenSettings) {
                Text("Open Accessibility settings")
            }
        }
    }
}

private val CloudSyncManager.SyncState.sparkleStyle: SyncSparkleStyle?
    get() = when (this) {
        CloudSyncManager.SyncState.RECOMMENDED,
        CloudSyncManager.SyncState.FAILED -> SyncSparkleStyle.PENDING
        CloudSyncManager.SyncState.COMPLETED -> SyncSparkleStyle.COMPLETE
        else -> null
    }

@Composable
private fun CloudDestinationStatus(
    label: String,
    status: CloudSyncManager.DestinationStatus
) {
    val (icon, color) = when (status.state) {
        CloudSyncManager.DestinationSyncState.COMPLETED -> "✓" to adaptiveStatusColor(Color(0xFF2E7D32), Color(0xFF9EE3A9))
        CloudSyncManager.DestinationSyncState.FAILED,
        CloudSyncManager.DestinationSyncState.STORAGE_FULL -> "✕" to adaptiveStatusColor(Color(0xFFC62828), Color(0xFFFFB4AB))
        CloudSyncManager.DestinationSyncState.SYNCING -> "↥" to adaptiveStatusColor(Color(0xFFD81B60), Color(0xFFFFB1D0))
        CloudSyncManager.DestinationSyncState.QUEUED -> "…" to adaptiveStatusColor(Color(0xFFD81B60), Color(0xFFFFB1D0))
        CloudSyncManager.DestinationSyncState.PENDING -> "!" to adaptiveStatusColor(Color(0xFF8A6D00), Color(0xFFFFD466))
        CloudSyncManager.DestinationSyncState.NOT_CONFIGURED -> "○" to
            MaterialTheme.colorScheme.onSurfaceVariant
    }
    val stateLabel = when (status.state) {
        CloudSyncManager.DestinationSyncState.COMPLETED -> "Completed"
        CloudSyncManager.DestinationSyncState.FAILED -> "Failed"
        CloudSyncManager.DestinationSyncState.STORAGE_FULL -> "Storage full"
        CloudSyncManager.DestinationSyncState.SYNCING -> "Uploading"
        CloudSyncManager.DestinationSyncState.QUEUED -> "Queued"
        CloudSyncManager.DestinationSyncState.PENDING -> "Pending"
        CloudSyncManager.DestinationSyncState.NOT_CONFIGURED -> "Not configured"
    }
    val updatedAt = status.updatedAtEpochMs?.let {
        SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(it))
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            Text(
                "$icon $label: $stateLabel${updatedAt?.let { " · $it" }.orEmpty()}",
                color = color,
                fontWeight = FontWeight.SemiBold
            )
            if (status.message.isNotBlank() &&
                status.state != CloudSyncManager.DestinationSyncState.NOT_CONFIGURED
            ) {
                Text(
                    status.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = color
                )
            }
        }
    }
}

@Composable
private fun TranscriptionLanguageCard(
    selectedMode: String,
    onSelectMode: (String) -> Unit
) {
    Card {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Transcription language", fontWeight = FontWeight.Bold)
            Text(
                when (selectedMode) {
                    ScribTranscriber.LANGUAGE_AUTO ->
                        "Auto-detect is best when recordings may switch between English and Kannada."
                    ScribTranscriber.LANGUAGE_KANNADA ->
                        "Kannada mode expects Kannada speech and requests Kannada-script transcription."
                    else ->
                        "English mode is best for mainly English speech with occasional Kannada names."
                }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    ScribTranscriber.LANGUAGE_AUTO,
                    ScribTranscriber.LANGUAGE_ENGLISH,
                    ScribTranscriber.LANGUAGE_KANNADA
                ).forEach { mode ->
                    val label = ScribTranscriber.languageLabel(mode)
                    if (selectedMode == mode) {
                        Button(onClick = { onSelectMode(mode) }) { Text(label) }
                    } else {
                        OutlinedButton(onClick = { onSelectMode(mode) }) { Text(label) }
                    }
                }
            }
            Text(
                "Applies to new recordings only.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun MicrophoneCard(enabled: Boolean, onRequestPermission: () -> Unit) {
    val background = if (enabled) adaptiveStatusColor(Color(0xFFE7F4EA), Color(0xFF234537))
        else adaptiveStatusColor(Color(0xFFFFF3E0), Color(0xFF493A1D))
    Card(colors = CardDefaults.cardColors(containerColor = background, contentColor = MaterialTheme.colorScheme.onSurface)) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (enabled) "Microphone ready" else "Microphone permission required",
                fontWeight = FontWeight.Bold
            )
            Text(
                if (enabled) {
                    "Double press can record a voice-note test."
                } else {
                    "Allow microphone access before testing voice-note recording."
                }
            )
            if (!enabled) {
                Button(onClick = onRequestPermission) {
                    Text("Enable recording")
                }
            }
        }
    }
}

@Composable
private fun EmptyInstructions() {
    Card {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("No signals yet", fontWeight = FontWeight.Bold)
            Text("1. Confirm Beauty-R1 is connected.")
            Text("2. Keep this screen open for the expanded diagnostic.")
            Text("3. Press one remote button once.")
            Text("4. Clear, repeat for each physical button, then copy the results.")
        }
    }
}

private fun savedNoteSearchMatches(note: SavedVoiceNote, query: String): Boolean {
    val searchable = listOfNotNull(
        note.sourceApp,
        note.title,
        note.module,
        note.chapter,
        note.author,
        note.transcript,
        note.typedNote,
        note.sourceUrl,
        note.audioFile.name
    ).joinToString("\n")
    val parts = query.trim().split('*').filter(String::isNotBlank)
    if (parts.isEmpty()) return true
    var from = 0
    parts.forEach { part ->
        val found = searchable.indexOf(part, startIndex = from, ignoreCase = true)
        if (found < 0) return false
        from = found + part.length
    }
    return true
}

@Composable
private fun EventCard(event: ButtonEvent) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(event.keyName, fontWeight = FontWeight.Bold)
                Text(event.action)
            }
            if (event.keyCode >= 0) {
                Text("Key ${event.keyCode} · Scan ${event.scanCode} · Repeat ${event.repeatCount}")
            }
            Text("Likely: ${event.likelyMeaning}")
            Text("Device: ${event.deviceName} (${event.deviceId})")
            Text(
                text = "Captured via: ${event.captureRoutes.sorted().joinToString(" + ")}",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun RiderNotesTheme(content: @Composable () -> Unit) {
    MobileAppearance(content)
}

