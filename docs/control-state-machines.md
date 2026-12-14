# Independent control state machines

## Agreement implemented

Bluetooth buttons, hands-free voice and manual controls share one recorder and
one playback transaction at a time. They keep separate input state. The first
accepted input reserves an operation owner; another loop cannot start, stop,
extend or change playback inside that operation. Rejected input is discarded,
not queued for later execution. Microphone routing is independent: a voice-owned
recording can use a Bluetooth microphone and remain voice-owned.

Manual **Stop and save**, incoming-call interruption, low-storage handling,
battery rules and the existing recording deadline remain available. Recording,
metadata, transcription and cloud synchronization retain their existing jobs.

```mermaid
flowchart TD
  B["Bluetooth input state"] --> O["Operation owner and unique ID"]
  V["Voice input state"] --> O
  M["Manual controls"] --> O
  O --> R["Recorder lifecycle"]
  O --> P["Playback transaction"]
```

## Shared admission, separate loops

`ControlStateMachine` is a pure, synchronized operation arbiter. The process
wrapper `ControlOwnership` publishes its state to both loops and diagnostics.
Its state contains a UUID lease with the owner, operation kind, phase and a
revision. Owners are BLUETOOTH, HANDS_FREE and MANUAL; no lease means idle.

Each enabled loop has its own derived state: READY, OWNED or SUSPENDED. A disabled
loop is OFF. Passive wake listening does not reserve the operation indefinitely.
The first matched Bluetooth button DOWN reserves INPUT before any button cue or
800 ms gesture classification. An accepted voice wake or supported short-Back shortcut
reserves INPUT before its cue, audio focus or command decoding. A foreground
voice-listening session also owns its bounded command window.

A resolved command promotes its existing INPUT lease to RECORDING or PLAYBACK.
It keeps the same ID; it does not release and reacquire between recognition and
execution. This prevents another controller from entering the handoff gap.

| Current ownership | Bluetooth ordinary input | Voice ordinary input | Explicit manual Stop and save |
| --- | --- | --- | --- |
| Idle | May reserve INPUT | May reserve INPUT | No recording to stop |
| Bluetooth | Current gesture or owned recording only | Suspended; triggers discarded | Can stop the current recording |
| Voice | Consumed and discarded | Current command or owned recording only | Can stop the current recording |
| Manual | Suspended; triggers discarded | Suspended; triggers discarded | Can stop the current recording |
| Any owner finishing | Further ordinary actions discarded | Further ordinary actions discarded | Existing save/cleanup finishes once |

## Recording lifecycle

Recording ownership runs through these phases:

```mermaid
stateDiagram-v2
  [*] --> Accepted: reserve owner
  Accepted --> Preparing: start accepted
  Preparing --> Active: microphone started
  Accepted --> Finishing: cancel or fail
  Preparing --> Finishing: stop or fail
  Active --> Finishing: owner stop or safeguard
  Finishing --> [*]: save and cleanup complete
  Finishing --> Playback: saved + ended cue / explicit media command
  Playback --> [*]: media command and acknowledgement complete
```

A failed or cancelled reservation can also release directly before preparation.
The controller's public recording-busy indicators describe PREPARING, ACTIVE and
FINISHING. ACCEPTED is a reservation, so a pending cloud-version review can run
without being blocked by a recorder that has not started yet.

`RecordingController` distinguishes manual, Bluetooth and voice starts. Normal
Stop, Extend and warning-window Hold carry their requester and exact lease.
Recorder service intents carry the lease ID and owner, and service receipt
validates them again. A late stop for an earlier recording cannot stop a later
recording, even if both were started by Bluetooth.

The controller stores a deferred cloud start together with its original lease,
recording mode and assistant session identity. Only the explicit cloud-review
continuation resumes it. A later button or voice trigger cannot take over that
request. Cancelling its accepted recording reservation releases only that
reservation and restores its associated media context.

A voice-owned recording can finish with Stop/Top/End, Pause, Play or Back after its
accepted wake and acknowledgement. These commands first save the note and play
the recording-ended cue. For a media-linked note, Pause keeps the original item
paused, Play plays it, and Back rewinds it by the requested supported amount and
then plays. Stop/Top/End keeps the existing automatic resume path. A standalone
recording saves and announces ended without an explicit media command. During
hands-free recording, Exit also ends the enabled hands-free session after saving
and the recording-ended announcement.

For the explicit media actions, `RecordingController.completeForPlayback` calls
the typed `ControlOwnership.completeRecordingForPlayback` transition. Only the
current HANDS_FREE/RECORDING/FINISHING lease may enter it. The transition creates
a fresh PLAYBACK lease for the same owner without publishing idle state. Thus
another input cannot enter between note completion and playback, and callbacks
carrying the old recording lease cannot alter or release the new media action.
The saved note's original media identity is retained; a missing or changed item
cannot be replaced by an unrelated active player.

## Bluetooth input lifecycle

`BleButtonAccessibilityService` owns the current gesture reservation. It keeps
that ID across classification and acknowledgement. Record is promoted before
the delayed start, and the callback rechecks the ID before controller handoff.
Playback keeps ownership through its acknowledgement and media action.

A separate admission helper distinguishes a fresh press, continuation of the
same INPUT gesture, control of the same accepted Bluetooth recording, a pending
transaction and suspended input. During a foreign operation or FINISHING, the
service clears pending gesture classification, warning clicks, start callbacks
and cues. A warning-window single press retains the recording ID for its delayed
Stop. Extra clicks during an accepted transaction cannot become commands after
that transaction releases ownership.

Incoming-call gesture routing retains priority. A gesture classified for a call
cannot turn into an ordinary media or Record gesture if the call ends while it
is pending. Service interruption/destruction cancels only reservations still
owned by the input service; it cannot release a recording already adopted by the
recorder controller.

## Hands-free input lifecycle

`HandsFreeSession` preserves the user's enabled session separately from current
microphone activity. An external Bluetooth/manual recording suspends voice
input, discards pending recognition work and uses the existing microphone-close
handoff. It does not end the enabled session.

After recording cleanup releases ownership, the service opens wake listening
again if that same session is still enabled and call/battery guards permit it.
Choosing End listening while suspended prevents automatic restart. Playback
transactions similarly pause the other loop and return it to ready when done.

The enabled session has a fixed six-hour elapsed-time deadline. Owning a command,
recording, or waiting for another controller does not extend it. Returning Rider
Notes to the foreground also ends the session. Both exits disable future wake
listening without discarding an active recording. A stale timeout or end request
cannot end a newer session. Starting from the already open app and configuration
recreation do not count as a new foreground entry.

Below 15% battery, hands-free admission and continued listening require external
power. Exactly 15% remains allowed. A connected charger counts even when charging
is temporarily paused; unplugging below 15% activates the normal low-battery
stop/save path. Power connection does not extend the fixed session deadline.
The enabled session does not persist across a phone restart and does not resume
automatically after boot.

`ExitHandsFree` is accepted after any supported wake and its beep. Recording also
accepts a complete addressed Exit phrase. Idle input ends listening with audible
confirmation. An Exit owned by a hands-free recording completes that recording's
save and ended announcement, then its closing confirmation and listening exit.
A linked recording follows the normal Stop-style media restoration. Exit is also
accepted during the Back amount and recording-continuation reply stages. It does
not create another listening session when recording cleanup releases ownership.
The recorder latches accepted Exit against its exact lease before posting to the
main handler. If an already queued recording deadline saves first, completion
still observes Exit and ends listening. Rebinding or clearing a different
recording cannot consume that terminal request.

An accepted hands-free recording has its own six-minute elapsed-time deadline
from microphone startup, bound to that recording lease. Thirty seconds before
the deadline, a continuation request waits for the current command stage to finish;
its generation-fenced question and beep then open a Yes/No reply stage. Only an
accepted Yes before the deadline renews six minutes from that answer. Each
continuation question permits one spoken retry for a nonblank unclear answer;
its cue reopens only the remaining current budget. Blank results do not consume
that retry. After it is used, further unclear results remain silent and leave the
same window open for clear Yes, No or Stop until the original deadline. Duplicate
question requests cannot reset this budget. The timer remains active after app
entry or the six-hour session exit. No answer, No or Stop ends through normal
stop/save; capture stops before the completion cue.
Cleanup cancels the deadline; stale timers cannot stop or renew another recording.

The separate 15-second speech-inactivity gate is also tied to the recording lease.
It consumes confirmed local VAD speech state from the existing PCM stream, suspends
during prompts and armed command/continuation windows, and grants fresh grace on
return to ordinary recording. VAD failure disables this automatic-stop gate for
the current note rather than treating missing classifications as silence.
The manual emergency Stop stays visible near the app header, with a red glow only
during active foreground recording.

`HandsFreeCommandCapture` binds its command window, native wake and Scrib result
to the same lease and window generation. An ordinary wake interaction has an
absolute 60-second deadline from admission, covering cues, recognition, retries
and a Back duration follow-up. Each attempt has up to 15 seconds after its cue
tail, capped by that original deadline. Capture and recognition must both finish
within the window; starting speech does not extend it.

Each ordinary command stage permits one spoken unclear retry. The same
INPUT/ACCEPTED lease returns to capture after the repeat cue without an idle gap
or another wake phrase. The new window generation rejects stale results, but
does not reset the stage's retry count or the absolute deadline. A second unclear
result, an attempt timeout or the absolute deadline transfers the INPUT lease to
one suspension announcement, except for an eligible silent Back amount timeout
described below. The lease releases after its cue and acoustic tail;
a five-second cooldown then excludes both normal wake and inline-Back audio
before fresh wake admission resumes. The enabled session stays on.

Cancellation releases a capture-owned lease. An accepted command transfers its
lease to the service; closing capture after that transfer must not release an
active recording or playback operation. A late cue cannot reopen input once its
lease was released, promoted or replaced, and an old input timer cannot stop the
accepted operation.

A bare Back/Rewind creates a pending-duration request without seeking immediately.
Idle capture keeps the same INPUT lease through the **How many seconds?** cue
and opens a duration window of up to 15 seconds after the cue tail. That stage accepts
a supported amount (10, 20, 30, 40, 50 or 60), or Exit to cancel Back and end
hands-free; it does not interpret Eight/8 as the normal Pause alias. An accepted
transition to the number stage grants its own one-retry allowance, while keeping
the same original 60-second wake deadline.
If the amount listening window actually opens and no answer is attempted before
its deadline, the accepted Back request uses the existing 10-second default. The
same original 60-second wake deadline still bounds an ordinary hands-free amount
window. The timeout claims one terminal transition on the current lease and
generation, then dispatches the same timed Rewind command used for an explicit
amount. A late decoder result or another expiry cannot execute a second rewind.

An unclear or invalid spoken answer does not become the default amount. Its
unclear retry remains in the duration stage; a second unclear result or an
expired retry announces suspension. A question that never reaches an open amount
window, including a cue watchdog that cancels before input opens, does not
authorize a default seek. Cancellation, Exit and ownership replacement also
prevent it. Foreground voice input uses the same command intent and retains its
session lease during this follow-up; its amount window also lasts up to 15 seconds.
During a media-linked recording, the duration stage belongs to the existing
recording lease and wake generation. A silent amount-window timeout accepts the
default Rewind as an ending command: save the note, announce ended, rewind
10 seconds, then play the original linked media. Otherwise the note continues
until a complete ending command is accepted or its six-minute recording limit is
reached. For individual or topic-only recording, bare Back is normalized to Stop in the recording context
and ends/saves immediately, without an unused duration question.

The recording command gate admits a new normal wake only from `WAITING_WAKE`.
Duplicates during a pending cue or open command/amount window cannot create a
new generation, replay the cue or extend that window. Addressed Stop and armed
ending commands still work. Ordinary unrecognized recording-ending words stay
silent within their existing 15-second window; these recording stages do not use
the idle command retry/cooldown policy. Continuation answers instead use the
separate one-retry rule and fixed recording deadline described above.

Stop is parsed as its own intent. Idle/foreground playback dispatch maps it to
Pause; a recording-owned Stop continues through the normal recording end/save
path. Wait and its exact pronunciation aliases are Pause intents, so they also
retain the existing pause-after-save behavior for media-linked recordings.
The keyword detector, local command decoder, Scrib fallback and recorder failure
callback also check the captured recording identity.

The five active wake families are Chit-Chat, Tik-Tik, Panda, Hey and Rider. Every
family accepts Notes, Nodes, Nuts, Nots, Note or Nudes. Rider includes Raider,
Ridar, Radar, Wider, Writer, Write at, Right at, Right or and Write or; Pan remains
a Panda pronunciation.
The family-derived keyword labels share the same ownership and wake gates.

Take, Talk, Cake, Bake, Make, Wake, Lake or Rate followed by one of the six Notes
words maps to Record only after an accepted wake or as a complete addressed
command in an authorized input session. The exact phrase must retain both the
verb and note word. These phrases do not add ambient wake paths, use a short
Back address to authorize Record, end an active recording, or escape a pending
duration or continuation answer stage. RecordStandalone keeps its separate intent.

The wake families, recording-ending window, phonetic Pause aliases and Back [number] shortcut use the command
behavior in [the voice guide](hands-free-voice.md).
Ownership is decided by the control source, not by the recognized spelling,
recording file format or microphone device.

## Playback and delayed restoration

A voice playback transaction holds its lease through temporary media pause,
spoken acknowledgement, command execution and immediate cleanup. Bluetooth
playback and foreground/manual playback enter the same admission boundary.
The media gateway validates a supplied playback lease before applying an action.

Start, Star, Resume, Presume, Continue, Clay, Pray and Prey map to the same explicit
Play operation. An available paused media session may be resumed independently
of its earlier playing state; the command uses the player's retained position
without seeking or restarting. Top maps to Stop and uses the existing recording
Stop gate and labels. These aliases retain the same wake, command-window and
special-question admission rules as their canonical commands.

An ordinary Rewind retains the media state captured before its temporary pause
and acknowledgement. After the seek, media that was playing resumes, while media
that was already paused stays paused. Restoration remains bound to the original
session, media item and current lease; it must not start another item or revive a
cancelled command. This applies to explicit amounts and the silent 10-second
default alike.

A volume command similarly retains the original target's playing state through
its adjustment and confirmation. After success, previously playing media keeps
playing or resumes, while previously paused media stays paused. A command that
ends a media-linked recording uses the state captured when that recording
started; its temporary recording pause does not turn a playing item into an
originally paused target. Standalone recordings make no volume or playback
request.

Automatic restoration waits while any operation owns control. When ownership
returns to idle, the pending restoration is retried using the existing player,
media-item and call checks. A newer explicit playback operation supersedes an
older pending automatic resume, so that old work cannot undo a new Pause/Back
command. No unrelated media session is selected solely to satisfy a delayed
restore.

After an explicit recording-ending Pause, Play, Back or Volume command, automatic restoration
is superseded before the typed playback handoff. The playback acknowledgement
uses the captured original target, and Back requests Play only after rewind
succeeds. Volume restores that target after success only when it was originally
playing. The ordinary Play confirmation still waits for actual playback state.

## User-visible state

The hands-free banner shows when voice is waiting for another owner. Expanded
diagnostics identify Bluetooth buttons, Voice, Manual controls or None/ready.
The manual Stop and save action is a deliberate override for the current
recording, with its current lease attached. Ordinary Bluetooth and voice calls
cannot gain that override accidentally.

## Verification

The focused JVM checks cover exclusive first acceptance, promotion without an
ownership gap, the owner/action/phase matrix, finishing ownership, stale UUIDs,
failed-start release, independent enabled-loop state, listener ordering and
reentrant publication. Bluetooth admission checks cover the pending gesture,
foreign owner, stale recording and playback cases. Hands-free lifecycle checks
cover suspension, resumption and ending an enabled session while suspended.
Additional checks cover the finishing-recording to playback transition, rotated
operation identity and rejection of a stale recording lease after handoff.
Command-policy checks cover one unclear retry per stage, the absolute 60-second
wake deadline across Back follow-up, and the five-second wake cooldown. Recording
gate checks cover duplicate wake rejection, one continuation retry, silent blank
or exhausted replies, and timely Yes/No/Stop after that retry without deadline
renewal from noise. Session checks use the six-hour expiry boundary.
Existing command, duration, recording-ending fallback and recording-startup
tests remain in the Android unit-test run.

The Android build validates integration and APK packaging. Device checks still
need the real button remote, microphone and media app:

1. With both controls enabled, start a note by Bluetooth; voice Stop/Back should
   leave that note alone. Stop it by the owning button or manual Stop and save.
2. Start a note by voice; button presses should neither stop it nor change media.
   Stop it with the addressed voice Stop phrase or manual Stop and save.
3. Confirm voice listening resumes after a button/manual recording. End listening
   during suspension and confirm it stays off afterward.
4. Exercise a button gesture immediately before a wake phrase and the reverse.
   Only the accepted owner should execute; ignored input should never replay.
5. Confirm the current recording still saves through manual Stop and existing
   call, storage, battery and recording-deadline behavior.
6. During a media-linked voice note, wake and say Pause, Play or Back 20. The
   saved-note announcement must finish before the action on the original item.
   A pending old resume must not undo Pause, and Back must rewind before playing.
7. Repeat those ending commands during a standalone voice note. Each should
   save and announce ended without any media action.
8. With ordinary media playing, say Back and stay silent through the amount
   window. It should rewind 10 seconds once and resume that item. Repeat with
   initially paused media and confirm that it remains paused.
9. Repeat Back with an invalid spoken amount, Exit and manual cancellation.
   None should silently fall back to 10 seconds. An explicit valid amount should
   keep its requested duration and prevent a later default rewind.
10. During a media-linked recording, leave the Back amount unanswered. The
    note should save and announce ended before the 10-second rewind and Play.
