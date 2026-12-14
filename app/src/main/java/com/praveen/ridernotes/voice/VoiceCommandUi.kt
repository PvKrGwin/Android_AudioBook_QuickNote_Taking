package com.praveen.ridernotes.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.praveen.ridernotes.appearance.TactileButton
import com.praveen.ridernotes.appearance.TactileTextButton
import com.praveen.ridernotes.appearance.ToggleChoice
import com.praveen.ridernotes.appearance.RecordingStopControl
import com.praveen.ridernotes.recording.ControlOperation
import com.praveen.ridernotes.recording.ControlOwnership
import com.praveen.ridernotes.recording.ControlPhase

@Composable
internal fun VoiceCommandSettings(
    available: Boolean,
    onOpenEnabled: Boolean,
    microphoneEnabled: Boolean,
    canListen: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onListen: () -> Unit,
    onRequestMicrophone: () -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Voice commands", fontWeight = FontWeight.Bold)
            if (available) {
                ToggleChoice("Listen briefly when Rider Notes opens", onOpenEnabled, onOpenChange)
                Text("With the phone unlocked, say “Hey Google, open Rider Notes” to start listening.")
                Text("For spoken opening and closing prompts, you can also say “Hey Google, open Rider Notes Voice.”")
                Text("Wake phrases: ${VoiceWakeAddress.entries.joinToString(" · ") { it.displayName }}. Say one before Pause, Play, Record, Stop, End or Exit.")
                Text("Notes, Nodes, Nuts, Nots, Note and Nudes work with every wake family. Panda also accepts Ponda, Pound and Pan. Rider also accepts Raider, Ridar, Radar, Wider, Writer, Write at, Right at, Right or and Write or.")
                Text("To record in this voice-command screen, say “Rider Notes Take notes”. In hands-free mode, say “Rider Notes”, wait for the beep, then “Take notes”. Take, Talk, Cake, Bake, Make, Wake, Lake or Rate followed by any of the six Notes words means Record. These phrases do not wake idle listening on their own or end an active recording.")
                Text("Play also accepts Start, Star, Resume, Presume, Continue, Clay, Pray or Prey after a wake phrase.")
                Text("Play and its alternatives resume available paused media from where the player paused it. They do not restart the item or change its playback position.")
                Text("Pause also accepts Wait, Weight, Way, Eight, Ate, Bus, Bose, Boss, Browse or Puss. Stop also accepts Top: it pauses media when no recording is active; during recording it ends and saves the note.")
                Text("After the wake beep, say Sound up or Volume up, or Sound down or Volume down. Each changes media volume by 10 percentage points, rounded to a supported step. After a successful command, media that was playing keeps playing or resumes after the confirmation; media that was already paused stays paused. Unavailable media gets the No media response.")
                Text("Keep saying Sound or Volume normally. If Down is recognized as Don, Done or Den, the complete volume command still works. Song is also accepted when Sound is misheard, including Song up and Song down. Extra words or a direction on its own do not change the volume.")
                Text("Exit ends voice listening with a closing confirmation. In hands-free mode, say your wake phrase, wait for the beep, then say Exit. An active voice note is saved before listening ends; Exit also works when answering the Back number or recording continuation question.")
                Text("Say “Back” after the wake beep, or “Panda Back”. After “How many seconds?”, say 10, 20, 30, 40, 50 or 60 within 15 seconds, without another wake phrase. “Panda Back 20” also works as one phrase. The same shortcut works with Chit-Chat, Tik-Tik, Hey and Rider; “seconds” is optional.")
                Text("If you stay silent until the number answer window ends, Back uses the normal 10 seconds. An unclear or invalid spoken amount is not replaced with 10. During ordinary hands-free listening, the question and answer share the 60-second wake limit, so less than 15 seconds may remain. Say Exit to cancel Back and end voice listening.")
                Text("Rewind, Bag and Pack also mean Back, including “Panda Bag 40” or “Pack forty” after the wake beep. Rewind stops at zero near the start. Media that was playing resumes after rewind; media that was already paused stays paused. If the media app cannot confirm the requested jump, Rider Notes reports it instead of using a different interval.")
                Text("During a voice recording, say your wake phrase, wait for the beep to finish, then promptly say Stop, End, Pause, Play, Volume up/down, Sound up/down or Back with an optional number. Finish within the 15-second command window. “Panda Notes End” also works as one phrase. A warning sounds at 36 seconds.")
                Text("The note saves and “Recording ended” plays first. In media mode, Stop, Top or End keeps normal media resume, Pause leaves it paused, Play plays the linked item, and Back rewinds it then plays. After Volume up/down succeeds, linked media that was playing before the note resumes; media that was already paused stays paused. An individual recording simply ends without controlling media.")
                Text("Hands-free notes also save and end after 15 seconds without detected speech. Near the six-minute limit, wait for the continuation question and beep, then say Yes to keep recording.")
                if (microphoneEnabled) {
                    TactileButton(onClick = onListen, enabled = canListen) { Text("Listen for a command") }
                } else {
                    TactileButton(onClick = onRequestMicrophone) { Text("Enable microphone") }
                }
            } else {
                Text("This phone has no on-device speech recognizer available. You can still record with the Rider Record tile.")
                if (onOpenEnabled) {
                    ToggleChoice("Listen briefly when Rider Notes opens", true, onOpenChange)
                }
            }
        }
    }
}

@Composable
internal fun VoiceCommandStatus(
    listening: Boolean,
    recording: Boolean,
    message: String?,
    onCancel: () -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit
) {
    val control by ControlOwnership.state.collectAsState()
    if (!listening && !recording && message == null) return
    if (recording && control.operation == ControlOperation.RECORDING) {
        when (control.phase) {
            ControlPhase.PREPARING, ControlPhase.ACTIVE -> RecordingStopControl(
                recordingInProgress = control.phase == ControlPhase.ACTIVE,
                onStop = onStop
            )
            ControlPhase.FINISHING -> Text(
                "Saving recording…",
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            else -> Unit
        }
        return
    }
    if (!listening && message == null) return
    val label = when {
        listening -> message?.takeIf { it.isNotBlank() } ?: "Listening · say your wake phrase + Record"
        else -> message.orEmpty()
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        when {
            listening -> TactileTextButton(onClick = onCancel, playTapSound = false) { Text("Cancel") }
            else -> TactileTextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

