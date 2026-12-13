# Chit-Chat Notes voice controls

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
Play, Pause or Rewind. A full addressed command is also accepted inside the wake
window. During a voice recording, say **Chit-Chat Notes Stop** directly; Nodes
and Nuts work here too. A bare Stop or the address on its own does not stop the
recording.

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

Unit tests cover all accepted address forms, commands and rewind ranges; strict
recording Stop parsing; fallback grace, cancellation, availability, cooldown and
closure. The Android build validates generated keyword tokens and APK packaging.
On-device recognition quality, route noise and response latency still require a
microphone test. A useful check is to record a short note, say Chit-Chat Nodes
Stop, then read the Last voice stop line after the note is saved.
