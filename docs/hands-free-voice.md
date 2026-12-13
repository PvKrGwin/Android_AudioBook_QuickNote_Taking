# Chit-Chat Notes voice controls

Bluetooth, voice and manual commands use independent input state and one exclusive
operation owner. See [Independent control state machines](control-state-machines.md)
for the ownership, suspend/resume and manual Stop behavior.

## Automatic session exit

Hands-free listening ends at the earlier of these events:

- **Two hours after Start hands-free listening.** This uses elapsed time from
  that session's start. Commands, recordings and temporary suspension for
  Bluetooth/manual control do not restart the timer.
- **Opening or returning to Rider Notes.** This includes returning from the
  launcher, recent apps or a link that brings the app to the foreground.

Starting hands-free while Rider Notes is already open still works; it stays on
when you lock the phone or switch away. Screen rotation and UI redraws do not
count as reopening the app. A new listening session requires another deliberate
tap on Start hands-free listening.

Automatic exit ends background command listening and prevents it from restarting
after a recording. An already accepted recording retains its normal Stop/save
behavior and ownership. It is not discarded by the session exit. Manual End
listening and the existing call/battery safeguards also remain available.

## Spoken address

The displayed address is **Chit-Chat Notes**. Spaced `chit chat` and joined
`chitchat` spellings are accepted by the text parser. The last word can be
`notes`, `nodes`, `nuts`, `nots`, or `note`.

The same alternatives are generated for the local wake, recording Stop, command
and rewind keyword grammars. Each word is encoded against the actual model token
inventory during the build; the two words CHIT and CHAT keep separate word
boundaries. The prior Ganesha/Rider/Hey Jarvis addresses are not active commands.

The token paths were also checked with the pinned model's actual SentencePiece
tokenizer. In particular, NODES retains the canonical `▁NO DE S` path as well as
the alternative `▁NO D ES`; the build checks that the canonical path is present.
STOP's existing `▁ST O P` sequence is canonical for this model.

In hands-free listening, say the address, wait for the beep, then say Record,
Play, Pause or Back. A full addressed command is also accepted inside the wake
window. During a voice recording, say **Chit-Chat Notes Stop** directly; Nodes
and Nuts work here too. A bare Stop or the address on its own does not stop the
recording.

## Short Back command

For rewind, **Chit-Chat Back** is a complete shortcut that omits Notes. Say the
command and its optional number together:

| Say | Result |
| --- | --- |
| Chit-Chat Back | Rewind 10 seconds |
| Chit-Chat Back 20 | Rewind 20 seconds |
| Chit-Chat Back thirty | Rewind 30 seconds |
| Chit-Chat Notes, then Back 20 after the wake beep | Rewind 20 seconds |

Supported amounts remain 10, 20, 30, 40, 50 and 60 seconds. Digits and their
spoken number words are accepted; the word seconds is optional. The usual full
addresses also accept Back, including Chit-Chat Nodes Back 20 and Chit-Chat Nuts
Back 20. Existing addressed Rewind commands continue to work. A number on its
own is not a command, and an invalid or extra duration is rejected rather than
being reduced to the 10-second default.

The idle local detector recognizes the exact Chit-Chat Back shortcut separately
from the normal Notes wake phrase. It retains the current utterance and waits
for its ending, including a following number, before asking Scrib to interpret
the complete shortcut. It does not insert a wake beep or clear the phrase in
the middle. Only a complete addressed Back command can trigger this shortcut;
bare Chit-Chat is not a general wake phrase. Recording Stop keeps its separate
full addressed local grammar.

## Direct local recording Stop

Wake and recording Stop share `ChitChatWakePcm`, the local streaming Sherpa
keyword detector. Its target chooses either `chit_chat_wake.txt` or the full
addressed `chit_chat_stop.txt` grammar. The recording wrapper is one-shot and
uses the same 12 active paths, keyword score 2.0, two trailing blanks, and user
sensitivity threshold as wake detection. All audio comes from the existing
recording PCM stream; the Stop listener opens no additional microphone.

Each PCM chunk is offered to the local detector first. A local Stop match
directly requests stop-and-save without waiting for Scrib. If a short isolated
utterance is missed, the optional Scrib fallback uses the existing 0.48-second
silence boundary, followed by 600 ms of additional quiet audio for the local
detector to finish. This grace uses processed-audio time. A new utterance cancels
the queued candidate. When the local detector is unavailable, the grace is
bypassed. Only one bounded candidate or Scrib request may be pending, with a
three-second submission cooldown.

The fallback accepts only the complete addressed Stop transcript. Closing the
recording clears queued work and cancels the Scrib request. A single atomic
stop request prevents duplicate stop-and-save calls if both detectors match.

## Diagnostics

While recording, diagnostics show the local listener's decoded frame count,
threshold and microphone RMS separately from the Scrib fallback status. The
**Last voice stop** line records **Local keyword detector** or **Scrib fallback**
and remains visible after ordinary wake listening resumes. The event log also
records the winning detector.

Scrib still handles other commands after wake and transcribes saved recordings.
Seeing transcription after a recording ends does not identify which detector
recognized the Stop command; the Last voice stop line does.

## Verification

Unit tests cover all accepted address forms, commands and rewind ranges; the
short Back shortcut and optional duration units; strict recording Stop parsing;
fallback grace, cancellation, availability, cooldown and closure. Shortcut
capture tests check that a following number stays in the same utterance and
that the prefix alone cannot trigger an action before the utterance ends.
Session tests check the exact two-hour boundary, time spent suspended, stale
session identity, immediate app-open invalidation, foreground return, explicit
open intents and configuration replacement.
The Android build validates generated keyword tokens and APK packaging.
On-device recognition quality, route noise and response latency still require a
microphone test. A useful check is to record a short note, say Chit-Chat Nodes
Stop, then read the Last voice stop line after the note is saved.
