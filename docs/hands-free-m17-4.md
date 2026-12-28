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

## What runs on the phone

A separate low-priority worker monitors idle samples from the verified phone mic. It clears the buffer at handoffs, skips excess work and checks 1.48-second windows spaced 720 ms apart. An available microphone pair is checked by direction, keeping each source separate. The original waveform stays unchanged. In-note commands and the one-step Back shortcut use their existing paths.

Each trial measures speech activity before and after bounded gain on a copy. The trial permits a quiet retry for six qualifying 20 ms frames with a changing level. Gain targets −32 dBFS, capped at +18 dB and constrained by available headroom. The optional spectral filter estimates stationary background. For a saved phrase the matcher aligns five takes by dynamic time warping. It compares nine bands, relative level, pitch and periodicity every 16 ms. A clear alignment permits extra, smoothly varying gain in matching bands. The provisional alignment threshold of 0.70 and the 0.035 separation from another phrase are experimental.

A fresh keyword search checks original and processed sound and retries with an 80 ms timing shift. The phrase and time must agree on two passes. When personal voice is on, the existing speaker verifier checks the same localized input, without the personalized mask. Existing saved-only and microphone-specific settings still apply. The comparison reports acoustic evidence only. Ordinary wake admission, volume checks, command handling and media state still govern the real session.

The event replay analyzes the exact saved source or in-memory clip for this event, independently of live counters. A detected beam is replayed as one channel. An FN tap contains up to five seconds of the primary microphone. These replays cannot reconstruct the other phone channel. The initial level estimate stays in wakeSignal. A single keyword interval matching a manually selected FN phrase can supply referenceComparison. Multiple distinct candidates, missing times or conflicting phrases cannot silently replace the reviewed phrase. An endpoint can be imprecise because token timestamps occur within the spoken word.

## Diagnose the capture level and playback

A possible wake can lower phone-speaker volume briefly. An accepted wake requests a pause of the identified player, takes transient audio focus and checks that player during the cue and answer window. M17.4 checks again as the command mic opens and during the Back follow-up. Some players can ignore pause or focus. Read speakerMediaAtCommand, speakerMediaLast and speakerPlayingDuringCommand together. A missing observation cannot prove silence.

Inspect wakeAudioSource and commandAudioSource, SourceConfirmed, Channels, RateHz, DeviceChannels, DeviceRateHz and Filters for each stage. The phone can reopen a stereo wake input as a mono recognition input or select a headset. Android may omit hardware gain and effects. For phone mic captures, compare the loudest 20 ms of each clip using wakeClipPeak20Dbfs and commandClipPeak20Dbfs. A logged gain retry uses a separate recognition copy. commandGainRetrySelected indicates whether it supplied the words. Neither retry changes the original WAV. Subsequent silence no longer replaces the submitted reading.

For a matched A/B test repeat the same phrase with beamforming on and off, holding the distance, phone orientation, media volume and room fixed. Use several trials and check for a change in capture source before attributing a level change to beamforming.
