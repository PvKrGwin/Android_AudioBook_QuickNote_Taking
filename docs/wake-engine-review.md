# Wake-engine review and recognition changes

Reviewed 13 December 2026 for the four wake families, Pan pronunciation and
recording-ending commands.

## Decision

Keep Sherpa-ONNX for configurable, local wake matching and its small local
streaming recognizer for commands after wake. In idle hands-free mode, use Scrib
when the complete local command cannot be parsed or its decoder is unavailable.
During recording, a bounded fallback can also rescue a fully addressed ending
phrase that keyword matching missed. This removes a mandatory service/model handoff
for every short command without adding credentials or separately trained wake
models. It is an integration decision, not a measured accuracy ranking.

There is no device recording or acoustic benchmark in this change that proves
which engine or phrase is most accurate for Praveen's voice and headset.
Compilation and grammar/parser tests cannot establish microphone recognition
rates or physical beep audibility.

## Power and command-window limits

All wake names, including Panda/Ponda/Pound/Pan, share one keyword model. Idle
listening continuously captures microphone audio and runs keyword inference on
the CPU with one inference thread. The full command decoder is warm but receives
no idle PCM; it is fed after wake, or with the complete accepted short-Back
utterance. Bluetooth routing and optional echo cancellation/noise suppression
can remain active. Actual recording adds file writing, its partial wake lock and
bounded recognition fallback work.

No device battery-drain measurement establishes a percentage per hour or
negligible consumption. The fixed six-hour limit and app-entry exit remain
active. Below 15%, hands-free requires external power; exactly 15% remains
allowed. A charger connection permits listening even if charging is temporarily
paused, while unplugging below 15% activates the battery safeguard. Existing
recordings still finish through their save/cleanup path when background
listening exits. A phone restart ends the session without automatic resumption.

After any supported wake phrase and its beep, Exit ends hands-free with audible
confirmation. During recording, a complete addressed Exit phrase also works;
the note saves and announces ended before the closing confirmation and exit.
Exit is also accepted while waiting for a Back duration or recording-continuation
answer. A pending Back is cancelled without performing that rewind.

After the wake beep finishes, speak promptly. A short acoustic tail is excluded
from capture, then the 15-second window covers both speech and recognition.
It is a deadline for the complete command, not extra waiting time after the user
starts speaking. Recording endings use the same timing. The voice guide
documents the [full timing and command behavior](hands-free-voice.md).

## Options checked

| Engine | Relevant support | Consequence for this app |
| --- | --- | --- |
| Sherpa-ONNX open-vocabulary keyword spotting | Custom keyword lists without retraining; keyword boost and threshold controls; Android integration already present | All four requested phrases can be tested together with the existing pinned model. Retained for this build. |
| Picovoice Porcupine | Official Android SDK; custom keyword models exported as `.ppn`; account and AccessKey required | A possible comparison prototype, but it requires its credential/model setup and current licensing review. No claim that it will outperform this build on the user's microphone. |
| openWakeWord | Custom phrase-specific training workflow, with positive and negative training data | Renaming a bundled wake model does not teach a new phrase. The four requested names would require suitable trained models and Android integration/validation. |

Primary sources:

- [Sherpa-ONNX keyword spotting](https://k2-fsa.github.io/sherpa/onnx/kws/index.html)
- [Porcupine Android quick start](https://picovoice.ai/docs/quick-start/porcupine-android/)
- [Picovoice current general FAQ](https://picovoice.ai/docs/faq/general/)
- [openWakeWord upstream documentation](https://github.com/dscripka/openWakeWord)

## Code findings addressed

1. Every post-wake command previously waited for a bounded utterance and then
   bound to Scrib. Even Record had no local command path. Local streaming text
   now gets a strict full-utterance parse first; only unclear results fall back.
2. Both the wake clip and its fallback targeted media audio even when a Bluetooth
   communication route was selected. Cue output now follows that route, and the
   diagnostic snapshot reports its stream volume. No global volume is forced.
3. Command-window expiry was scheduled only after cue completion. Independent
   window/cue watchdogs and generation checks now bound failed or stale callbacks.
4. A delayed pause cleanup could run after a resumed/new window. Cleanup now
   carries the window identity rather than unconditionally clearing current work.
5. Once the microphone reported ready, a missing route could continue forever.
   Empty/missing routed audio now gets a bounded phone-mic retry and explicit
   failure, and nonblocking reads let that recovery clock advance.
6. Opening the app automatically ended the session and discarded its diagnostic
   state. Recognized words and the last detailed snapshot now survive session
   exit and can be inspected afterward.

The old wake spotter did reset after a hit; no permanent one-shot wake latch was
found. Fresh native streams now isolate successive windows, but the reported
rare wake-up rate still needs the actual voice/headset comparison below.

## Phone comparison

Use the same microphone route, distance and speaking volume for each phrase.
Start a new session for each comparison, because opening the app ends listening.
Try Chit-Chat Notes, Tik-Tik Notes, Panda Notes and Hey Notes several times each.
Also try Panda's Ponda, Pound and Pan variants with Notes, Nodes and Nuts.
After the cue finishes, promptly say Record. To finish, say that family's wake
phrase, wait for the cue, and say Stop, End, Pause, Play or Back 20. Finish within
the 15-second command window. Also check the complete addressed Stop/End form.

Check Exit after each family's beep, and check complete addressed Exit phrases
during recording. Repeat while waiting for a Back number or continuation answer;
the note must save and announce ended before the closing confirmation and exit.
Below 15%, check connected power and then unplugging; the six-hour deadline must
remain unchanged.

Repeat ending-command checks in both media-linked and standalone recordings.
Both must save the note and announce ended first. Media-linked Stop/End keeps
normal automatic resume; Pause leaves the original item paused, Play plays it,
and Back rewinds it then plays. Standalone mode performs no media action.
Verify that ordinary button input cannot take ownership between the saved-note
cue and its requested media action, and a delayed resume cannot undo Pause.

Record successful wakes, whether the cue is audible, the displayed wake words,
the actual decoded command, and whether Local or Scrib completed it. Compare a
quiet test with the user's usual speaker/Bluetooth playback afterward. Also
check that ordinary speech/music does not produce unwanted wakes. A phrase's
shorter length alone is not evidence that it is more reliable.

The last snapshot remains visible after app-open exit. A missed wake with rising
native frame counts and healthy microphone levels points to a different issue
from a missing route or a stalled reader; those details make the next adjustment
evidence-based.
