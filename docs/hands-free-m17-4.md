# M17.4 • Compare wake detection

M17.4 keeps the usual detector in control. The optional second detector can show how a different processing path would classify a phrase. It has no access to the chime, playback controls, recording or command dispatch. It adds CPU work, so use it during test sessions. The capture diagnostics and phone-speaker pause check work independently of comparison mode.

## Which microphone runs the comparison?

Starting with M17.4 build 7, only verified built-in phone microphone samples enter the optional comparison. Bluetooth playback can still use the phone mic for wake detection. A Bluetooth headset mic keeps the M17.3 wake, speaker verification and command paths, including in pocket mode. It needs no new enrollment. An unknown microphone also skips comparison.

A switch away from the phone mic clears the comparison window. The log still records ordinary events on both inputs. Detected and manually marked wake clips use the input captured with the phrase. A later headset command does not change an earlier phone wake. Headset events omit wakeComparison. Older logs retain their original results.

## Set up a test

1. Stop hands-free listening. Under **Home → Hands-free listening → Show wake log**, enable **Log hands-free wake events** and **Compare M17.4 wake detection**. Enable **Save missed wakes (FN)** to mark misses. Enable **Keep audio for detected wakes** only if you want to retain audio for accepted wakes.
2. In **Show settings**, turn on **Enhance wake phrases and commands with my voice**. Open **Enroll / test my phrases** and select **Phone microphone**. Use **Retry this word** for a completed draft, record five new clean takes of a wake phrase and select **Save completed**. Check **Wake comparison ready**. Repeat for other phone wake phrases. Existing profiles still work for speaker verification. Only new samples contain the timing pattern. Commands do not need retraining.
3. For comparable trials, enable higher sensitivity and experimental beamforming. Start hands-free listening. Check diagnostics for the actual microphone and the M17.4 comparison line. The extra detector uses 0.15 independently of your active sensitivity setting. Its live counters count overlapping windows, so they cannot measure wake accuracy.
4. Say the same phrase in a quiet room, during conversation and during phone-speaker playback. Keep position and voice level similar. Wait for the chime to finish before giving a command. If the wake fails, mark the miss promptly when stationary. If the wake succeeds and the command fails, rate the wake as intentional and the command as missed.
5. On each **Missed wake (FN)** card, use **Choose FN title** to save the intended phrase. You can also edit it in **Details and review**. Compare the ordinary decision with the M17.4 replay, timing, mic paths and original levels. Include **enrolled phrase statistics** to export the comparison. Audio export is a separate choice. No original enrollment audio, speaker vectors or per-frame templates are exported.

## Add Rider FN in build 8

1. On Home, find **Quick Settings · Missed wake (FN)** just above the recording card. Tap **Add Rider FN tile** and confirm in Android. The same button is available in **Show wake log** and the setup guide. If the prompt is unavailable, expand Quick Settings, tap **Edit** and drag **Rider FN** into the active area. **Rider Record** remains a separate note control.
2. Before starting hands-free listening, enable **Log hands-free wake events** and **Save missed wakes (FN)** under **Show wake log**. Adding the tile leaves consent unchanged. If locked, your phone may allow access to the tile and listening notification.
3. When a wake is missed, tap **Rider FN** immediately. It sends a request to the current listening session to save up to five seconds of recent microphone audio. It does not start a note or open Home. The listening service checks the session and capture token again. Wait for **Missed wake saved · FN**. A suspended session, a note in progress or a missing buffer cannot save a mark.
4. Choose the FN title from the listening banner, the Home prompt after listening or a saved FN row under **Show wake log**. The Home prompt shows the newest untitled miss. Selecting a phrase saves it immediately. **Later** keeps the clip available in the log. To clear a title or add a distance, open **Details and review**.

## Build 9 · Phone comparison

A separate low-priority worker monitors idle samples from the verified phone mic. It clears the buffer at handoffs, skips excess work and checks 1.48-second windows spaced 720 ms apart. An available microphone pair is checked by direction, keeping each source separate. The original waveform stays unchanged. In-note commands and the one-step Back shortcut use their existing paths.

1. Before rejecting quiet speech, compare changes in nine frequency bands and relative log pitch every 16 ms. This needs the five saved phone timing patterns. Personal voice off or older profiles without timing data still allow a keyword comparison. Look for `no_timing_templates` in the detailed results.
2. Align the name and ending separately along the same flexible time path. The path can consume two frames for one on either side. An estimated boundary and uncertainty are recorded. An enrolled 1.2 s example can therefore match a faster 0.8 s attempt. Fast pronunciation can also change the sounds themselves.
3. Require the timed name before a Notes ending. A suffix alone, a shortcut or an incomplete word cannot qualify. Weak variants such as “nuts” need additional name evidence from a matching pattern or the bounded free decoder.
4. Compare the sound source before and after the word boundary. Reliable differences between microphone delays veto an attempt. A mono check only rejects a large, stable pitch change with very different spectra. Ambiguous sources remain uncertain. This cannot separate coincident speakers.
5. On a quiet copy, calculate RMS from the average power of active 20 ms frames. Aim for −36 dBFS, limiting the strongest frame to −30 dBFS and gain to +18 dB, with sample headroom. Bypass amplification at −40 dBFS or louder, on clipped, very weak, short or low-contrast sound. The speaker verifier always receives a localized original, with at most a single level adjustment.
6. Enable the existing speaker lowering option for playback testing. The comparison observes a verified reduction without changing its depth or duration. It measures sustained drops in nine bands and attenuates affected bands by up to 4 dB on a copy. Missing readback or insufficient before/after audio produces a reason and no attenuation. A change in the programme itself can mimic a drop.
7. Combine the ordered name and ending, template evidence, repeat stability, source, speech and speaker checks. The score is a heuristic with a 0.70 minimum. A time-shifted pass checks stability. A single keyword needs strong motion and a verified speaker. Personal voice requires a saved and accepted phone voice for the selected name. The diagnostic worker uses its own local Sherpa models and never takes Scrib's live command lease. A local free decode and the keyword decoder use the same neural weights.

### How to read the diagnostics

Open **Show wake log → Details and review** after listening. The selected mono trial reports the recognition path, name and ending scores, timing ratio, gain, source evidence, speaker result and final decision when available. Tap **Show recent live checks** to see separate live windows. A live window can contain a different sound from the saved wake. No comparison result can start a command.

For a reproducible test, label intentional wakes and accidental wakes separately. Mark a missed phrase promptly with **Rider FN**, then select its intended name. Record the distance and whether media was playing. Test the same phrases at a natural and a faster pace, with and without speaker playback. Keep settings constant across repetitions. Include an interval of playback without intentional wake words and note the total listening time for false alarms per hour.

Export **enrolled phrase statistics** to retain `wakeComparison` and per-label decision counts in `comparison.json`. Clip export is separate. The event JSON includes recent live windows, beam/source results, measured attenuation per band, gain limits, token timing, template margins, agreement, runtime and skipped windows. The comparison score does not estimate probability. An unavailable or timed-out result is untested. Live windows overlap and cannot be counted as separate wakes. The ZIP never includes voice vectors or the saved per-frame enrollment patterns.

The event replay analyzes the exact saved source or in-memory clip for this event, independently of live counters. A detected beam is replayed as one channel. An FN tap contains up to five seconds of the primary microphone. These replays cannot reconstruct the other phone channel. The initial level estimate stays in wakeSignal. A single keyword interval matching a manually selected FN phrase can supply referenceComparison. Multiple distinct candidates, missing times or conflicting phrases cannot silently replace the reviewed phrase. An endpoint can be imprecise because token timestamps occur within the spoken word.

## Diagnose the capture level and playback

A possible wake can lower phone-speaker volume briefly. An accepted wake requests a pause of the identified player, takes transient audio focus and checks that player during the cue and answer window. M17.4 checks again as the command mic opens and during the Back follow-up. Some players can ignore pause or focus. Read speakerMediaAtCommand, speakerMediaLast and speakerPlayingDuringCommand together. A missing observation cannot prove silence.

Inspect wakeAudioSource and commandAudioSource, SourceConfirmed, Channels, RateHz, DeviceChannels, DeviceRateHz and Filters for each stage. The phone can reopen a stereo wake input as a mono recognition input or select a headset. Android may omit hardware gain and effects. For phone mic captures, compare the loudest 20 ms of each clip using wakeClipPeak20Dbfs and commandClipPeak20Dbfs. A logged gain retry uses a separate recognition copy. commandGainRetrySelected indicates whether it supplied the words. Neither retry changes the original WAV. Subsequent silence no longer replaces the submitted reading.

For a matched A/B test repeat the same phrase with beamforming on and off, holding the distance, phone orientation, media volume and room fixed. Use several trials and check for a change in capture source before attributing a level change to beamforming.

## Installing build 9 without removing an existing app

For an in-place upgrade, use the same signing key as the installed copy. If the previous APK came from a different temporary CI runner, keep the old app installed. To install **Rider Notes M17.4 Test** under a separate ID, connect one phone with USB debugging authorized. In the Android Studio PowerShell terminal, run this from the repository root.

```powershell
.\gradlew.bat -PriderComparisonInstall=true :app:installDebug
```

The wrapper downloads Gradle 9.4.1 on first use. If the terminal cannot find Java, set `$env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"` for a default Android Studio installation, then rerun the command. On macOS or Linux, use `./gradlew` in place of `.\gradlew.bat`.

The test app starts with separate local data, permissions and enrollment. Keep sync unconfigured in this test copy and run hands-free in only one app at a time. Running the usual Android Studio app configuration without that property retains the original package name.
