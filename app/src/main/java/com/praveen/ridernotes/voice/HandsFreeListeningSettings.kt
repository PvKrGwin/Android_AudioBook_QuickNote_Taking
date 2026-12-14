package com.praveen.ridernotes.voice

import android.Manifest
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
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.praveen.ridernotes.appearance.TactileButton
import com.praveen.ridernotes.appearance.TactileTextButton
import com.praveen.ridernotes.appearance.adaptiveStatusColor
import com.praveen.ridernotes.recording.HandsFreeBluetoothSignalPolicy
import com.praveen.ridernotes.recording.HandsFreeSession
import com.praveen.ridernotes.recording.HandsFreeSuspensionReason
import com.praveen.ridernotes.recording.ControlOwner

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HandsFreeListeningSettings(
    state: HandsFreeSession.State,
    microphoneEnabled: Boolean,
    canStart: Boolean,
    onStart: () -> String?,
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
    var expanded by rememberSaveable { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Hands-free listening", fontWeight = FontWeight.Bold)
            if (!expanded) {
                Text(
                    startError ?: state.message ?: "Say a wake phrase, wait for the beep, then a command.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // Wrapping keeps both actions usable on narrow screens and at large font sizes.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (microphoneEnabled) {
                    TactileButton(onClick = { startError = onStart() }, enabled = canStart) {
                        Text("Start listening")
                    }
                } else {
                    TactileButton(onClick = onRequestMicrophone) { Text("Enable microphone") }
                }
                TactileTextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.semantics {
                        contentDescription = if (expanded) "Collapse hands-free settings and help"
                            else "Expand hands-free settings and help"
                        stateDescription = if (expanded) "Expanded" else "Collapsed"
                    },
                    playTapSound = false
                ) { Text(if (expanded) "Collapse details" else "Expand details") }
            }
            if (expanded) {
                (startError ?: state.message)?.let {
                    Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    "Start before locking the phone. Ordinary wake listening uses the phone microphone, preserving Bluetooth music quality. Optional pocket handling can switch to the headset microphone for standalone notes while media is quiet. After waking outside that mode, a connected Bluetooth microphone is used for the command when available; otherwise the phone microphone continues. " +
                        "Say any wake phrase below, wait for the beep to finish, then promptly say “Record” or “Take notes”. Finish the command within the 15-second listening window."
                )
                Text(VoiceWakeAddress.entries.joinToString(" · ") { it.displayName }, fontWeight = FontWeight.SemiBold)
                Text("Notes, Nodes, Nuts, Nots, Note and Nudes work with each phrase. Panda also accepts Ponda, Pound and Pan; Tik-Tik also accepts Tick-Tick and Tic-Tic spellings. Rider also accepts Raider, Ridar, Radar, Wider, Writer, Write at, Right at, Right or and Write or.",
                    style = MaterialTheme.typography.bodySmall)
                Text("For example, say “Rider Notes”, wait for the beep, then “Take notes”. Take, Talk, Cake, Bake, Make, Wake, Lake or Rate followed by any of the six Notes words means Record. These phrases work after an accepted wake or in a full addressed command; on their own they do not wake idle listening or end a recording.",
                    style = MaterialTheme.typography.bodySmall)
                Text("After the beep, Play also accepts Start, Star, Resume, Presume, Continue, Clay, Pray or Prey. These commands resume available paused media from where the player paused it; they do not restart the item. Pause also accepts Wait, Weight, Way, Eight, Ate, Bus, Bose, Boss, Browse or Puss. An unclear ordinary command gets one repeat prompt; say just the command again within the next 15-second window.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Stop also accepts Top. Either pauses media when no recording is active. During recording, Stop or Top ends and saves the note; Top recording works too. Nodes remains accepted in place of Notes in the wake phrase.",
                    style = MaterialTheme.typography.bodySmall)
                Text("After the wake beep, say Sound up or Volume up, or Sound down or Volume down. Each changes the media level by 10 percentage points, rounded to a supported volume step. After a successful command, media that was playing keeps playing or resumes after the confirmation; media that was already paused stays paused. With no available media, the app announces No media.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Keep saying Sound or Volume normally. The complete phrase also works if Down is recognized as Don, Done or Den, or Sound as Song. For example, Song don and Volume done both mean volume down. A direction on its own, extra words or a volume phrase during the Back number question does not change volume.",
                    style = MaterialTheme.typography.bodySmall)
                Text("To end hands-free without touching the phone, say any wake phrase, wait for the beep, then say Exit. During hands-free recording, a complete phrase such as “Panda Notes Exit” works too. The note saves and announces ended before the closing confirmation and hands-free exit.",
                    style = MaterialTheme.typography.bodySmall)
                Text("For ordinary hands-free commands, another unclear answer or a timeout plays “Wake-up suspended”, except for a silent Back number answer described below. Wait 5 seconds after the suspension announcement before a new wake phrase. All command attempts, prompts and a Back follow-up share a 60-second limit from the wake; hands-free mode stays on.",
                    style = MaterialTheme.typography.bodySmall)
                Text("For rewind, say “Panda Back” or say “Back” after the wake beep. The app asks “How many seconds?” Then say 10, 20, 30, 40, 50 or 60 within 15 seconds, without another wake phrase. If you stay silent until that answer window ends, Back uses the normal 10 seconds.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Rewind, Bag and Pack also mean Back. For example, “Panda Bag 40” or “Pack forty” after the wake beep requests 40 seconds. Near the start, rewind stops at zero. Media that was playing resumes after rewind; media that was already paused stays paused. If the media app cannot confirm the requested jump, Rider Notes reports it instead of substituting a different interval.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Say the normal number or Exit; the app accepts recognition variants for these commands. Number variants only work in a Back/Rewind command or when answering its number question.",
                    style = MaterialTheme.typography.bodySmall)
                Text("During ordinary listening, an unclear number gets one repeat prompt. An unclear or invalid spoken amount is not replaced with 10 seconds; another unclear answer or an expired retry suspends the command. The question and answer still share the original 60-second wake limit, so less than 15 seconds may remain. Say Exit instead of a number to cancel Back and end hands-free.",
                    style = MaterialTheme.typography.bodySmall)
                Text("You can also say “Panda Back 20” or, after the wake beep, “Back 20” as one phrase. The shortcut works with Chit-Chat, Tik-Tik, Hey and Rider too. The word “seconds” is optional.",
                    style = MaterialTheme.typography.bodySmall)
                Text("To finish a voice recording, say your wake phrase, wait for the beep to finish, then say Stop, End, Pause, Play, Volume up/down, Sound up/down or Back with an optional number. Speak promptly and finish within the 15-second window. “Pan Notes End” also works as one phrase.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Repeating the wake phrase while a recording command is pending does not restart its window or beep again. If you stay silent through a Back number answer window in media mode, the note saves, announces ended, rewinds 10 seconds and plays. Other expired command windows play “Wake-up suspended”; the recording continues under its own silence and six-minute timers.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Hands-free recordings save and end after 15 seconds without detected speech. Nearby voices or TV speech may still count as speech. The silence check pauses while the app speaks or listens for a command.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Around 5 minutes 30 seconds, after any current command finishes, the app asks whether to continue and beeps. Say Yes to renew the six-minute timer. An unclear answer gets one repeat prompt, then the app listens quietly for Yes, No or Stop until the original deadline. Exit also saves the note and ends hands-free. Silence or another unclear answer never extends the deadline; without a clear Yes, the note saves and ends. Opening Rider Notes shows the red Stop and save control.",
                    style = MaterialTheme.typography.bodySmall)
                Text("The note saves and “Recording ended” plays first. In media mode, Stop, Top or End keeps normal media resume, Pause leaves it paused, Play plays the linked item, and Back rewinds it then plays. After Volume up/down succeeds, linked media that was playing before the note resumes; media that was already paused stays paused. Individual recordings normally end without controlling media. A standalone note started in Bluetooth pocket mode also permits Play to resume available media; if Play was requested in pocket mode, hands-free ends alongside it.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Bluetooth buttons and voice keep separate control. Voice listening pauses during a button recording and resumes when it finishes. Stop and save remains available on screen.",
                    style = MaterialTheme.typography.bodySmall)
                Text(
                    "Listening ends automatically after 6 hours or when you reopen Rider Notes. " +
                        "Below 15% battery, listening is allowed while connected to power; unplugging ends it. Exactly 15% remains allowed. " +
                        "One reminder plays after 30 minutes, once any active command or recording finishes."
                )
                Text("Connected power permits listening even if charging is temporarily paused. A phone restart ends hands-free; tap Start hands-free listening again afterward.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Wake listening keeps the microphone active and uses a local keyword detector. Battery use depends on your phone and microphone route.",
                    style = MaterialTheme.typography.bodySmall)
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
                Text("Supported earphones only, on Android 13 or later. Signal strength estimates the wireless link; it cannot measure whether the phone can hear you. If Android or the earphones do not provide a reading, the status says unavailable. No Bluetooth scanning is used.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Pauses and announces at ${HandsFreeBluetoothSignalPolicy.WEAK_DBM} dBm or lower; resumes at ${HandsFreeBluetoothSignalPolicy.RECOVER_DBM} dBm or higher. Each needs ${HandsFreeBluetoothSignalPolicy.REQUIRED_SAMPLES} fresh readings, requested about 5 seconds apart. Media playback continues and the original 6-hour timer keeps running.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Enable this option before starting. The active hands-free status shows a dBm reading or explains why the signal is unavailable. The last Bluetooth and pocket status stays here after listening ends.",
                    style = MaterialTheme.typography.bodySmall)
                state.lastAvailabilityDetails?.let { details ->
                    Text("Last Bluetooth / pocket status", fontWeight = FontWeight.SemiBold)
                    Text(details, style = MaterialTheme.typography.bodySmall)
                    Text("From the previous listening session. Start listening for a fresh reading.",
                        style = MaterialTheme.typography.bodySmall)
                }
                bluetoothPermissionMessage?.let { Text(it, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall) }
                ToggleChoice("Handle hands-free when the phone is in a pocket", options.exitInPocket) { enabled ->
                    options = options.copy(exitInPocket = enabled)
                    WakeListeningPreferences.write(context, options)
                }
                Text("Uses the proximity and light sensors while the screen is off. A covered phone can also look like a pocket. Darkness alone does not end hands-free. Missing sensors are shown as unavailable.",
                    style = MaterialTheme.typography.bodySmall)
                Text("With a selected Bluetooth headset and no media for more than 3 seconds, pocket mode listens through the headset microphone for standalone notes. Taking the phone out switches wake listening back to the phone microphone. Both use the same 6-hour session.",
                    style = MaterialTheme.typography.bodySmall)
                Text("In Bluetooth pocket mode, Play/Resume/Continue resumes available media and ends hands-free. Media starting also ends this mode. Calls end hands-free in every mode; start listening again manually afterward. With recent media or no usable Bluetooth microphone, pocket detection announces and ends the session.",
                    style = MaterialTheme.typography.bodySmall)
                ToggleChoice("Noise and echo reduction (phone speaker)", options.echoCancelled) {
                    options = options.copy(echoCancelled = it)
                    WakeListeningPreferences.write(context, options)
                }
                Text("Reduces noise and playback echo in the listening microphone using filters supported by your phone. Available filters appear in diagnostics. Bluetooth and headphones bypass these speaker filters. Restart hands-free listening after changing this option.",
                    style = MaterialTheme.typography.bodySmall)
                ToggleChoice("Higher wake and Stop sensitivity (more false matches possible)", options.highSensitivity) {
                    options = options.copy(highSensitivity = it)
                    WakeListeningPreferences.write(context, options)
                }
                Text("For a quiet-room test, leave noise and echo reduction off. Enable it when testing against phone-speaker playback and compare the sound and wake response. Filtering varies by phone; listening continues if a filter is unavailable. Standard keyword threshold: 0.25; high sensitivity: 0.15.", style = MaterialTheme.typography.bodySmall)
                if (state.diagnostics != null || state.lastWakePhrase != null || state.lastCommand != null ||
                    state.lastMediaCommandDiagnostic != null) {
                    Text("Last hands-free diagnostics", fontWeight = FontWeight.SemiBold)
                    HandsFreeRecognitionSummary(state)
                    TactileTextButton(onClick = { showDiagnostics = !showDiagnostics }, playTapSound = false) {
                        Text(if (showDiagnostics) "Hide last diagnostics" else "Show last diagnostics")
                    }
                    if (showDiagnostics) {
                        HandsFreeMediaCommandDiagnostic(state)
                        state.diagnostics?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    Text("The last recognized words remain here after automatic exit. Starting a new session clears them.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HandsFreeListeningBanner(state: HandsFreeSession.State, onEnd: () -> Unit) {
    if (!state.isActive) return

    // A new session starts compact; message and diagnostic updates never reopen it.
    var expanded by rememberSaveable(state.startedAtElapsedMs) { mutableStateOf(false) }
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
                    maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TactileTextButton(
                    onClick = onEnd,
                    colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
                    playTapSound = false
                ) { Text("End listening") }
                TactileTextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.semantics {
                        contentDescription = if (expanded) "Collapse hands-free status and diagnostics"
                            else "Expand hands-free status and diagnostics"
                        stateDescription = if (expanded) "Expanded" else "Collapsed"
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
                    playTapSound = false
                ) { Text(if (expanded) "Collapse details" else "Expand details") }
            }
            if (expanded) {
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
                Text("Wake and recording Stop: local keywords · commands: local speech, then Scrib fallback")
                Text("Status: " + (state.message ?: "Starting"))
                Text("Auto-exit after 6 hours, when you reopen Rider Notes, below 15% battery while unplugged, or for a call. Pocket handling, when enabled, allows Bluetooth standalone notes only while media remains quiet.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun HandsFreeRecognitionSummary(state: HandsFreeSession.State) {
    Text("Last wake words: " + (state.lastWakePhrase ?: "None detected"))
    Text("Last command words: " + (state.lastCommand ?: "None decoded"))
    state.lastCommandEngine?.let { Text("Command engine: $it") }
    state.lastCommandDecodeMs?.let { Text("Final decode after speech capture: $it ms") }
    state.lastVoiceStopSource?.let { Text("Last voice stop: $it") }
}

@Composable
private fun HandsFreeMediaCommandDiagnostic(state: HandsFreeSession.State) {
    state.lastMediaCommandDiagnostic?.let {
        Text("Last media command", fontWeight = FontWeight.SemiBold)
        Text(it, style = MaterialTheme.typography.bodySmall)
    }
}

