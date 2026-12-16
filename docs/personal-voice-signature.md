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
quality-screened, user-confirmed, mutually consistent embeddings are required.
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
write raw enrollment audio to a file or upload it. Every usable sample is
decoded with both the internal recognizer and the approved offline Scrib
service (using the same trimmed utterance and existing command lease). The
review screen shows actual returned words without requiring a spelling match.
The user confirms the intended phrase explicitly. If a decoder is unavailable
or returns no words, that state is recorded separately rather than inventing
an interpretation. A confirmation does not bypass the quality checks or the
five-sample speaker-consistency requirements. Test does not modify training.

Each accepted sample stores its neural embedding and exact decoder strings,
plus estimated low/median/high voiced fundamental pitch, six normalized
spectral-power bands (0–250, 250–500, 500–1000, 1000–2000, 2000–4000 and
4000–8000 Hz), spectral centroid, 85% spectral rolloff, voiced frame fraction,
duration, RMS and peak dBFS. These are descriptive microphone-dependent
measurements, not a literal fingerprint or extra identity threshold.
Insufficient pitch evidence is represented as unavailable. Sample details can
be inspected in the practice view. The encrypted profile codec reads older
profiles with no observations, so they remain usable; new observations
require new enrollment. Refresh and Retry clear only draft observations with
their corresponding embeddings. Saved data is replaced only by saving a
complete draft. No automatic retraining from ambient speech.


## Experimental live admission

The optional setting is off by default. With it enabled, idle wake detection
requires a verified microphone class and matching saved phrase. The ordinary
post-wake command, duration and inline Back shortcut require the same candidate
utterance's embedding for either decoder, so Scrib cannot bypass the check.
Personalized recognition uses only exact enrolled phrases and learned
decoder-specific whole-utterance interpretations observed in at least two of
five confirmed, saved samples for the actual microphone. Generic parser
aliases do not authorize a personalized command, even when they would be
recognized with personalization off. The curated phrase label supplies the
command; ambiguity with another literal command or a competing learned
meaning requires independent Scrib resolution or retry. The native keyword
spotter still proposes idle wake/Back candidates with its existing acoustic
grammar. A normal wake candidate is re-decoded by the enrollment word model
and, if needed, Scrib before it may play the required cue. Its native label
alone is not sufficient. The bounded inline Back shortcut captures its
complete utterance and must match its own saved full-phrase references;
the catalog includes timed addressed Back phrases. Missing or unavailable
profile/audio/voice evidence never falls back to generic recognition while
personalization is enabled. The ordinary decoder and phonetic aliases
remain unchanged when the feature is off. The existing wake spotter is
still a candidate limitation: an arbitrary new alias cannot by itself add
a previously undetectable wake phrase to the native model.
The normal verified wake and retry playback pipeline remains intact. The wake
acknowledgement uses a 1.6-second musical cue: Ga, Ma, Dha, Ni, upper Ga,
upper Sa. Each note is struck once with a gentle bell-like octave layer.
The Hindolam swaras are G2 M1 D1 N2 with Sa at D4 (293.665 Hz), an
octave-below layer on every note, and light reverb within the 1.6-second clip. The first five notes retain their
original timing and timbre; only the final upper Sa sustain and release are
extended, allowing its reverb to decay naturally. A failed playback attempt still uses the existing bounded
retry and fail-closed admission policy. The musical phrase itself is not
repeated after successful playback.
The screen-on/off and short retry audio resources remain unchanged. The full
wake chime and output-tail clearance must still finish before command admission.
The profile is read lazily per microphone and cached per capture; no continuous
speaker-embedding inference while waiting for a wake phrase. Normal idle wake
uses the built-in phone microphone and its references. Post-wake audio uses the
confirmed Bluetooth headset route and headset references when available, or
the verified phone microphone and phone references otherwise. Pocket Bluetooth
wake and commands both use headset references. The inline addressed Back
shortcut uses its existing idle input. A missing or unreadable profile for the
actual microphone does not authorize a personalized command; references from
the other route are not silently substituted.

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
