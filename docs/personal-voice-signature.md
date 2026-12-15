# M17.2 Personal Voice Signature - experimental preview

This branch is separate from the verified M17.1 wake-ready3 branch. It adds
text-dependent enrollment to the existing keyword/command recognizers; it does
not train a new speech model or implement target-speaker separation.

## Enrollment

Stop listening, media and calls. In Hands-free > Show settings > Personal Voice
Signature, open Enroll / test my phrases. Select the phone mic or Bluetooth mic.
Choose a word from All words, then Practice shows it prominently, with a
five-ring animated voiceprint and five sample segments. The rings represent
accepted draft samples, not a literal fingerprint or voiceprint measurement.
Use Record sample, wait for the explicit Speak now state, then say the phrase
once. Each new sample offers a natural speaking-variation hint. Preparing,
recording, verification and rejection do not increase the count. Five
quality-screened, text-checked, mutually consistent embeddings are required.
Next unfinished word navigates to another draft phrase; all words remain
available in the catalog. The overview tracks saved phrases separately from
completed drafts. The source catalog includes all intended wake names, play/pause,
record/stop, exit, rewind/amounts, volume, continuation words, and addressed
stop/back/exit phrases. Misheard ASR aliases (such as "clay") are not extra
phrases that users must pronounce. Train the phrases you actually want to use.
A separate phone and Bluetooth profile can be maintained. Bluetooth profiles
are per input class, not individually bound to headset models; if a headset
sounds different, collect consistent samples using it.

Retry clears only that phrase's draft. Refresh all clears all draft words for
the selected microphone. Save completed atomically replaces completed phrases
and retains older saved samples for unfinished ones. Draft progress is saved
locally so enrollment can continue later. Test captures a new utterance without
adding it to the saved templates. Delete explicitly removes both saved and
draft templates for the selected microphone. Templates are encrypted with an
Android Keystore AES-GCM key under noBackupFilesDir. Rider Notes does not
write raw enrollment audio to a file or upload it. If the local word decoder
returns blank, fails, or does not match the requested phrase, the same trimmed
sample is checked once by the already-approved offline Scrib service through
its existing Binder command stream. This also applies to independent Test.
No note is created. The existing command lease and 12-second Scrib timeout
apply; a busy, disabled, unavailable or nonmatching Scrib result never enrolls
a sample. Quality screening, speaker embedding and consistency checks remain
mandatory. Cancelling validation or leaving the dialog invalidates late
callbacks. The UI identifies which decoder verified the word. No automatic
retraining from recognized commands, media or ambient speech.

## Experimental live admission

The optional setting is off by default. With it enabled, idle wake detection
requires a verified microphone class and matching saved phrase. The ordinary
post-wake command, duration and inline Back shortcut require the same candidate
utterance's embedding for either decoder, so Scrib cannot bypass the check.
Only the recognized action's saved phrase references may authorize a command;
a known, untrained exact phrase is rejected. Recognizer transcription aliases
can match the corresponding action group, not another action. No available
embedding/profile/route means reject rather than fall back to generic matching.
The normal verified wake and retry playback pipeline remains intact. The wake
acknowledgement uses a two-second musical variation of the existing Bluetooth
screen-off chime, with two successive melodic phrases and boosted level.
The screen-on/off and short retry audio resources remain unchanged. The full
wake chime and output-tail clearance must still finish before command admission.
The profile is read lazily per microphone and cached per capture; no continuous
speaker-embedding inference while waiting for a wake phrase.

**Scope of this preview:** commands during an ongoing note recording and its
continuation replies use the existing recognition pipeline. The catalog
includes those phrases for enrollment, but live protection for those paths is
not yet implemented. Do not describe this preview as covering all commands.

## Validation

The initial similarity threshold is 0.65, adjustable 0.40 to 0.90. This is
cosine similarity, not a probability or a validated security boundary.
Use a fresh utterance for Test (not one of the enrollment samples). Test own
voice and another consenting speaker, including very short commands, normal
speaker playback, phone/headset routes, background conversation, and changed
distance. Record false acceptance/rejection and latency before treating the
feature as reliable. Replay of one's own voice and overlapping speech remain
limitations. A native speaker encoder may not provide enough information for
a single very short word. Existing unpersonalized mode remains available.

The branch uses the pinned offline CAM++ model; see assets/voice-signature/NOTICE.txt
for attribution and digest. Android build/unit tests are not acoustic or
device-level validation.
