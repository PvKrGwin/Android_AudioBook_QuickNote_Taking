# M17.2 Personal Voice Signature - experimental preview

For the newer saved-wake restriction, soft speech and interrupted phrases,
see [M17.3 hands-free recognition](hands-free-m17-3.md).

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


## Experimental live admission — additive two-stage preview

The optional setting is off by default. The ordinary M17.1 native keyword grammar,
command parser, and all default phonetic aliases remain available. If a phrase
is not enrolled for the actual microphone, the default path works without
speaker verification (including when the profile is absent or unreadable).
For enrolled command phrases, the confirmed neural speaker signature is checked;
default aliases remain available and take precedence over a conflicting learned
mapping. A new decoder-specific alias requires two of five confirmed saved
samples. Ambiguous learned-only mappings are rejected. Default timed Back/amount
handling stays intact. Existing saved profiles are not erased.

Idle wake stage 1 is the original lightweight acoustic keyword spotter.
A native candidate for a saved wake phrase enters stage 2, comparing the
candidate audio's CAM++ embedding with that microphone's five references.
It no longer requires a second recognizer to spell the native phrase correctly.
Missing or insufficient audio is reported, rather than silently discarded.

If the actual microphone has at least one saved wake, a parallel local Silero
speech-activity gate collects short likely-speech endpoints, with 200 ms
pre-roll, a bounded 3-second onset-to-speech cap and a 3-second interval
for secondary decoding. An enrolled native hit can retry speaker matching
on the same complete utterance after a 1-second minimum interval. Continuous longer speech is rejected until a quiet break.
Stage 2 re-decodes only such a bounded utterance with the existing local
recognizer. It performs embedding inference and spectral analysis only
for a saved default wake, repeated learned alias, or unique close whole-phrase
spelling variant. Unknown phrases do not authorize arbitrary conversation:
a novel alias must pass both neural and spectral similarity thresholds.
A strictly confirmed Scrib-specific alias can additionally trigger a bounded
Scrib check on the same PCM; the returned interpretation must confirm the same
wake group. There is no automatic learning from ambient speech. The VAD
score is a speech-likelihood proxy, not a measurement of range or identity.

Relative spectral power is computed from per-frame normalized six-band
distributions and decile-trimmed averaging. The comparison uses the median
reference overlap, excluding absolute RMS and peak from identity matching.
A passing median for a native or default wake does not require spectral
evidence. Novel wake variants need the chosen threshold on both scores. Older observations remain readable but their band summaries used the
previous power-weighted estimator; re-enrollment may help if novel variants
reject on spectrum. Missing observations disable novel spectral admission,
not the original native vocabulary. This is not a trained acoustic phrase
template system, target-speaker separation, or authentication. The fuzzy
fallback is bounded text proximity in addition to learned aliases, an acoustic
native model, and speaker evidence; arbitrary misdecoded utterances are not
guaranteed.

Diagnostics include native decoded frames, speech candidate activity and
probability, raw secondary words, route, neural/spectral similarity, and reason
for rejection. Stage-2 processing is bounded and only uses RAM; the same wake cue,
audio-route preparation, ownership lease and command-admission guards apply.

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
shortcut uses its existing idle input. A missing or unreadable profile leaves the original default recognition available;
references from the other route are not silently substituted.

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

## Preview 11 · Experimental beamforming

In Hands-free > Show settings, enable Experimental beamforming and restart
listening. It defaults to off. Use Show diagnostics to check the actual input.
An Android stereo request alone cannot establish two independent mics.

* **Array active** means a single 16 kHz recording reports two direct built-in
  mic channels. The original wake detector runs on the first channel. The
  extra pass estimates up to two arrival delays from normalized correlation
  across short frames, aligns the channels at fractional-sample offsets, then
  averages them. Reported mic spacing bounds the lag search when available.
  Reflections can create extra peaks and a delay cannot identify a person.
* **Array unavailable** explains why the reader switched back to mono for
  this capture. Processed or changing mappings and sustained duplicate or
  one-sided silent PCM are examples. **Mono spectral** indicates a single
  filtered retry, including when no delay peak is reliable.
* The extra pass estimates persistent power at each frequency over 32 ms
  windows with a 16 ms hop. It attenuates persistent components with a gain
  floor of 0.40 and restores gain quickly as energy rises. This can help with
  a fan or hum in the same direction. It can also attenuate sustained vowels.
  Speech that overlaps in both time and frequency can remain mixed.
* Speech activity on either mic schedules short clips in memory. With continuous
  speech it checks overlapping 3 s windows using only the native wake grammar.
  The worker allows one clip at a time, normally 2 s apart. A final check can cover new
  speech after a rolling scan when the room goes quiet. It drops
  stale results after 3 s, a route change or a change of listening state.
  It stops at the first accepted wake. If a stronger direction fails its
  speaker check, a second direction can still succeed.
* Each direction gets a fresh keyword stream. The matched audio from that
  same direction is used for the normal enrolled phone speaker check when
  Personal Voice Signature is enabled. Short complete utterances may also
  use the local learned-word path with the existing spectral and speaker
  checks. The original Scrib path remains available on the original input.
  Default untrained phrases can still wake for anyone. The extra pass cannot
  issue commands or start an inline Back shortcut.
* Bluetooth pocket wake, post-cue command routing, enrollment and saved note
  recordings do not use this processing. The extra CPU and additional local
  models can increase battery use and latency. Extra trials may increase false
  wakes. Disable the switch and restart listening to compare.

For an on-device comparison, keep the same wake phrase, microphone position
and matching threshold. Compare misses and false wakes with the switch off
and on in quiet, with a fan behind you, with a competing voice off to one
side, and with the voice directly behind you. Also try the competing voice
alone. Record the input label and last beam or mono result from diagnostics.
Check that the Hindolam cue occurs once and the command mic is correct.

## Preview 12 · Missed wakes and quiet commands

* When the keyword spotter detects an enrolled phrase but cannot provide
  usable token audio or the voice check fails, the app can check the same
  short utterance once more. It keeps the detected name through the end
  of speech. The retry requires one unambiguous native wake in that clip
  and still checks the speaker. Changes of microphone clear the pending
  name. The optional mono or directional pass retries only complete clips
  from that same direction. It never uses an arbitrary slice of conversation.
* The usual speaker score is the median of five cosine similarities. For
  an exact one-word command or a known wake with spectral overlap of at
  least 0.92, a median within 0.08 below the configured threshold and at
  least 0.40 qualifies for one more comparison. The app compares the same
  speaker embedding with the normalized mean of those five references.
  That score must meet the configured threshold. A learned or fuzzy wake
  still needs the original median and spectral checks. These experimental
  limits can change both missed and unintended wakes.
* Quiet commands that already passed the live sound check can use the
  effective command level for trimming when the usual trim fails. The
  200 ms sound requirement and enrolled speaker check still apply. The
  change leaves enrollment, idle wake trimming and inline Back unchanged.
* Show diagnostics pairs the last decoded command with its acceptance or
  rejection and the voice check details. A new wake clears the old command.
  Acceptance means the command passed recognition. The separate media
  diagnostic shows what the player did.

For an on-device check, keep the same phone position, headset and saved
profiles. Try ten separate calls each for Hey Notes and Panda Notes, and
wait for the entire wake cue before saying Stop. With media playing and no
recording, Stop should pause playback on the first attempt. Count wakes,
first-attempt commands and unintended wakes separately. Try background
playback alone and another consenting speaker as controls. Check the
command decision and the microphone used whenever the app asks again.

## Preview 13 · Waking during continuous background speech

The streaming detector has first priority. An accepted wake closes wake
admission through the handoff to the command microphone. Only audio after
the acknowledgement and its output tail can enter the command window.
An outstanding Scrib alias check no longer blocks streaming detection.

With Experimental beamforming, Higher wake and Stop sensitivity and Personal
Voice Signature on, a saved phone wake gets additional keyword checks while
the room is still noisy. These work with mono fallback too. The first check
can start after 880 ms of buffered audio, including pre-roll. Short checks
use up to 1.48 s of audio and normally require 720 ms of new input. The
regular longer scans and endpoint checks continue. If a native hit fails its
voice check, the app can immediately retry the same name using a snapshot
ending at that hit. The checks run locally and may increase battery use.

The early detector uses a shorter trailing-blank requirement and the existing
keyword threshold. It requires a detected keyword, a matching saved phone
phrase, and both speaker and spectral checks on the detected span with up to
120 ms on either side. A new transcript, a shortcut or a speaker score alone
cannot trigger it. A profile without spectral observations can still use the
ordinary detector. The enhanced worker also handles background transcription
of complete phone utterances so the microphone reader can keep listening.

To compare, keep the same phone position and PC playback volume. Confirm
that Saved wakes lists Hey Notes for the phone. Try the series alone, then
say Hey Notes during uninterrupted dialogue. Look for one cue and a new
Last accepted wake time. Repeat in quiet. A mono mic still captures both
voices together and can miss the phrase when they overlap.

## Preview 14 · Comparing words in live diagnostics

Start listening and expand Show diagnostics **before** speaking. Word source
estimates compares adjacent words in the last phone wake candidate and in a
separate recent speech result. Each comparison covers up to four words from
one decoder result. The app uses approximate word boundaries from local token
times. A gap over one second between consecutive token emissions rules out
the comparison. It never pairs different microphone routes or compares the wake with
a later Bluetooth command. Missing timestamps, very short words, an internal
decoder reset, or opening the panel mid-phrase can leave insufficient audio.

* With a verified pair of phone microphones, the app estimates the arrival
  delay separately for each word using 20 ms frames. It requires a distinct
  correlation peak in at least four frames and agreement across at least 75%
  of active frames. Delay differences up to 0.75 samples suggest similar
  directions. Differences of at least two samples suggest different directions.
  Intermediate or inconsistent measurements are unclear. Mono cannot supply
  direction. Two people can share one direction. Echo and movement can change it.
* With Personal Voice Signature on, a separate local CAM++ comparison can
  also run in mono. The score is cosine similarity between the two word
  segments, from -1 to 1. It is not a probability or a comparison against
  the saved speaker. A score of 0.70 or more suggests similar voices. A score
  of 0.20 or less suggests a possible voice change only when both segments
  span at least 400 ms. Segments under 300 ms or failing the normal audio
  quality check supply no score. These are experimental display thresholds.
  Short speech, a competing voice and mixed playback can all mislead them.

The panel compares original phone channels even when an enhanced detector
found the words. It cannot identify a person or tell whether sound came
from a PC. These estimates never admit or reject a wake or a command.
Analysis only runs with live diagnostics open and the app resumed. It keeps
up to seven seconds of phone wake audio in a RAM ring for delayed local
results. Closing the panel clears the ring, discards pending displays and
releases the local analysis worker. Word vectors and temporary clips are
cleared after use. This feature does not save, send or enroll audio.

For a comparison, leave the phone still, say Hey Notes with the PC paused,
then try with dialogue playing. Check the two rows separately. A candidate
means the recognizer proposed a wake. Last accepted wake shows whether it
passed. In mono, check the voice line and expect direction to be unavailable.

## Preview 15 · Does each word sound like me?

Enable **Personal Voice Signature** and save at least one complete phrase
with the phone microphone. Existing saved phone phrases work. Start hands-free
listening, open **Show diagnostics**, then say “Hey Notes”. In **Word source
estimates**, check **My voice match** under the last wake candidate and
the latest speech comparison separately. This works with a mono phone mic.

Each timed word gets its own comparison to the saved phone voice. The arrow
row still compares the two words to each other. For example, both words of
someone else's speech can sound similar to one another and score poorly
against your saved voice. The estimates cannot identify a PC or separate
simultaneous voices. Check **Last accepted wake** to see if the app woke up.

* The monitor uses the existing local speaker model once per usable word.
  It normalizes the five samples of each saved phone phrase, averages them
  and normalizes that mean. It reports the median cosine similarity to these
  phrase means, independent of the recognized text. Drafts and headset
  samples are excluded. Closing diagnostics discards the cached means.
* Scores range from −1 to 1. They measure similarity and have no calibrated
  probability interpretation. The experimental labels are **Strong match**
  at 0.70 or higher, **Weak match** at 0.20 or lower for clips of at least
  400 ms, and **Unclear** in between or with insufficient evidence. Under
  300 ms the word is **Too short**. Failed audio checks yield no score.
* **Full phrase** is a separate measurement using the continuous span of
  two to four timed words. The monitor skips it if the transcript is
  truncated, has gaps between word clips or is too short. It never uses the
  phrase score to fill in missing word scores.

These live estimates leave enrollment, wake and command decisions unchanged.
For a quick check, compare your voice alone, PC dialogue alone and both
together with the phone in the same position. Overlap can distort any score.
