# Hands-free voice controls

For idle wake detection and post-chime commands, see the
[M17.3 setup, recognition changes and test plan](hands-free-m17-3.md).
Those sections supersede earlier timing and decoder notes below.

Bluetooth, voice and manual commands use independent input state and one exclusive
operation owner. See [Independent control state machines](control-state-machines.md)
for the ownership, suspend/resume and manual Stop behavior.

Home uses the **Hands-free listening** card for voice setup. The older **Voice
commands** card and its Hey Google instructions have been removed. On app entry,
the retired listen-on-open preference is cleared and the old voice launcher alias
is disabled, including for upgrades that previously enabled it. The shared
recording controls and the current hands-free recognition paths remain available.

## Phone wake microphone, Bluetooth pocket listening and signal suspension

Ordinary idle wake detection requests and verifies the **built-in phone microphone**.
It does not retain a Bluetooth communication request while waiting. After an
accepted wake, command capture can request the headset microphone before its beep.
Bluetooth connection is bounded to three seconds, then phone fallback gets its
own three-second bound. Completion/cancellation releases the temporary route before
final media feedback or restoration. Retry and Back-amount prompts reacquire it
without resetting the overall wake-turn deadline. Inline `Back 20` keeps the full
phrase on the phone microphone. Actual note recording has its separate handoff.

Idle and command capture always use `VOICE_RECOGNITION`, including with **Noise
and echo reduction (phone speaker)** enabled. The option requests supported
`AcousticEchoCanceler` and `NoiseSuppressor` effects independently on that
`AudioRecord` session. It no longer selects the vendor's `VOICE_COMMUNICATION`
capture preset. Idle phone-microphone capture does not change `AudioManager.mode`,
media volume or playback focus to obtain these filters. Existing brief command
feedback/ducking after an accepted wake is separate.

Each effect must be available, create successfully, provide control, return a
successful enable status and report enabled. Rejected effects are released;
unsupported effects leave ordinary recognition capture available. Diagnostics
sample enabled/control state after recording starts. An enabled report is not
proof of effective cancellation of another app's media on a particular phone.
If native capture cannot start after attaching a filter, the recorder and effects
are released and capture retries once without explicit filters. That fallback
stays in effect across native input rebuilds for this capture. Unfiltered native,
permission and route-selection failures retain their normal failure handling.
No fallback selects the communication preset.

Bluetooth/headphone playback and Bluetooth pocket wake capture bypass these
speaker filters. Native input can be rebuilt after a headset connection change
without creating a new hands-free session or resetting the fallback allowance.
The saved `echo_cancelled` preference and its default remain unchanged. Restart
hands-free listening after changing the option.

Two independent options under **Hands-free listening → Show settings** default
off. Existing enabled or disabled choices are retained across an upgrade:

- **Pause when Bluetooth signal is weak.** Requires Android 13+, Nearby devices
  permission, and a selected Bluetooth device exposing a compatible LE connection.
  The system media route is checked; other apps can override their own audio route.
  RSSI measures the LE link, not distance, audibility, or A2DP/SCO sound quality.
  Two distinct readings at or below **-65 dBm** suspend wake listening; two readings
  at or above **-55 dBm** recover it. These replace the earlier -75/-65 dBm
  thresholds, making suspension more sensitive while retaining a 10 dB recovery
  gap. This is an engineering starting point, not a room-count or distance limit.
  Reads are requested every five seconds, so confirmation normally needs roughly
  5-10 seconds after crossing plus callback and announcement delay. An active
  command or recording can defer the announcement until that operation finishes.
  Media playback is restored after the brief announcement; the guard suspends
  hands-free listening. Invalid,
  missing, stale or future readings never establish weakness or recovery.
  Missing readings after an established weak condition retain a clearly labelled
  wait for recovery; a confirmed switch to phone audio also clears this condition.
  A temporary communication route or an out-of-range disconnection does not count
  as confirmed phone recovery. A connected headset's existing signal connection
  is retained through temporary route changes, with readings withheld until its
  route is confirmed again.
  Unsupported headsets show **signal unavailable** instead of an invented value.
  A detected audio device can still have unavailable signal strength: audio
  routing and the optional LE signal reader are separate. A signal-check timeout
  now says **Bluetooth audio device detected; signal strength unavailable (check
  timed out)**. This means the optional GATT connection did not complete within
  ten seconds; it does not establish that the audio headset disconnected or that
  the headset can never supply a reading. The timeout closes only that GATT
  client. Missing readings are not treated as a new weak-signal detection;
  an already-established weak-signal pause still waits for valid
  recovery evidence. These status-wording changes leave routing, microphone
  capture, commands, playback, thresholds, timeouts and retry limits unchanged.
  The option remains off by default and requires enabling before starting.
  The active hands-free status shows the dBm reading or unavailable reason.
  After listening ends, including when reopening the app, **Last Bluetooth /
  pocket status** under **Show diagnostics** retains the latest check details, including
  an unavailable speech status. This is the last session's snapshot, not a live
  reading; starting a new session clears it. Active suspension state still clears
  on exit. Changing thresholds adds no signal polling or Bluetooth scans.
- **Handle hands-free when the phone is in a pocket.** Requires proximity and
  light sensors. Screen off, proximity near and light at or below 5 lux for
  2.5 seconds establish the estimate. If the selected Bluetooth audio headset has
  a matching communication microphone and media has been quiet for **more than
  three seconds**, wake listening switches to that Bluetooth microphone.
  Taking the phone out switches idle wake listening back to the phone microphone;
  pocketing it again can switch back while quiet eligibility still holds. A covered
  phone can resemble a pocket; darkness alone never ends hands-free.
  Missing/failed sensors are unavailable.

In **Bluetooth pocket mode**, Record/Take notes always creates a standalone note,
including when a paused media item is available. The selected headset microphone
must actually supply routed audio; there is no silent fallback to the pocketed
phone microphone. **Play/Resume/Continue closes that microphone, resumes available
media, and ends hands-free**. The same choice during a standalone pocket recording
saves the note before resuming the selected available media. No-media feedback or
an unsuccessful Play with no playback leaves an otherwise eligible session active.

External media starting during Bluetooth pocket mode also ends the session and
releases the microphone; any note in progress is saved. Out-of-pocket phone wake
listening continues to allow media-linked note taking. Calls end hands-free in
every mode, release capture and save an active note without playing completion
cues over the call. A call ending never restarts hands-free automatically.

If the phone enters a pocket with active/recent/unverifiable media or no confirmed
Bluetooth microphone, the previous announce-and-exit behavior applies. An already
accepted operation finishes first. Once an exit is committed, uncovering the
phone cannot cancel it; start a new session manually. Weak-signal suspension is
independent and does not permit a pocket session whose media/headset checks failed.

Weak Bluetooth signal remains a **temporary suspension**. Monitoring stays active
while the wake microphone is closed, and listening resumes automatically after
signal recovery. The banner highlights suspension and the foreground notification
includes its reason. An installed offline English text-to-speech voice announces
weak-signal suspension/recovery and pocket exit once per transition. Speech
initialization and playback have a 12-second bound; visible status remains if
speech is unavailable. Announcements release focus and safely restore the same
previously playing media item when they paused it.

Microphone switches, weak-signal suspension, announcements and recovery retain the **original six-hour
elapsed deadline**. They never start a replacement session or extend that deadline.
Expired, ended, app-entry-invalidated or older sessions cannot be revived by
delayed callbacks. Pocket exit closes the session and its monitoring; uncovering
the phone or a later Bluetooth reading cannot resume it.

Bluetooth signal monitoring does not scan, pair, discover services or change audio routes.
It allows one ten-second GATT attempt per actual device disappearance/reappearance,
one RSSI request in flight, and a three-second read timeout. Devices which never
provided a valid reading get at most two attempts per session; proven devices can
retry after real reconnections. Unsupported devices are not reconnected endlessly.
Presence is checked for the exact selected headset address. A valid matching entry
remains usable when another output has an unknown type or a redacted Bluetooth
address. If the selected address is missing from an incomplete device list, its
presence remains unknown; only a complete list can establish disappearance.
Incomplete lists therefore cannot manufacture reconnect attempts or signal recovery.
Proximity debounce holds at most a five-second wake lock.

The audio-activity observer uses public playback and communication-mode callbacks
plus a 500 ms fallback while hands-free is active. With pocket handling disabled,
it only observes calls; device routing, media-session and quiet-period queries are
skipped. It does not open a second microphone or Bluetooth radio connection. A
selected address must match both the communication output and microphone; another
paired or nearby device cannot authorize pocket Bluetooth mode. Media/unknown
activity resets the continuous quiet interval. Finite, per-player cue tokens
identify Rider Notes' own navigation/voice prompts; only an explicitly bracketed
sub-second music-stream beep receives a music exception. Competing media, a
positively playing external media session or a detected call always wins. Cleanup
unregisters all audio/pocket/signal observers and cancels their polls and timers.

The existing Bluetooth screen-on/off chimes and button acknowledgement tones also
publish bounded own-cue windows. Screen chimes retain their one-second clips and
media-volume control but use navigation/sonification attributes, so locking or
unlocking the phone does not reset the media-quiet interval. Cancelling a cue
releases its window; a call or ended session cannot trigger a fallback sound.

Expected native microphone handoffs allow at most 15 seconds of missing selected
route evidence while the same headset's matching ports remain present. Verified
PCM ends this allowance early; observations never extend it. Actual device
removal, another selected Bluetooth address, media or calls cannot use this
allowance. This prevents a transient SCO-to-media-route gap during a recording
handoff from being mistaken for headset loss.

Platform references: [Bluetooth GATT RSSI](https://developer.android.com/reference/android/bluetooth/BluetoothGatt#readRemoteRssi()),
[system media routing](https://developer.android.com/reference/android/media/AudioManager#getAudioDevicesForAttributes(android.media.AudioAttributes)),
[proximity sensors](https://developer.android.com/develop/sensors-and-location/sensors/sensors_position).

## Compact controls

The hands-free setup card and active-listening banner start compact. Start
listening, Enable microphone and End listening remain available without expanding.
The action row wraps on narrow screens and at large font sizes, and the existing
tactile/gold-star button feedback remains.

After **Start listening**, the first working microphone triggers “Hands-free
mode enabled” once. Wait for the announcement to finish before saying the
wake phrase. Wake detection pauses during the prompt. Changing microphones,
resuming after a note or returning from a temporary suspension does not repeat
the announcement. Failed starts stay silent.

Tapping **End listening** on the in-app banner plays a short descending
two-note chime after the wake microphone closes. The app skips the chime
during calls, recordings or competing audio operations. The notification
action, spoken **Exit** and automatic stops retain their existing feedback.
Both new cues are bundled and respect the current output volume.

**Show commands** opens a concise command list, with **Hide commands** to collapse
it. The list includes wake phrases, recording and standalone recording, playback,
volume, rewind and its supported amounts, Exit, and answers to the recording
continuation prompt. Accepted recognition alternatives have their own collapsed
list. The former long behavioral help paragraphs are removed from the app UI.

**Show settings** opens the microphone, Bluetooth and pocket options in the setup
card. **Show diagnostics** separately opens the current or last-session status and
recognized words. Each section retains its own expanded state; status updates do
not reopen a closed section, and each new active session starts compact. Expanded
active-banner content has bounded scrolling so its action buttons stay reachable.
Expand/collapse controls expose their state to accessibility services.
Temporary suspension permits four reason lines and shows monitoring availability
without opening the diagnostic section.

An active voice recording has a separate, prominent red **Stop and save**
control near the top of the app, before cloud notices and outside these collapsed
cards. Returning to the app restores that control from the recorder's current
state even though idle hands-free listening ends on app entry. A slow glow and
light sweep highlight it while recording is active and the app is resumed;
preparing, saving, background and disabled-animation states do not run the glow.
The manual emergency Stop callback and existing tactile/star feedback remain.

## Recording silence and six-minute continuation

Hands-free notes save and end after **15 seconds without detected speech**.
This applies to individual and media-linked hands-free recordings. The silence
check uses the bundled Silero voice-activity model on the existing 16 kHz PCM
stream. It does not open a second microphone or send audio to a server. Sustained
speech confidence resets the timer; isolated confidence spikes do not.

The model classifies speech activity, not speaker identity. Ordinary non-speech
noise is less likely to keep a note open, but nearby people, television speech,
music vocals and difficult acoustic conditions can still affect the result.
This feature does not remove noise from the saved audio or identify the user's
voice separately from another speaker. If speech detection cannot initialize or
fails, automatic silence stopping is disabled for that note and diagnostics show
the problem; the normal recording deadline and manual Stop remain available.

App prompts, their acoustic tails and active command/continuation windows suspend
the silence check. Returning to ordinary recording gives a fresh 15-second grace
period. When silence ends a note, the normal save flow stops the microphone first,
then announces **“No speech detected”** and **“Recording ended.”**

Each hands-free recording initially has a six-minute elapsed-time deadline from
successful microphone startup. At **5 minutes 30 seconds**, the app requests a
continuation check, waiting for any current wake/Back command stage to finish
before it says
**“Recording is about to end. To continue recording, say yes after the beep.”**
A beep follows the question. A clear Yes before the current deadline renews the
timer for six minutes from the accepted answer and plays **“Recording continues.”**
No additional wake phrase is required for this answer.

The first nonblank unclear answer uses the existing repeat prompt once and
reopens only the remaining time before the same deadline. Blank results stay
silent and do not use that retry. After the retry, further unclear answers stay
silent while the app continues accepting clear Yes, No or Stop until the original
deadline. Neither another wake phrase nor a duplicate question request restarts
this stage. Noise, retries and the question itself do not extend the deadline.
No/Stop ends the note; without an accepted Yes by six minutes, the normal
stop-and-save flow ends capture and announces **“Recording ended.”**
Exit is also accepted in this answer window without another wake phrase. It
saves the note, plays the ended and closing confirmations, then ends hands-free.
The usual storage/failure feedback takes priority when applicable. A linked note
follows its normal media-resume behavior after completion; an individual note
simply finishes.

The deadline callback carries the exact recording lease. Stop, failure and
cleanup cancel it, and an older timer cannot stop a replacement recording.
The recording timers are independent of the six-hour idle-listening session and
remain active after app entry. Bluetooth/manual and topic recording retain their
own timer behavior.

## Automatic session exit

Hands-free listening ends at the earlier of these events:

- **Six hours after Start hands-free listening.** This uses elapsed time from
  that session's start. Commands, recordings and temporary suspension for
  Bluetooth/manual control or weak signal do not restart the timer.
- **An ineligible pocket state, when pocket handling is enabled.** Active/recent
  media or no usable Bluetooth microphone follows the announce-and-exit path.
  A quiet selected Bluetooth headset instead allows standalone pocket notes.
  Media starting (including a successful Play command) ends Bluetooth pocket mode.
- **A detected incoming or active call, including an exposed app call.** Capture
  is released, an active note is saved, and manual restart is required afterward.
- **Opening or returning to Rider Notes.** This includes returning from the
  launcher, recent apps or a link that brings the app to the foreground.
- **A reported battery level below 15% while unplugged.** Listening stops, or is
  refused when starting below that level without external power. Exactly 15%
  remains allowed. Connection to power permits hands-free below 15%, including
  when the charger temporarily pauses charging. Unplugging below 15% activates
  the normal low-battery safeguard; external power does not renew the six-hour timer.

Starting hands-free while Rider Notes is already open still works; it stays on
when you lock the phone or switch away. Screen rotation and UI redraws do not
count as reopening the app. A new listening session requires another deliberate
tap on Start hands-free listening.

The six-hour and app-entry exits end background command listening and prevent
it from restarting after a recording. An already accepted recording retains its
normal Stop/save behavior and ownership. Low-battery handling follows the
recording save/cleanup path. Manual End listening and call safeguards also remain
available. A phone restart ends the session; hands-free does not resume
automatically after boot. Open Rider Notes and start a new session when needed.

## End hands-free by voice

While listening for a wake, say any supported wake phrase, wait for its beep,
then say **Exit**. During hands-free recording, complete phrases such as
**Chit-Chat Notes Exit**, **Tik-Tik Notes Exit**, **Panda Notes Exit**,
**Hey Notes Exit** and **Rider Notes Exit** also work, with the same supported address variants.

- While waiting for a command, Exit ends hands-free with audible confirmation.
- During an active hands-free recording, Exit saves the note and announces
  recording ended, plays the closing confirmation, then ends hands-free listening.
- While answering **How many seconds?**, Exit cancels the pending Back request
  and ends hands-free without rewinding. An active hands-free note saves first.
- During the recording continuation question, Exit saves the note and ends
  hands-free without another wake phrase.

Exit ends the enabled listening session; a new session needs a deliberate Start.
For a media-linked recording, Exit uses the normal Stop-style media restoration.
It does not request a separate Play or Pause command.

## Listening, timing and battery

Say the command shortly after the wake beep finishes. The normal cue has an
80 ms acoustic tail before capture opens. If the fallback 300 ms tone is used,
capture opens 350 ms after that tone starts.
There is no need to wait several seconds. Each ordinary command attempt has a
15-second window after that tail, and both capture and recognition must complete
while the window is current. Speech starting near the deadline does not extend
it. An ordinary wake interaction also has an absolute **60-second limit** from
the accepted wake or short-Back shortcut, including its cues, retry and duration
follow-up. Any later attempt is shortened if less than 15 seconds remain.

Each ordinary command stage allows **one spoken unclear retry**. After that
prompt, say just the command again without another wake phrase. A second unclear
result, an attempt timeout or the absolute deadline plays **“Wake-up suspended”**
once, except for the silent Back amount default described below. Idle capture
then waits **five seconds after the suspension cue and its
acoustic tail** before accepting a new wake. Normal wake phrases and short-Back
shortcuts are ignored during that cooldown. Hands-free mode remains enabled.

An accepted Back command without an amount starts a number stage with its own
one-retry allowance. That stage still shares the original 60-second deadline;
its prompt or retry cannot create a new total budget. If the amount listening
window opens and stays silent until its deadline, Back uses the normal 10 seconds.
Recording-ending windows retain their separate 15-second timing. A silent Back
amount window saves the note, announces ended, rewinds 10 seconds and plays the
linked media. Other command-window expiry announces suspension and the note
continues under its own silence and six-minute recording rules. The
recording continuation question follows the fixed recording deadline described
above, rather than the ordinary command retry policy.

Idle capture transfers its exact input lease to the suspension announcement and
stays paused through speech and an 80 ms acoustic tail. Only the current input
interaction can claim it. Older window timers, accepted recording/playback
commands, cancellation, session exit and another owner cannot trigger or reopen
it. The absolute deadline also bounds time spent in cues and the Back follow-up.
The announcement uses the existing route-aware spoken feedback, with media
held/restored as appropriate. The bundled Alba-voice clip is about 1.49 seconds
and follows the spoken-prompt loudness profile below; it uses no runtime TTS.

Idle hands-free listening feeds microphone audio to the local keyword spotter,
with bounded audio buffering for the short Back shortcut. The full command
recognizer is initialized when the mic is ready but receives no idle audio; it
starts decoding only inside an accepted command window or after a complete
short-Back shortcut is accepted. An unclear command can use Scrib as a bounded
fallback. The five wake families and their pronunciation variants share one keyword
spotter, rather than starting a model for each name.

This still uses power: `HandsFreeMicrophone` continuously captures 16 kHz mono
audio, the keyword model runs on the CPU with one inference thread, and the
selected Bluetooth route or enabled echo cancellation/noise suppression can
remain active. No explicit app wake lock is held for idle hands-free capture.
An actual recording adds capture/file writing and a partial wake lock. A hands-free
recording also runs the small, local speech-activity model on that same stream. Its
bounded fallback may check isolated short utterances for a fully addressed
ending command even if local keyword matching missed the wake. That is separate
from idle wake listening; it is not continuous transcription of all dictation.

Battery drain has not been measured on the user's phone, so this implementation
does not establish a percentage-per-hour estimate or negligible drain. Listening
ends after six hours or app entry, and the battery safeguard stops/refuses it
below 15% only while unplugged. External power permits listening even when actual
charging is paused. An accepted recording still follows its save/cleanup path.

## Spoken addresses

Five wake families are enabled together: **Chit-Chat Notes**, **Tik-Tik Notes**,
**Panda Notes**, **Hey Notes** and **Rider Notes**. Each accepts `notes`, `nodes`,
`nuts`, `nots`, `note` or `nudes` as the final word. Chit-Chat accepts spaced and joined forms. Tik-Tik
also accepts spaced, hyphenated and joined combinations of `tik`, `tick` and
`tic`; Tik-Tok is deliberately not an alias. Panda also accepts **Ponda**,
**Pound** and **Pan**. Rider also accepts **Raider**, **Ridar**, **Radar**, **Wider**,
**Writer**, **Write at**, **Right at**, **Right or** and **Write or**. Every name variant uses the same six alternatives
for Notes. For example, **Rider Notes**, **Writer Nodes**, **Write at Nudes**
and **Right or Nuts** belong to the same active Rider wake family, as do
**Raider Note**, **Ridar Nots**, **Radar Nodes** and **Wider Notes**.

The same alternatives are generated for the local wake, recording Stop, command
and rewind keyword grammars. Each word is encoded against the actual model token
inventory during the build. Canonical paths are checked against the pinned
SentencePiece model before bounded alternate paths are added. Generated assets
contain the wake addresses, short Back paths and recording-ending labels. The
prior Ganesha and Hey Jarvis addresses remain inactive. Rider is an active family
with the same wake, command, Back, recording Stop and Exit behavior as the others.

The token paths were also checked with the pinned model's actual SentencePiece
tokenizer. In particular, NODES retains the canonical `▁NO DE S` path as well as
the alternative `▁NO D ES`; the build checks that the canonical path is present.
STOP's existing `▁ST O P` sequence, TOP's `▁TO P` sequence and PAN's `▁PA N`
sequence are canonical for this model. PAN also retains the valid alternate path
`▁P AN`. TOP uses the same addressed and armed recording-stop labels as STOP;
it is confined to the recording grammar and does not create an idle wake phrase.

In hands-free listening, say any address, wait for the beep, then say Record,
Play, Pause, Stop, Back, **Sound up**, **Sound down**, **Volume up**, **Volume down**
or Exit. **Start, Star, Resume, Presume, Continue, Clay, Pray and Prey** also mean
Play. A Play command resumes available paused media from the position retained
by its player; it does not seek to the beginning. **Top** also means Stop.
**Wait, Weight,
Way, Eight, Ate, Bus, Bose, Boss, Browse and Puss** also mean Pause inside
that window or as part of a complete addressed command; the ASR rendering `8`
is accepted for Eight. Stop and Top map to Pause when no recording is active.
During recording, both retain the recording-ending meaning. These aliases do not execute as
bare ambient commands while the app is waiting for a wake phrase. A full
addressed command is also accepted inside the wake window.

### Starting a recording with Take notes

**Take notes** also means Record. The accepted complete phrases combine one of
**Take, Talk, Cake, Bake, Make, Wake, Lake or Rate** with one of **Notes, Nodes,
Nuts, Nots, Note or Nudes**. For example, **Take note**, **Talk nodes** and
**Make notes** all request the normal Record action. These tolerate the listed
recognition variations; the phrase still needs both words.

For hands-free use, say **Rider Notes**, wait for the beep, then say **Take notes**.
The other wake families and their variants work in exactly the same sequence.
A foreground voice-command session can accept the full addressed phrase
**Rider Notes Take notes**; a complete addressed phrase is also accepted within
an already opened hands-free command window. **Writer Nudes Take notes** and
**Panda Nodes Make note** are other complete addressed examples.

These Record phrases on their own do not wake idle listening. They do not gain
permission from a short address such as **Rider Take notes**; the Notes word in
the address is required. They use the normal Record choice of linked media or an
individual note and do not replace **Record a standalone note**. They also do
not end or start another recording during an active note, answer a Back amount,
or replace the Yes/No/Exit replies to a continuation question.

### Ending a recording

During a voice recording, say the wake phrase, wait for its acknowledgement to
finish, then promptly say **Stop**, **End**, **Pause**, **Play**, **Sound up/down**,
**Volume up/down** or **Back** with an optional supported number.
**Stop recording**, **Top**, **Top recording**, **End recording**, the Play aliases
listed above and **Rewind** work too, as do the existing Pause pronunciation
aliases. A full phrase such as **Panda Notes Stop**, **Panda Nodes Top** or
**Pan Nuts End** is supported. A wake
phrase alone does not stop the recording. Bare commands outside the armed
recording command window cannot end it. **Exit** also ends an active hands-free
recording and then ends its hands-free session.

Every accepted ending command saves and ends the recording and plays the ended
announcement before any requested media action:

| Command after the wake beep | Media-linked recording | Individual recording |
| --- | --- | --- |
| Stop, Top or End | Save, announce ended, then keep the existing automatic media-resume behavior | Save and announce ended; no media action |
| Pause or any accepted Pause alias | Save, announce ended, then leave the linked media paused | Save and announce ended; no media action |
| Play, Start, Star, Resume, Presume, Continue, Clay, Pray or Prey | Save, announce ended, then play the original linked media item | Save and announce ended; no media action |
| Sound up/down or Volume up/down | Save, announce ended, then change the original linked media's volume; resume if it was playing before the note, otherwise keep it paused | Save and announce ended; no volume action |
| Back or Rewind without a number | Ask for seconds while recording; use the answer, or 10 seconds if the answer window stays silent, then save, announce ended, rewind and play | Save and announce ended immediately; no duration question or media action |
| Back 20, or another supported amount | Save, announce ended, rewind the linked item by that amount, then play | Save and announce ended; no media action |
| Exit during hands-free | Save, announce ended, close hands-free with confirmation, then normal Stop-style media restoration | Save, announce ended, then close hands-free with confirmation; no media action |

Back supports 10, 20, 30, 40, 50 and 60, with optional "seconds". The number can
be in the same short utterance as Back, or spoken after the **How many seconds?**
prompt. A bare Back asks before choosing an amount. If the amount listening
window opens and stays silent until its 15-second deadline, it uses the normal
10 seconds. A spoken invalid or unclear amount is not replaced with 10 seconds.
A media-linked recording continues during the duration question; its independent
six-minute limit still applies. After a valid answer or the silent default, the
note saves and announces ended before the linked media rewinds and plays.
An individual recording ends on Back without asking for an unused media duration.
During a recording's amount window, explicit Stop, Top or End can still finish the
note immediately; Exit saves it and ends hands-free. Pause aliases such as Eight
and volume commands are not treated as amounts.
A changed or unavailable original media item produces the
appropriate failure response; it does not select an unrelated item. Explicit
timed voice rewind requires the media app's absolute seek control and a confirmed
result; a generic player-defined rewind interval is never substituted.
Record, its **Take notes** phrase variants and RecordStandalone are not recording-ending commands.

## Wake acknowledgement and command decoding

Wake matching uses the local Sherpa-ONNX keyword spotter. A new native stream
is created when resetting between windows, so previously buffered cue/command
audio does not carry into the next wake attempt. The five families share one
spotter, with 24 active search paths and the existing sensitivity setting.

After a match, the capture reserves its existing input lease and plays a cue
using the current output route. Bluetooth communication capture uses
communication audio for the cue and fallback tone. A generation-bound watchdog
prevents a missing cue callback from leaving command capture closed indefinitely.
Diagnostics show the cue route and stream volume; the app does not change the
user's global volume setting.

The small local streaming recognizer is initialized on the microphone reader
when listening starts and receives audio only during command capture. It decodes
the command while it is being spoken. Only
after the full utterance endpoint is reached does the strict command parser
authorize Record, Stop, Play, Pause, Back or Exit. Partial words never execute actions.
Scrib receives the bounded utterance only if the local result is unclear or
the local recognizer is unavailable. Inline Back phrases replay their complete
retained audio through the same local-first path, including any number.

If the completed ordinary command is unclear and its stage has not used its
one retry, the spoken repeat prompt opens another command window of up to
15 seconds. Say just the command again; another wake phrase is not required.
The same input lease remains reserved through the prompt and retry, and a new
window generation discards late results from the previous attempt. The cue and
its short audio tail are excluded from recognition. A second unclear result or
a timeout after an attempted answer announces suspension, releases input
ownership after the cue, and
starts the five-second wake cooldown. The complete wake interaction remains
bounded by its original 60-second deadline even while a prompt plays. Accepted
Back-to-number follow-up gets a new stage allowance without resetting that
deadline. Silence throughout an opened amount window instead accepts the
10-second default once; an invalid spoken amount never becomes that default.
Session exit and call/battery guards can cancel the interaction as usual.

A disconnected microphone route or repeated empty reads has a bounded recovery:
try the phone microphone, then close with a visible error if no usable audio
returns. This prevents a permanently active-looking session with no PCM being
delivered. Recording ownership and the six-hour/app-open exit rules still apply.

## Short Back command

For rewind, **Panda Back** is a complete shortcut that omits Notes. The same form
works with Chit-Chat, Tik-Tik, Hey and Rider, including the Panda pronunciation
aliases Ponda, Pound and Pan and all listed Rider variants. **Bag** and **Pack** are also accepted in place of Back,
including after the wake beep and in a complete shortcut. Include the number in the command, or wait for the duration
question and then say only the number:

| Say | Result |
| --- | --- |
| Chit-Chat Back | Ask How many seconds?; use the answer, or 10 seconds after a silent answer window |
| Chit-Chat Back 20 | Rewind 20 seconds |
| Chit-Chat Back thirty | Rewind 30 seconds |
| Tik-Tik Back 20 | Rewind 20 seconds |
| Panda Back forty | Rewind 40 seconds |
| Panda Bag forty | Request the same 40-second rewind |
| Tik-Tik Pack 40 | Request the same 40-second rewind |
| Pan Back 20 | Rewind 20 seconds |
| Rider Back 20 | Rewind 20 seconds |
| Writer Bag forty | Request the same 40-second rewind |
| Hey Back | Ask How many seconds?; use the answer, or 10 seconds after a silent answer window |
| Chit-Chat Notes, then Back 20 after the wake beep | Rewind 20 seconds |
| Panda Notes, then Back after the wake beep, then twenty after the question | Rewind 20 seconds |

Supported amounts remain 10, 20, 30, 40, 50 and 60 seconds. Digits and their
spoken number words are accepted; the word seconds is optional. The usual full
addresses also accept Back, including Panda Nodes Back 20 and Tik-Tik Nuts
Back 20. Existing addressed Rewind commands continue to work. Bag and Pack use
the same number aliases and optional seconds. Without an amount, either asks
**How many seconds?**; when that question is already pending, repeating Bag or
Pack alone does not supply an amount. A number on its own is accepted only in
the pending-duration stage. Phrases such as **bag of nuts** or **pack forty
things** do not trigger commands.

Speak the normal number or **Exit**. The parser also accepts these deliberate
transcription tolerances; there is no need to change your pronunciation:

| Intended amount or command | Accepted alternative recognized text |
| --- | --- |
| Twenty / 20 | `twenny`, `twentie`, `twen tee`, `twen tea`, `plenty`, `twin tea`, `twin tee` |
| Thirty / 30 | `thirtee`, `thurty`, `thir tee`, `thir tea`, `thirsty`, `dirty` |
| Forty / 40 | `fourty`, `fortie`, `four tea`, `four tee`, `for tea`, `for tee`, `forest`, `forrest` |
| Fifty / 50 | `fitty`, `fiftie`, `fiftee`, `fif tea`, `fif tee` |
| Sixty / 60 | `sixtie`, `sixtee`, `six tea`, `six tee` |
| Exit | `ex it`, `eggs it`, `egg sit`, `eggsit`, `exsit`, `exist` |

Number variants match only a complete Back/Rewind amount or the answer to its
pending number question, with optional seconds. They do not act as standalone
ambient commands. Extra words such as `plenty of time`, `dirty road` or
`forest road` are rejected. Recognized `13`, `14`, `15`, `16` and their spelled-out forms
remain distinct from 30, 40, 50 and 60 and are rejected as unsupported amounts.
Exit variants must be a complete addressed command or an answer in an open
command window; longer phrases such as `I exist` do not count. For idle
hands-free, keep the wake phrase, beep, then Exit sequence described above.

The app holds the same input reservation through the spoken question and opens
a window of up to 15 seconds after the prompt and its acoustic tail. Say the
number without repeating the wake phrase. If that listening window stays silent
until its deadline, Back uses the existing **10-second default**. During ordinary
hands-free listening, the question, answer and any retry share the original
60-second wake deadline, so less than 15 seconds may remain for an answer.

An unclear spoken answer gets one repeat prompt of its own during ordinary
listening, even if the command stage already used a retry. Invalid or unrecognized
spoken amounts are not replaced with 10 seconds. A second unclear result or an
expired retry ends the interaction with **Wake-up suspended**, followed by the
five-second wake cooldown. Invalid or extra durations are rejected; Eight/8 is
not a supported amount and cannot become a Pause action inside this duration
stage. Exit cancels the pending Back without rewinding and ends hands-free.

The default only applies after the amount listening window actually opens.
It does not run if the question never reaches an open answer window, such as a
cue watchdog cancelling before input opens. It also does not run when the user
cancels or exits, or another operation takes ownership. It uses the same
confirmed timed-rewind path as a spoken amount; a stale result or timeout cannot
repeat the action.

The idle local detector recognizes each exact short Back address separately
from the normal Notes wake phrase. It retains the current utterance and waits
for its ending, including a following number, before interpreting the complete
shortcut locally or using Scrib as a fallback. It does not insert a wake beep or clear the phrase in
the middle. Only a complete addressed Back command can trigger this shortcut;
the short family name alone is not a general wake phrase. During recording,
use the full wake phrase, wait for the beep, then say Back and its number, or Back
alone followed by the number after the question.

For an ordinary rewind, media that was playing before the command resumes after
the rewind; media that was already paused stays paused. This also applies to the
silent 10-second default. During a media-linked recording, Back keeps its existing
ending sequence: save the note, announce ended, rewind the linked item, then play.

### Requested duration and media confirmation

For **Back 40**, Rider Notes prepares one absolute target 40 seconds before the
media position when the accepted action is prepared. A temporary pause is used
when supported; otherwise a playing target uses its reported position, speed
and update time. It does not measure from the earlier wake phrase: playback may have advanced
while you answered the number question. Near the beginning, the target is
limited to zero, so less than 40 seconds may remain to rewind.

The requested duration is not replaced with the media player's own rewind
step. If absolute seeking is unavailable, the request fails with media-action
feedback. After sending the target once, Rider Notes waits for a fresh reported
position before reporting success. The check has a two-second deadline, allows
one second of position tolerance and accounts for bounded forward playback
since dispatch. In hands-free mode, the numbered rewind cue follows confirmation;
a rewind limited to the beginning uses the generic cue. An unconfirmed seek reports failure without
sending repeated rewind commands. A media app may ignore or limit an external
seek; correct recognition of **40** alone does not prove that the media moved
40 seconds.

Android's [transport-control API](https://developer.android.com/reference/android/media/session/MediaController.TransportControls)
accepts an absolute millisecond position for `seekTo`; `rewind` has no duration
argument. The player's own on-screen skip gesture is a separate control.

## Media volume commands

Say a wake phrase, wait for the beep, then say **Sound up** or **Volume up** to
increase the media level, or **Sound down** or **Volume down** to decrease it.
Each command moves by **10 percentage points of the available volume range**,
rounded to a supported volume step and limited to the minimum or maximum. This
is a fixed portion of the range, not 10% of the current level. Coarse volume
controls move by at least one step, so the exact percentage can vary by device.

Keep saying the normal command. The shared parser accepts these bounded
transcription variations after an accepted wake:

| Intended words | Accepted recognized text |
| --- | --- |
| Down after Sound, Song or Volume | `down`, `don`, `done`, `den` |
| Sound in a complete up/down command | `sound`, `sounds`, `song`, `songs` |
| Volume in a complete up/down command | `volume`, `volumes` |
| Joined canonical words | `soundup`, `sounddown`, `volumeup`, `volumedown` |

For example, **Song don**, **Sound den** and **Volume done** all mean volume
down. Each form must be a complete command in the proper wake/command context.
A direction on its own, a longer phrase such as **song down the road**, and a
volume phrase during a Back amount or recording-continuation question do not
authorize a volume change. The parser does not guess a direction from a noun.

The regular foreground Android listener supplies the four canonical volume
phrases as optional recognition hints on Android 13 and later, outside a Back
amount question. The device's recognition service may ignore these hints. The
hands-free command decoder retains its existing configuration; these recognition
tolerances are handled by the shared command parser.

Volume works with playing or paused media. After a successful command, media
that was playing keeps playing or resumes after the confirmation; media that was
already paused stays paused. Volume does not seek. Without a usable media item,
the app gives the **No media** response and leaves volume unchanged. It checks
the original selected session and item before changing volume or reporting
success, and restores playback only on that same item.

Each accepted request writes the volume once and then waits briefly for readback;
confirmation never retries the write on another output. Physical route-change
detection uses the routing information Android and the player expose. Android
28–32 fallback queries identify connected outputs rather than the selected one,
and remote players can omit a route ID, so a switch between indistinguishable
outputs cannot always be detected. Session, item and command ownership checks
still apply.

Local playback uses the phone's media volume. A remote media session uses its
own adjustable absolute volume when available; fixed or relative-only remote
volume controls receive the unavailable-action response instead of changing
the phone's volume. A reported success requires a matching volume readback and
plays **Volume up** or **Volume down**. When already at the requested limit, the
app instead says **Volume is already at maximum** or **Volume is already at
minimum** and leaves the level unchanged.

During a hands-free media-linked recording, Volume up/down first saves the note
and announces ended, then adjusts the original linked media. After success, it
resumes media that was playing when the note started; media that was already
paused stays paused. During an individual recording,
the same command only saves and ends the note. Volume commands do not answer a
pending Back number question or the recording-continuation Yes/No question.

## Playback confirmation and prompt volume

Play, Start, Star, Resume, Presume, Continue, Clay, Pray and Prey all use the same
explicit Play action. Available paused media resumes from its retained position,
including after a previous Pause or after adjusting volume while paused. This
explicit request does not depend on whether the item was playing before an
earlier command, and it does not issue a seek, skip or restart. The player must
still expose an available media session; an unavailable item gets the normal
No media response. These command aliases do not answer a Back amount question
or the recording-continuation Yes/No question.

Play sends the request before speaking its success acknowledgement. The selected
media session must report `STATE_PLAYING` for at least 150 ms within five seconds.
Command dispatch, buffering and connecting alone do not count as playback.
The media gateway rechecks the operation lease, selected session and available
media identity on
each poll. A missing target, or a paused target with no identifiable media item,
gets the No media response. An unconfirmed start gets the action-unavailable
response rather than Playing.

The temporary cue focus is released before requesting Play. Once playback is
confirmed, the Playing cue does not request focus again; this avoids immediately
pausing media apps that do not duck for transient announcements. A volume change
does not deliberately pause playback. After a successful volume command, playback
that was paused for the recording or its confirmation resumes only if the
original media was playing. Other cues keep their existing
temporary pause and same-item restoration behavior, except timed rewind on a
seek-only player: if its media stayed playing, success and failure cues do not
take focus and cannot deliberately pause it for the announcement. An explicit
Pause still cancels any older pending automatic resume.

When a timed rewind temporarily pauses playing media, the command retains that
original playing state and restores the same item after the rewind and its cue.
An item that was already paused remains paused. Restoration checks still reject
a changed item, a cancelled command or an interrupted operation. Recording-ending
Back separately requests Play after the saved note's rewind succeeds.

The original 32 spoken prompts, including **media note taking mode started**, Playing,
Pause, Back, recording status, retry, battery/storage warnings and the new
**How many seconds?** and recording-continuation prompts, target -14.01 LUFS. The existing prompts
gain 2.95–4.00 LU over the previous assets. A 70 Hz high-pass filter removes low
rumble and a gentle 2 dB presence lift at 2.8 kHz emphasizes speech clarity.
Oversampled peak limiting keeps headroom. Measured outputs range from -14.05 to
-13.97 LUFS, with a maximum true peak of -1.14 dBTP and no clipped samples.
All original prompts retain their sample count, rate, channels and bit depth;
the Back question is 1.474 seconds long. These measurements are recorded in
[voice-prompt-levels.json](voice-prompt-levels.json).

The four new volume confirmations use the same local Alba voice and mastering
profile. They measure -14.03 to -14.01 LUFS, with true peaks at or below -1.20
dBTP and no clipped samples. Their generation details, measurements and hashes
are recorded separately in [voice-volume-prompts.json](voice-volume-prompts.json).

Service announcements use the active Bluetooth communication output when
present and preserve their ordinary media output otherwise. The recording
warning tones now follow the same active media/headset stream instead of the
separate alarm-volume setting. Announcements do not raise or restore a shared
volume setting. Explicit Sound up/down or Volume up/down commands change the
selected media volume.

The bundled assets are packaged directly by Android builds. Reproduce the
original speech set's normalization with [normalize_voice_prompts.py](../scripts/normalize_voice_prompts.py),
which requires FFmpeg and writes to a separate output directory. Its explicit
speech whitelist, fixed loudness target and manifest-verified processed hashes
prevent cumulative gain or equalization on repeat runs. A second processing pass
produced identical WAVs and manifest for the original speech set. Wake/stop beeps, Bluetooth melodies and
UI effects are outside the speech-normalization set.

## Recording wake acknowledgement and ending commands

Wake and recording Stop share `ChitChatWakePcm`, the local streaming Sherpa
keyword detector. Its target chooses either `chit_chat_wake.txt` or the separate
`chit_chat_stop.txt` recording grammar. The recording grammar includes wake,
addressed Stop/End/Top and bare Stop/End/Top paths. TOP shares the existing Stop
intent labels and has no separate action. `VoiceStopDetector` also uses
`CommandWindowPcm` for complete ending commands after the cue, and
`RecordingStopCommandGate` admits a bare command only after a wake. The keyword
spotter uses the same 24 active paths, keyword score 2.0, two trailing blanks,
and user sensitivity threshold as wake detection. All
audio comes from the existing recording PCM stream; the Stop listener opens no
additional microphone.

A recording wake waits for 500 ms of quiet before the beep, bounded by two
seconds, so a one-shot addressed Stop/End/Top can finish first. Resetting the spotter
after a keyword retains queued feature frames containing a following command.
Only `WAITING_WAKE` admits a new normal wake. Repeated wake detections while the
cue is pending or the command/amount window is open do not change its generation,
restart its deadline, clear its pending Back amount or play another beep.
Addressed Stop and commands already authorized by the open window remain valid.
The beep has the same output route and watchdog/fallback behavior as normal wake
acknowledgement. Recognition skips the cue and its short acoustic tail, then
opens a 15-second ending-command window. Full stream resets isolate the cue and
later windows. A silent amount-window timeout accepts the 10-second default as
a recording-ending command and invalidates late results. Other command timeouts
enter `SUSPENSION_CUE`, invalidate any pending Scrib request and clear old command
audio before the suspension speech is scheduled. KWS, command ASR and Scrib ignore
the announcement and its acoustic tail. Completion returns to waiting for a wake
while the recording continues.
A five-second guard also releases a missing suspension-cue completion, without
announcing again; expiry of the initial wake-beep guard stays silent. The spoken
cue has its own 4.5-second watchdog with a short fallback tone.
Recording lease, detector identity and wake generation fence every cue callback;
manual Stop, cleanup or a later accepted wake makes older callbacks ineffective.

Each PCM chunk is offered to the local detector first. A local Stop match
directly requests stop-and-save without waiting for Scrib. Within an armed
window, the local command recognizer also accepts Stop/End, Pause, Play, Back,
Sound up/down, Volume up/down and Exit after a full-utterance parse. It waits for
500 ms of quiet and rejects overlong
speech instead of executing a Back prefix before a following number. Record,
its **Take notes** phrase variants and unrelated dictation do not end the recording. If a short isolated
utterance is missed, the optional Scrib fallback uses the existing 0.48-second
silence boundary, followed by 600 ms of additional quiet audio for the local
detector to finish. This grace uses processed-audio time. A new utterance cancels
the queued candidate. When the local detector is unavailable, the grace is
bypassed. Only one bounded candidate or Scrib request may be pending, with a
three-second submission cooldown.

The fallback accepts complete addressed ending-command transcripts. A bare
command is eligible only when its audio began inside the armed recording command window
and the same window is still open when Scrib returns. A generation captured with
the utterance prevents pre-wake dictation, audio crossing different windows or a
late result from gaining permission from a later wake. Short bare commands use
a lower 100 ms speech minimum within that window; addressed candidates keep the
existing 350 ms minimum. A bounded pre-cue addressed candidate is retained, and
the app's cue audio is excluded from both detectors.

Closing the recording clears queued work and cancels the Scrib request. A single
atomic ending request prevents duplicate stop-and-save calls if both detectors
match. The recording itself continues normally while the wake cue plays.

An explicit media command is captured with the recording's original media item.
After saving and the recording-ended cue, a typed ownership transition replaces
the finishing recording lease with a fresh playback lease for the same voice
owner. There is no idle gap for another controller or delayed auto-resume to
enter, and stale recorder callbacks retain the old identity. Explicit Pause,
Play, Back or Volume up/down supersedes the older automatic resume. After a
successful volume change, the new playback operation restores the original
target only if it was playing when the recording started. Standalone recordings do not
make this media handoff. Ordinary Stop/End preserves the normal resume path.
Independent Bluetooth/manual ownership protections continue to apply.

## Diagnostics

Choose **Show diagnostics** in the banner to see **Last wake words**, **Last command words**, the command
engine, and final decode time after speech capture. Wake words come from the
matched keyword token path; command words come from the local recognizer or
Scrib, not from an invented canonical command label. The detailed panel retains
partial command text, microphone route, signal level, native frame progress,
cue route/volume and decoder status.

Expanded diagnostics also show **Last media command** for a timed rewind: the media
package, requested seconds, reported and estimated starting positions, fixed
target, observed position and playback state, timestamps, method and outcome.
This is retained separately from microphone updates, so the recognized amount
and the media app's reported result can be checked together after the command.
It also remains available under **Show diagnostics** after hands-free ends.

Ending a session, including reopening Rider Notes, keeps that last snapshot.
It is visible in **Show diagnostics → Last session diagnostics** below the Start control.
Starting a new session clears the previous snapshot. Decode time describes
finalization/fallback work after capture; it is not an end-to-end response-time
benchmark.

While recording, diagnostics show the local listener's decoded frame count,
threshold and microphone RMS separately from the Scrib fallback status. The
**Last voice stop** line records **Local keyword detector**, **Local command
decoder** or **Scrib fallback**
and remains visible after ordinary wake listening resumes. The event log also
records the winning detector.

Scrib remains the fallback for unclear commands and transcribes saved recordings.
Seeing transcription after a recording ends does not identify which detector
recognized the Stop command; the Last voice stop line does.

## Verification

Unit tests cover all accepted address forms, commands and rewind ranges; the
short Back shortcut and optional duration units; strict recording-ending parsing;
fallback grace, cancellation, availability, cooldown and closure. Shortcut
capture tests check that a following number stays in the same utterance and
that the prefix alone cannot trigger an action before the utterance ends.
Session tests check the exact six-hour boundary, time spent suspended, stale
session identity, immediate app-open invalidation, foreground return, explicit
open intents and configuration replacement. Recognition tests cover all five
families, all six Notes variants, bounded Rider and **Take notes** aliases,
strict Stop/Back behavior, microphone recovery,
window/cue completion fencing and retained diagnostic words. Additional tests
cover the one-retry allowance per ordinary stage, the shared 60-second wake
deadline, the five-second cooldown, same-lease command retries, bare ending-command
authorization, cue suppression, complete Back amounts and late recording callbacks.
Recording gate checks cover duplicate wake rejection, one spoken continuation
retry, silent blank/exhausted replies, continued acceptance of Yes/No/Stop and the
unchanged recording deadline. Volume admission tests cover wake generations,
pending Back amounts and the continuation question; media tests cover volume
steps, bounds, supported outputs and confirmation. The recording-to-playback ownership transition and
actual playback confirmation retain their fixed-deadline checks.
Timed rewind tests cover fixed targets, playing-position estimates, fresh versus
stale reports, near-start limits, wrong movement, one dispatch and expiry. Bag
and Pack tests retain the same address, recording-generation and amount-window
boundaries as Back.
The Android build validates generated keyword tokens and APK packaging.
Speaker-filter tests cover the existing speaker/headphone eligibility matrix,
one unfiltered start retry only after an attached filter, no retries for missing
effects or unfiltered failures, and retaining the exhausted allowance across
route changes. A new capture receives its own allowance.

On the phone, compare the same media clip at a fixed volume on the loudspeaker
with hands-free off, on with noise/echo reduction off, and on with it enabled.
Check output loudness/quality and wake recognition in each case. The microphone
diagnostic should retain `recognition source` and separately report AEC/NS as
enabled, unavailable or not enabled. Bluetooth/headphones should report bypassed
speaker filters. Vendor processing and acoustic cancellation still require this
device check; the API does not guarantee an effective echo reference for every
third-party player. A brief command cue may retain its usual playback ducking.

On-device recognition quality, route noise and response latency still require a
microphone test. Check Stop, Pause, Play and Back 20 after the recording wake
beep in both media-linked and standalone mode. Confirm that each note saves,
the ended cue comes first, and linked commands stay bound to the original item.
Pocket-origin standalone Play may instead resume an available paused item while
keeping the note standalone. Inspect the Last voice stop line afterward.
Also test ordinary Back with playing and paused media, both with an explicit
amount and with silence after the question. Confirm the silent case waits for
the amount window, uses 10 seconds once and preserves the earlier playing or
paused state. Verify that invalid spoken amounts, Exit and manual cancellation
do not trigger that default. During recording, check that silent Back saves and
announces ended before rewinding and playing the linked media.

With pocket handling enabled, test a quiet Bluetooth headset after more than
three seconds without media. Confirm pocket entry selects its microphone and
Record creates a standalone note even with a paused media item. Remove/reinsert
the phone and check phone/Bluetooth wake input changes without renewing the six-hour
deadline. Test Play both while idle and after a pocket note: save if needed, release
Bluetooth capture, resume media, and keep hands-free off afterward. No available
media should give feedback and keep an otherwise eligible pocket session active.
Start media externally or receive a call during pocket wake/recording and verify
capture releases and the note saves. Calls must also end out-of-pocket listening;
ordinary media must not. Check no-Bluetooth and active-media pocket entry still
announce and exit. Uncovering after an exit must never restart the session.
Separately check weak Bluetooth suspension and recovery within the same deadline.

See [Wake-engine review](wake-engine-review.md) for engine tradeoffs and the
remaining phone comparison procedure.
