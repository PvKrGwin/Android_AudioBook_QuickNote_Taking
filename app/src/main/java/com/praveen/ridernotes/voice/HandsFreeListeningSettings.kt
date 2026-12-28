package com.praveen.ridernotes.voice

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import kotlin.math.roundToInt
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.praveen.ridernotes.appearance.ToggleChoice
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.praveen.ridernotes.appearance.TactileButton
import com.praveen.ridernotes.appearance.TactileTextButton
import com.praveen.ridernotes.appearance.adaptiveStatusColor
import com.praveen.ridernotes.recording.HandsFreeBluetoothSignalPolicy
import com.praveen.ridernotes.recording.HandsFreeControllerSignalPolicy
import com.praveen.ridernotes.recording.HandsFreePocketPolicy
import com.praveen.ridernotes.recording.VoiceRecordingService
import com.praveen.ridernotes.recording.HandsFreeSession
import com.praveen.ridernotes.recording.HandsFreeSuspensionReason
import com.praveen.ridernotes.recording.ControlOwner
import com.praveen.ridernotes.recording.HeadsetSignalDiagnostic
import com.praveen.ridernotes.recording.WakeSourceMonitor

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HandsFreeListeningSettings(
    state: HandsFreeSession.State,
    microphoneEnabled: Boolean,
    canStart: Boolean,
    onStart: () -> String?,
    onAddFnTile: () -> Unit,
    fnTileStatus: String,
    onRequestMicrophone: () -> Unit
) {
    var startError by remember { mutableStateOf<String?>(null) }
    if (state.isActive) return
    val context = LocalContext.current
    var options by remember { mutableStateOf(WakeListeningPreferences.read(context)) }
    var bluetoothPermissionMessage by remember { mutableStateOf<String?>(null) }
    val bluetoothPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        options = options.copy(pauseForWeakBluetooth = granted)
        WakeListeningPreferences.write(context, options)
        bluetoothPermissionMessage = if (granted) null else
            "Nearby devices permission is needed only for the optional Bluetooth signal check."
    }
    var showCommands by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showWakeLog by rememberSaveable { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestCanStart by rememberUpdatedState(canStart)
    val latestDiagnosticsVisible by rememberUpdatedState(showDiagnostics)
    val latestLifecycleOwner by rememberUpdatedState(lifecycleOwner)
    var signalTestState by remember { mutableStateOf(HeadsetSignalDiagnostic.State()) }
    val signalTest = remember(context.applicationContext) {
        HeadsetSignalDiagnostic(context.applicationContext) { signalTestState = it }
    }
    var signalPermissionMessage by remember { mutableStateOf<String?>(null) }
    var signalPermissionPending by remember { mutableStateOf(false) }
    var pendingSignalAddress by remember { mutableStateOf<String?>(null) }

    // This launcher must not change the separate weak-signal setting above.
    val signalPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val requested = signalPermissionPending
        val address = pendingSignalAddress
        signalPermissionPending = false
        pendingSignalAddress = null
        if (requested && granted && latestCanStart && latestDiagnosticsVisible &&
            latestLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            signalPermissionMessage = null
            signalTest.start(address)
        } else if (requested && !granted) {
            signalPermissionMessage = "Nearby devices permission is needed to test the connected headphones."
        }
    }
    val stopSignalTest = {
        signalPermissionPending = false
        pendingSignalAddress = null
        signalTest.stop()
    }
    val runSignalTest: (String?) -> Unit = { address ->
        if (latestCanStart && latestDiagnosticsVisible && !signalTestState.running &&
            !signalPermissionPending &&
            latestLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            signalPermissionMessage = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                pendingSignalAddress = address
                signalPermissionPending = true
                signalPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                signalTest.start(address)
            }
        }
    }
    DisposableEffect(signalTest) {
        onDispose {
            signalPermissionPending = false
            pendingSignalAddress = null
            signalTest.dispose()
        }
    }
    DisposableEffect(signalTest, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stopSignalTest()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    LaunchedEffect(canStart, showDiagnostics) {
        if (!canStart || !showDiagnostics) stopSignalTest()
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Hands-free listening", fontWeight = FontWeight.Bold)
            (startError ?: state.message)?.let { message ->
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (startError != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // Wrapping keeps the actions usable on narrow screens and at large font sizes.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (microphoneEnabled) {
                    TactileButton(onClick = {
                        stopSignalTest()
                        startError = onStart()
                    }, enabled = canStart) {
                        Text("Start listening")
                    }
                } else {
                    TactileButton(onClick = onRequestMicrophone) { Text("Enable microphone") }
                }
                HandsFreeSectionToggle("commands", showCommands, { showCommands = !showCommands })
                HandsFreeSectionToggle("settings", showSettings, { showSettings = !showSettings })
                HandsFreeSectionToggle("wake log", showWakeLog, { showWakeLog = !showWakeLog })
                HandsFreeSectionToggle("diagnostics", showDiagnostics, {
                    if (showDiagnostics) stopSignalTest()
                    showDiagnostics = !showDiagnostics
                })
            }
            bluetoothPermissionMessage?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (showCommands) HandsFreeCommandList()
            if (showWakeLog) WakeLogPanel(onAddFnTile, fnTileStatus) else MissedWakeTitleCard()
            if (showSettings) {
                Text("Settings", fontWeight = FontWeight.SemiBold)
                Text("Changes apply the next time you start listening.", style = MaterialTheme.typography.bodySmall)
                ToggleChoice("Pause when Bluetooth signal is weak", options.pauseForWeakBluetooth) { enabled ->
                    bluetoothPermissionMessage = null
                    if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                        bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    } else {
                        options = options.copy(pauseForWeakBluetooth = enabled)
                        WakeListeningPreferences.write(context, options)
                    }
                }
                Text("Bluetooth headphones on Android 13+: pauses listening below ${HandsFreeControllerSignalPolicy.WEAK_RAW_THRESHOLD} for more than ${HandsFreeControllerSignalPolicy.WEAK_DURATION_MS / 1_000} seconds; resumes above ${HandsFreeControllerSignalPolicy.RECOVER_RAW_THRESHOLD} for ${HandsFreeControllerSignalPolicy.RECOVER_DURATION_MS / 1_000} seconds. Applies automatically to the selected Classic Bluetooth headphones. Media pauses briefly for signal warnings, then resumes.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Pocket mode stops signal checks and clears any distance warning. Checks restart with fresh readings when you take the phone out.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Signal readings are not a distance in metres. BLE audio uses its own dBm scale: ${HandsFreeBluetoothSignalPolicy.WEAK_DBM} to pause, ${HandsFreeBluetoothSignalPolicy.RECOVER_DBM} to resume (${HandsFreeBluetoothSignalPolicy.REQUIRED_SAMPLES} fresh readings).",
                    style = MaterialTheme.typography.bodySmall)
                ToggleChoice("Handle hands-free when the phone is in a pocket", options.exitInPocket) { enabled ->
                    options = options.copy(exitInPocket = enabled)
                    WakeListeningPreferences.write(context, options)
                }
                if (options.exitInPocket) {
                    ToggleChoice("Use pocket mode whenever the screen is off", options.pocketOnScreenOff) { enabled ->
                        options = options.copy(pocketOnScreenOff = enabled)
                        WakeListeningPreferences.write(context, options)
                    }
                    Text(if (options.pocketOnScreenOff)
                        "Bypasses both sensors. Every screen-off period longer than 2.5 seconds counts as a pocket, even on a table. Turning the screen on for 1 second clears it."
                        else "Enter after 2.5 seconds with the screen off, proximity near and light below ${HandsFreePocketPolicy.DARK_LUX.toInt()} lux. Exit after 1 second with the screen on, proximity far or light above ${HandsFreePocketPolicy.BRIGHT_LUX.toInt()} lux.",
                        style = MaterialTheme.typography.bodySmall)
                    if (!options.pocketOnScreenOff) {
                        Text("With Bluetooth selected, if light stops updating after screen-off, 5 seconds of new proximity coverage can also confirm a pocket.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    ToggleChoice("Use Bluetooth mic when media is paused or idle", options.pocketBluetoothMic) { enabled ->
                        options = options.copy(pocketBluetoothMic = enabled)
                        WakeListeningPreferences.write(context, options)
                    }
                    Text(if (options.pocketBluetoothMic)
                        "The player may briefly pause for “You are in pocket mode”. After 3 seconds of quiet, the headset mic takes over for wake phrases and standalone notes. Starting media during Bluetooth listening ends hands-free. Without a headset, pocket mode ends hands-free."
                        else "Entering a pocket ends hands-free, even with a headset.",
                        style = MaterialTheme.typography.bodySmall)
                }
                ToggleChoice("Noise and echo reduction (phone speaker)", options.echoCancelled) {
                    options = options.copy(echoCancelled = it)
                    WakeListeningPreferences.write(context, options)
                }
                Text("Phone-speaker AEC/noise suppression and adaptive residual-background rejection. Bluetooth and headphones bypass the speaker-only enhancement. The phone's native echo cancellation quality varies by device.",
                    style = MaterialTheme.typography.bodySmall)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ToggleChoice("Lower phone speaker for wake phrases", options.lowerSpeakerForWake) {
                        options = options.copy(lowerSpeakerForWake = it)
                        WakeListeningPreferences.write(context, options)
                    }
                    Text("A new sound above phone playback lowers the speaker slightly for up to 2 seconds while the app checks for a wake phrase. Headset volume stays unchanged. Your volume changes take priority.",
                        style = MaterialTheme.typography.bodySmall)
                    ToggleChoice("Minimum wake level (phone speaker)", options.filterSpeakerWakeLevel) { enabled ->
                        options = options.copy(filterSpeakerWakeLevel = enabled)
                        WakeListeningPreferences.write(context, options)
                    }
                    Text("When enabled, wake phrases must reach a sustained microphone level in phone speaker mode. Bluetooth and other headsets skip this check.",
                        style = MaterialTheme.typography.bodySmall)
                    if (options.filterSpeakerWakeLevel) {
                        val level = options.minimumSpeakerWakeDbfs
                        Text("Wake level · $level dBFS", fontWeight = FontWeight.SemiBold)
                        Slider(
                            value = level.toFloat(),
                            onValueChange = { value ->
                                options = options.copy(minimumSpeakerWakeDbfs = value.roundToInt())
                                WakeListeningPreferences.write(context, options)
                            },
                            valueRange = WakeListeningPreferences.MIN_SPEAKER_WAKE_DBFS.toFloat()..
                                WakeListeningPreferences.MAX_SPEAKER_WAKE_DBFS.toFloat(),
                            steps = WakeListeningPreferences.MAX_SPEAKER_WAKE_DBFS -
                                WakeListeningPreferences.MIN_SPEAKER_WAKE_DBFS - 1,
                            modifier = Modifier.fillMaxWidth().semantics {
                                contentDescription = "Minimum wake level for the phone speaker"
                                stateDescription = "$level dBFS"
                            }
                        )
                        Text("−50 dBFS accepts quieter speech than −40 dBFS. Wake sensitivity still controls how closely the words must match. Commands after the chime use their own level.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                ToggleChoice("Experimental beamforming", options.beamforming) {
                    options = options.copy(beamforming = it)
                    WakeListeningPreferences.write(context, options)
                }
                Text("Checks up to two directions when Android supplies two independent phone microphones. With one channel, only noise filtering and voice comparison are available. Open diagnostics to check the active mode. For interrupted wakes, save five samples of Hey Notes using the phone mic and enable Personal Voice Signature.",
                    style = MaterialTheme.typography.bodySmall)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    ToggleChoice("Google on-device command fallback", options.googleCommands) {
                        options = options.copy(googleCommands = it)
                        WakeListeningPreferences.write(context, options)
                    }
                    Text("When the local decoder misses a command after the beep, try the installed English (US) speech model alongside Scrib. Audio stays on the device. ML Kit can send usage and performance metrics. No automatic language downloads.",
                        style = MaterialTheme.typography.bodySmall)
                    if (options.googleCommands) GoogleCommandModelSettings()
                }
                Text("Minimum command level: ${options.minimumCommandDbfs} dBFS", fontWeight = FontWeight.SemiBold)
                Slider(
                    value = options.minimumCommandDbfs.toFloat(),
                    onValueChange = { level ->
                        options = options.copy(minimumCommandDbfs = level.roundToInt())
                        WakeListeningPreferences.write(context, options)
                    },
                    valueRange = WakeListeningPreferences.MIN_COMMAND_DBFS.toFloat()..
                        WakeListeningPreferences.MAX_COMMAND_DBFS.toFloat(),
                    steps = 39,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Minimum command level in dBFS" }
                )
                Text("Lower is more sensitive. Short commands need repeated speech detections above the threshold. A sustained rise above room noise can also qualify. This slider applies to commands and rewind amounts after the beep. Wake phrases use the separate wake sensitivity setting.",
                    style = MaterialTheme.typography.bodySmall)
                PersonalVoiceSignatureSettings(
                    options = options,
                    onOptions = { next ->
                        options = next
                        WakeListeningPreferences.write(context, next)
                    },
                    canEnroll = microphoneEnabled && canStart
                )
                ToggleChoice("Higher wake and Stop sensitivity (more false matches possible)", options.highSensitivity) {
                    options = options.copy(highSensitivity = it)
                    WakeListeningPreferences.write(context, options)
                }
                Text("Keyword threshold ${options.threshold}. Standard (0.25) requires a closer match. Higher sensitivity (0.15) can catch less distinct words and may trigger more often. Microphone level is measured separately in dBFS.",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (showDiagnostics) {
                HeadsetSignalDiagnosticPanel(
                    state = signalTestState,
                    canStart = canStart && !signalPermissionPending,
                    permissionMessage = signalPermissionMessage,
                    permissionPending = signalPermissionPending,
                    onStart = runSignalTest,
                    onStop = stopSignalTest
                )
                Text("Last session diagnostics", fontWeight = FontWeight.SemiBold)
                state.lastAvailabilityDetails?.let { details ->
                    Text("Last Bluetooth / pocket status", fontWeight = FontWeight.SemiBold)
                    Text(details, style = MaterialTheme.typography.bodySmall)
                }
                HandsFreeRecognitionSummary(state)
                HandsFreeMediaCommandDiagnostic(state)
                state.diagnostics?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeadsetSignalDiagnosticPanel(
    state: HeadsetSignalDiagnostic.State,
    canStart: Boolean,
    permissionMessage: String?,
    permissionPending: Boolean,
    onStart: (String?) -> Unit,
    onStop: () -> Unit
) {
    val context = LocalContext.current
    var copyMessage by remember(state.report) { mutableStateOf<String?>(null) }
    Text("Headphone signal test", fontWeight = FontWeight.SemiBold)
    Text(
        "Connect your headphones and keep this screen open for 15 seconds. This test records readings; the automatic warning is controlled by Pause when Bluetooth signal is weak under settings.",
        style = MaterialTheme.typography.bodySmall
    )
    Text(
        if (permissionPending) "Waiting for Nearby devices permission…" else state.message,
        style = MaterialTheme.typography.bodySmall
    )
    permissionMessage?.let {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TactileButton(onClick = { onStart(null) }, enabled = canStart && !state.running) {
            Text("Run headphone signal test (15 s)")
        }
        if (state.running) {
            TactileTextButton(onClick = onStop, playTapSound = false) { Text("Stop test") }
        }
        TactileTextButton(onClick = {
            copyMessage = runCatching {
                val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
                clipboard.setPrimaryClip(ClipData.newPlainText("Headphone signal test", state.report))
                "Report copied."
            }.getOrDefault("The report could not be copied.")
        }, enabled = state.report.isNotBlank()) { Text("Copy report") }
    }
    if (state.candidates.isNotEmpty()) {
        Text("Choose connected headphones", style = MaterialTheme.typography.labelLarge)
        val duplicateNames = state.candidates.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
        for (device in state.candidates) {
            TactileTextButton(
                onClick = { onStart(device.address) },
                enabled = canStart && !state.running
            ) {
                Text(if (device.name in duplicateNames) "${device.name} (${device.address.takeLast(8)})" else device.name)
            }
        }
    }
    if (state.sampleCount > 0) {
        Text("Readings received: ${state.sampleCount}", style = MaterialTheme.typography.bodySmall)
    }
    copyMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (state.report.isNotBlank()) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text(state.report, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HandsFreeListeningBanner(state: HandsFreeSession.State, onEnd: () -> Unit) {
    if (!state.isActive) return
    val context = LocalContext.current

    // A new session starts compact; message and diagnostic updates never reopen it.
    var showCommands by rememberSaveable(state.startedAtElapsedMs) { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable(state.startedAtElapsedMs) { mutableStateOf(false) }
    val pocketExitPending = HandsFreeSuspensionReason.POCKET in state.suspensionReasons
    val contentColor = if (state.suspendedForEnvironment)
        adaptiveStatusColor(Color(0xFF6D4100), Color(0xFFFFDEAC))
        else adaptiveStatusColor(Color(0xFF07564B), Color(0xFFC1F4E9))
    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (state.suspendedForEnvironment)
                adaptiveStatusColor(Color(0xFFFFE6BF), Color(0xFF513915))
                else adaptiveStatusColor(Color(0xFFDDF5EF), Color(0xFF153D37)),
            contentColor = contentColor
        )
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                when {
                    state.suspendedForEnvironment && pocketExitPending -> "Ending hands-free mode"
                    state.suspendedForEnvironment && state.suspensionReasons.isEmpty() -> "Hands-free mode is waiting"
                    state.suspendedForEnvironment -> "Hands-free temporarily suspended"
                    state.suspendedForOwner -> "Hands-free mode is waiting"
                    else -> "Hands-free mode is on"
                },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                state.message ?: "Waiting for a wake phrase.",
                style = MaterialTheme.typography.bodySmall,
                maxLines = if (state.suspendedForEnvironment) 4 else 2,
                overflow = TextOverflow.Ellipsis
            )
            state.availabilityDetails?.let {
                Text(it, style = MaterialTheme.typography.bodySmall,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.missedWakeToken?.let { token ->
                    TactileTextButton(
                        enabled = !state.suspendedForEnvironment && !state.suspendedForOwner && state.controlOwner == null,
                        onClick = {
                            val intent = VoiceRecordingService.missedWakeIntent(context, state.startedAtElapsedMs, token)
                            if (runCatching { context.startService(intent) }.getOrNull() == null)
                                android.widget.Toast.makeText(context, "Could not mark missed wake.", android.widget.Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
                        playTapSound = false
                    ) { Text("Missed wake (FN)") }
                }
                TactileTextButton(
                    onClick = onEnd,
                    colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
                    playTapSound = false
                ) { Text("End listening") }
                HandsFreeSectionToggle("commands", showCommands, { showCommands = !showCommands }, contentColor)
                HandsFreeSectionToggle("diagnostics", showDiagnostics, { showDiagnostics = !showDiagnostics }, contentColor)
            }
            WakeQuestion(state.startedAtElapsedMs)
            if (showCommands || showDiagnostics) {
                // This banner sits above the page scroll; keep its actions reachable when expanded.
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (showCommands) HandsFreeCommandList(contentColor)
                    if (showDiagnostics) {
                        Text("Diagnostics", fontWeight = FontWeight.SemiBold)
                        WakeSourceReadout(state.startedAtElapsedMs)
                        Text("Status: " + (state.message ?: "Starting"), style = MaterialTheme.typography.bodySmall)
                        state.availabilityDetails?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        HandsFreeRecognitionSummary(state)
                        HandsFreeMediaCommandDiagnostic(state)
                        Text(state.diagnostics ?: "Waiting for microphone samples…", style = MaterialTheme.typography.bodySmall)
                        Text("Control owner: " + when (state.controlOwner) {
                            ControlOwner.BLUETOOTH -> "Bluetooth buttons"
                            ControlOwner.HANDS_FREE -> "Voice"
                            ControlOwner.MANUAL -> "Manual controls"
                            null -> "None · ready"
                        })
                        if (state.suspendedForOwner) Text(
                            if (pocketExitPending) "Hands-free ends after the current operation finishes."
                            else "Voice listening resumes after the current operation finishes."
                        )
                    }
                }
            }
        }
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
@Composable
private fun GoogleCommandModelSettings() {
    var status by remember { mutableStateOf<CommandModelState?>(null) }
    var install by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(attempt) {
        status = checkCommandModel(install)
    }
    Text(status?.message ?: if (install) "Downloading English (US)…" else "Checking English (US) model…",
        style = MaterialTheme.typography.bodySmall)
    if (status != null && status != CommandModelState.AVAILABLE) {
        val download = status == CommandModelState.MISSING
        TactileTextButton(onClick = {
            install = download
            status = null
            attempt++
        }) { Text(if (download) "Download English (US) model" else "Check model again") }
    }
}

@Composable
private fun WakeSourceReadout(startedAt: Long) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var monitor by remember(startedAt) { mutableStateOf<WakeSourceMonitor?>(null) }
    DisposableEffect(lifecycle, startedAt) {
        fun stop() {
            monitor?.close()
            monitor = null
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (monitor == null) monitor = WakeSourceMonitor.open(context, startedAt)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_DESTROY -> stop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }
    val current = monitor ?: return
    val report by current.report.collectAsState()
    Text("Word source estimates", fontWeight = FontWeight.SemiBold)
    Text(report.mode, style = MaterialTheme.typography.bodySmall)
    if (report.keyword.isNotBlank()) {
        Text("Last wake candidate\n${report.keyword}", style = MaterialTheme.typography.bodySmall)
    }
    if (report.speech.isNotBlank()) {
        Text("Last speech comparison\n${report.speech}", style = MaterialTheme.typography.bodySmall)
    }
    Text("My voice compares up to four words with saved phone samples. Scores show similarity from −1 to 1. Short words and overlapping voices can be unclear. Two voices can share a direction.",
        style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun HandsFreeSectionToggle(
    section: String,
    expanded: Boolean,
    onClick: () -> Unit,
    contentColor: Color = MaterialTheme.colorScheme.primary
) {
    TactileTextButton(
        onClick = onClick,
        modifier = Modifier.semantics {
            contentDescription = if (expanded) "Collapse hands-free $section" else "Expand hands-free $section"
            stateDescription = if (expanded) "Expanded" else "Collapsed"
        },
        colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
        playTapSound = false
    ) { Text(if (expanded) "Hide $section" else "Show $section") }
}

@Composable
private fun HandsFreeCommandList(contentColor: Color = MaterialTheme.colorScheme.primary) {
    var showVariants by rememberSaveable { mutableStateOf(false) }
    Text("Commands", fontWeight = FontWeight.SemiBold)
    Text("Say a wake phrase and wait for the chime to finish. You have 4 seconds to give a command. Two descending beeps mean the window has closed. Wait 5 seconds before using your wake phrase again.", style = MaterialTheme.typography.bodySmall)
    Text("After 5 seconds without speech, a hands-free note saves automatically. You’ll hear “Recording ended” before previously playing media resumes.", style = MaterialTheme.typography.bodySmall)
    Text("Wake phrases", fontWeight = FontWeight.SemiBold)
    Text(VoiceWakeAddress.entries.joinToString(" · ") { it.displayName }, style = MaterialTheme.typography.bodySmall)
    Text("After the beep", fontWeight = FontWeight.SemiBold)
    for (command in listOf(
        "Record a note: Record · Record a note · Record note · Take notes",
        "Standalone note: Record a standalone note · Record a stand alone note",
        "Play: Play · Resume · Resume playback · Start · Continue",
        "Pause: Pause · Pause playback · Wait",
        "Stop: Stop · End · Top (also Stop recording · End recording · Top recording)",
        "Volume up · Sound up (+10 percentage points)",
        "Volume down · Sound down (−10 percentage points)",
        "Ask for rewind amount: Back · Rewind · Bag · Pack",
        "Timed rewind: Back 20 seconds; use 10, 20, 30, 40, 50 or 60. Rewind, Bag and Pack work too; “seconds” is optional.",
        "End hands-free: Exit"
    )) Text("• $command", style = MaterialTheme.typography.bodySmall)
    Text("Direct shortcuts", fontWeight = FontWeight.SemiBold)
    Text("• Panda Back 20 · Panda Bag 20 · Panda Pack 20 (any wake name; amount optional)",
        style = MaterialTheme.typography.bodySmall)
    Text("• Full phrase: Rider Notes Rewind 20", style = MaterialTheme.typography.bodySmall)
    Text("During recording — after wake + beep", fontWeight = FontWeight.SemiBold)
    Text("• Stop · End · Top · Pause · Play · Volume/Sound up or down · Back/Rewind/Bag/Pack · Exit",
        style = MaterialTheme.typography.bodySmall)
    Text("• Standalone recording: Back finishes the note.", style = MaterialTheme.typography.bodySmall)
    Text("When asked to continue recording", fontWeight = FontWeight.SemiBold)
    Text("• Continue: Yes · Yes please · Yes continue · Yes continue recording", style = MaterialTheme.typography.bodySmall)
    Text("• Finish: No · No thanks · No thank you · Stop · End · Top", style = MaterialTheme.typography.bodySmall)
    Text("• Finish and leave hands-free: Exit", style = MaterialTheme.typography.bodySmall)
    HandsFreeSectionToggle("recognition variants", showVariants, { showVariants = !showVariants }, contentColor)
    if (showVariants) {
        for (variant in listOf(
            "Wake suffix: Notes · Nodes · Nuts · Nots · Note · Nudes",
            "Chit-Chat: Chitchat. Tik-Tik: any pair of Tik, Tick or Tic, spaced or joined.",
            "Panda: Ponda · Pound · Pan",
            "Rider: Writer · Write at · Right at · Right or · Write or · Raider · Ridar · Radar · Wider",
            "Take notes: Take/Talk/Cake/Bake/Make/Wake/Lake/Rate + a wake suffix above",
            "Play: Clay · Pray · Prey · Star · Presume",
            "Pause: Bus · Bose · Boss · Browse · Puss · Weight · Way · Eight · Ate · 8",
            "Volume: Sound/Sounds/Volume/Volumes/Song/Songs + Up or Down. Down also accepts Don, Done or Den.",
            "Joined volume forms: soundup · volumeup · sounddown · volumedown",
            "Exit: Ex it · Eggs it · Egg sit · Eggsit · Exsit · Exist",
            "Rewind 10: Ten",
            "Rewind 20: Twenty · Twenny · Twentie · Twen tee · Twen tea · Plenty · Twin tea · Twin tee",
            "Rewind 30: Thirty · Thirtee · Thurty · Thir tee · Thir tea · Thirsty · Dirty",
            "Rewind 40: Forty · Fourty · Fortie · Four tea · Four tee · For tea · For tee · Forest · Forrest",
            "Rewind 50: Fifty · Fitty · Fiftie · Fiftee · Fif tea · Fif tee",
            "Rewind 60: Sixty · Sixtie · Sixtee · Six tea · Six tee",
            "Optional rewind unit: s · sec · secs · second · seconds"
        )) Text("• $variant", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun HandsFreeRecognitionSummary(state: HandsFreeSession.State) {
    Text("Last wake words: " + (state.lastWakePhrase ?: "None detected"))
    Text("Last final command text · " + (state.lastCommand ?: "None decoded"))
    state.lastCommandDecision?.let { Text("Command decision · $it") }
    state.lastCommandEngine?.let { Text("Command engine: $it") }
    state.lastCommandDecodeMs?.let { Text("Final decode after speech capture: $it ms") }
    state.lastVoiceStopSource?.let { Text("Last voice stop: $it") }
}

@Composable
private fun HandsFreeMediaCommandDiagnostic(state: HandsFreeSession.State) {
    state.lastMediaCommandDiagnostic?.let {
        Text("Player action", fontWeight = FontWeight.SemiBold)
        Text(it, style = MaterialTheme.typography.bodySmall)
    }
}
