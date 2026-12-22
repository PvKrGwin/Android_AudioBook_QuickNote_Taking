# M17.3 hands-free recognition

## Review wake detections

Stop listening and open **Home → Hands-free listening → Show wake log**. Logging is off by default. Turn on **Log hands-free wake events**, choose any optional details, then start listening. The app logs accepted wakes automatically and can save misses you mark. It uses the existing microphone and recognition results.

* **Measurements and transcripts** include the wake phrase, outcome, available phone, Scrib and Google results, microphone route, playback, device settings, speech levels, the effective recognition thresholds and personal voice decisions where evaluated. Missing results mean that the engine did not provide a result. The phone snapshot includes the delay between wake and observation. The pre-cue media target identifies what was playing before a temporary pause.
* **Keep audio for detected wakes** is optional. It can save up to 3.5 seconds of wake audio including surrounding sound and up to three seconds from the most recent complete command attempt. These clips can capture nearby voices or media. During a note the logger accepts measurements and explicitly addressed commands only. It never saves note audio. **Include media titles** is a separate choice.
* Each completed turn including a wake without a command asks **Did you mean to wake Rider Notes?** A silent Android notification offers **Yes · TP** and **No · FP**. Dismiss it to review later. Only the six newest questions stay in the notification tray. With notifications disabled or while driving, review the list when parked. Opening the main app can end hands-free as usual. Rating from a notification does not open it.
* In **Details and review**, label the wake separately from the command. If you said Hey Notes and the app missed Record, choose **TP** and **Missed**. If narration woke the app, choose **FP** and identify the environment. **Unsure** keeps it pending. Add what you actually said or heard. A Back question and its amount stay together. For clips, review audio privately before sharing.

Events stay in private no-backup storage. Turning logging off retains previous reviews. Delete one event from Details or clear all local events. At 500 events, 96 MiB of log data or low free space, export and clear local events before continuing. Only completed events are persisted. A process kill during a turn can lose that turn.

### Mark a missed wake (FN)

1. Enable **Save missed wakes (FN)** before starting hands-free. This separate opt-in keeps the latest five seconds of idle wake microphone audio in memory, even when audio for detected wakes is off. Other voices and media can be audible. Anyone with access to the notification action may be able to save a clip while the phone is locked.
2. While safely stationary, say a wake phrase. If you hear no acknowledgement, promptly tap **Missed wake** on the active banner or expand the ongoing listening notification and tap the action directly. Tapping the notification body can end listening. Android notification settings control lock-screen availability.
3. Wait for **Missed wake saved · FN**. This marks one event and consumes the buffer. A recent start, earlier mark, interruption or mic change can shorten the clip. The app rejects stale, very short or duplicate taps. It cannot mark during a note, command, cue, cooldown or suspension. It does not pause media, request a command or ask for a TP/FP rating.
4. After stopping, open **Show wake log → Filter events**, select **FN**, apply the filter and open **Details and review**. Play the clip, select the intended phrase and environment, add any observations and save. Leave the phrase unknown if unsure. If the detector responded late or the clip missed your phrase, delete that FN. If the wake succeeded but the command failed, rate the detected wake **TP** and the command **Missed**.

Use **Missed wake phrase (FN)** at the top of the review to select **Hey Notes**, **Rider Notes**, **Panda Notes** or **Tik-Tik Notes**. Save to display the phrase in the event title and include it in the export. Choose **Clear phrase** and save to remove the title while keeping the FN and its distance.

The timestamp and playback sample describe when you marked the event. An observed rejection near the mark can provide a clue. It may belong to another sound. The app preserves the entire clip and only estimates a possible phrase region when a distinct level rise is present. Enrollment comparisons use the selected phrase and recorded microphone. No recognition decision is inferred from silence or from a loud sound.

### Add an approximate distance

In **Details and review**, open **Distance to phone (optional)** for any event, including a missed wake. Estimate the distance from your mouth to the phone at wake time, even when using a headset. Choose under 20 cm, 20–49 cm, 50–99 cm, 100–199 cm, 200–299 cm, 300 cm or more, **In pocket** or **Unknown**. Tap **Save review**.

Tap **Use last** to reuse the last range you saved on this phone. Opening a review or rating a notification leaves the distance unchanged. Selecting **Unknown** and saving clears the shortcut. Older events stay unknown until reviewed.

Each exported event includes `review.distanceRangeCm`, also listed in the ZIP manifest. Distance is included even without audio or enrollment data. The comparison report groups events by the saved range. **In pocket** records the phone's placement separately from the measured microphone route.

### Select, export or delete events

Stop listening and open **Home → Hands-free listening → Show wake log**.

1. Choose **Filter events**. Combine TP, FP, FN and Unreviewed as needed. Choose All outputs, Loudspeaker or Bluetooth. The output describes playback routing. A Bluetooth event can still use the phone microphone. Other or unknown outputs appear under All. Choose All dates, Today or a custom range including both dates in the phone's local time.
2. Tap **Show** to apply. Check individual events on any page or use **Select all matches**. Changing filters clears the checkmarks. The app preserves selections when moving between pages.
3. Use **Export selected** for checked events. Without checkmarks, **Export matches** includes every matching page and **Export all events** includes the entire unfiltered list. Confirm the counts and review the included events. If ratings change during confirmation or destination selection, review the selection and try again.
4. The unencrypted ZIP includes transcripts, reviews, device settings, event measurements and collected media details. **Include saved voice clips in ZIP** and **Include enrolled phrase statistics** start off for each new export. The first includes existing wake, missed-wake and command clips. The second includes summaries of all phrases in the linked enrollment snapshots and available personal voice comparisons. Review the content before sharing.

Choose a destination.

* **Save ZIP to phone** opens the Android file picker. Choose Downloads or another writable location. The app reads back the new file to verify the copy.
* **Share ZIP** opens the Android chooser with one read-only ZIP. Select a recipient in an app that accepts ZIP files. Opening the chooser does not confirm delivery. Cleanup of the temporary sharing copy is scheduled after one hour. If the sharing cache is full, save a ZIP instead.
* **Send to Cloud 1** places a fresh ZIP in **RiderNotes-WakeLogs** inside the linked primary folder. **Choose another parent folder** creates the same subfolder elsewhere. Folder exports verify the provider's readback. Your provider may still need time to upload. Note sync, mirroring and access permissions stay unchanged.

**Delete selected** removes only the checked local events and their clips after confirmation. Use **Select all matches** first to delete a filtered group. **Delete event** is available in Details. **Clear local log** is available on an unfiltered list without checkmarks. Deletion leaves your notes, personal voice enrollment and previously exported or shared copies alone. Exporting never deletes your originals. Wake logs are separate from automatic note cleanup.

### Compare exports

Start with the same phrase and settings in a quiet room, then with spoken media through the phone speaker, then on Bluetooth. Keep your distance and media volume similar across repeats. Label unintended wakes during playback too. Compare one change at a time. Background is estimated in microphone dBFS, including any playback and speech. The estimate cannot establish who spoke. The optional spectrum overlap measures similarity of frequency bands. It is not a probability that the speaker is you.

Extract **manifest.json** for the event index and **comparison.json** for reviewed groups. Both cover only the included events. Each **events/&lt;id&gt;/event.json** carries its label and available results. With enrollment statistics enabled it can also point to a summary in **references/**. The app compares matching saved phrases on the same input. It never exports raw voice templates. Original enrollment audio was not retained. The in-note grammar has no personal voice evaluation.

For several exports, run this from the repository with Python 3.9 or later.

```powershell
python scripts/analyze_wake_logs.py first.zip second.zip --output report.json
```

The report counts each event once, separates wake labels from command mistakes and estimates which reviewed phone-speaker detections would fall below a stricter threshold. Manual FN events stay out of that simulation and out of precision, TP/(TP+FP). Reported recall, TP/(TP+FN), depends on marking every miss and reviewing every detection. Missing reports can make it look too high. Keep a separate tally of attempts and session length for controlled tests. No analysis changes the active model or thresholds.

## Try it on your phone

1. Stop listening. Open **Home → Hands-free listening → Show settings**.
2. Under **Personal Voice Signature**, enable **Enhance wake phrases and commands with my voice**. Open **Enroll / test my phrases** and save five clean **Hey Notes** samples with the **phone mic**. Existing saved samples continue to work. A draft does not count. Train headset commands separately if diagnostics show the headset mic after the chime.
3. Enable **Experimental beamforming** to try two phone microphones and **Higher wake and Stop sensitivity** to enable the extra acoustic check for a soft interruption. Higher sensitivity can also cause extra wakes.
4. Leave **Only my saved wake phrases** off until the phrase works. Turning it on limits idle wakes to saved phrases on the current microphone and disables one-step Back. You can still say Back and a number after the chime. In pocket mode, a headset without a saved wake will stay idle with this restriction enabled.
5. On Android 12 or later, **Google on-device command fallback** checks for the English (US) model. If the device offers a download, use **Download English (US) model** and keep Settings open while it runs. The local decoder and Scrib can work without it.
6. Start listening again. Say **Hey Notes**, let the chime finish and then say **Pause**, **Play** or **Back twenty**. Commands spoken during the chime are intentionally excluded.

## Minimum wake level on the phone speaker

On Android 13 and later, stop listening, open **Home → Hands-free listening → Show settings** and turn on **Minimum wake level (phone speaker)**. Start with **−45 dBFS** and restart listening. The switch is off by default. You can adjust it from −60 to −20 dBFS in 1 dB steps.

* **Higher wake and Stop sensitivity** changes the keyword detector’s acoustic threshold from 0.25 to 0.15. A candidate scoring 0.20 clears the more sensitive threshold. The score measures how closely the sounds match a keyword. Microphone volume and speaker identification use separate checks.
* **Minimum wake level** checks a recognized phrase before the chime and any wake-triggered media pause. At least five 20 ms frames in a 300 ms interval must reach the selected level. The app measures the original channel or beam before applying extra gain for quiet speech. A click alone cannot pass. Echo and other voices can still contribute to the measured level.
* This applies when the built-in mic and phone speaker are confirmed, including when playback is idle and when a wake phrase opens a command window during a hands-free note. Bluetooth, other headsets, and unconfirmed routes bypass the check. Direct recording stop and exit commands and the one-step Back shortcut keep their existing controls.
* The two-second speaker dip still responds to possible speech. A dip can occur even if the wake is later rejected. **Minimum command level** applies separately after the wake chime.

When the recognizer supplies word times, only complete frames inside the matched words count. A louder sound in the gap between words cannot supply those frames. When reliable word times are missing, the check uses up to the last 1.5 seconds of the same input. Speech overlapping the phrase can still affect the result.

In **Show diagnostics**, compare **Phone wake minimum** with the measured level. If your own quiet phrases are ignored, move toward −50 dBFS. If soft background phrases wake the app, try −40 dBFS. Change one setting at a time and restart listening. Try Bluetooth with the same setting to verify bypass. If there is no candidate at all, the level check has no new result to display.

## Hands-free timing on the phone and Bluetooth

* Wait for the full wake chime. There are four seconds for a command after the audio tail clears. If the app hears something unclear, the original deadline stays in place. Two descending beeps end the window. There is no spoken retry or suspension message. Previously playing media can resume while idle wake detection cools down for five seconds.
* A wake during a note has the same four-second command window and timeout tone. On timeout, dictation continues. An explicit **Back** without an amount still starts a separate 15-second question.
* **Minimum command level** applies to commands and rewind amounts after the chime. Speaker playback can raise the effective level above your selection to account for residual audio. Wake phrases use wake sensitivity and any applicable enrolled voice checks.
* A hands-free recording saves after five seconds without detected speech from microphone start or the last speech. An uncertain word onset gets up to half a second to qualify. A wake or continuation question suspends the silence timer. If the speech detector fails, use the normal stop command. The six-minute recording limit still applies.
* After **Recording ended**, the app requests playback of the same linked item if it was playing before the wake. Calls defer playback. A previously paused item stays paused.

To check both routes, play an audiobook and try silence after the chime, an unsupported word, and **Record** followed by five quiet seconds. Repeat with a pause shorter than five seconds between sentences. Check for one timeout tone, one saved note per recording, and playback resuming on the same item. Repeat with the player paused to confirm it stays paused.

### Switching players and chapters

* Start another player during the four-second wait. The descending tone should leave that player alone. The app should skip the earlier resume while another player is active.
* Say **Record** after changing the identified chapter during the wake. Recording should be refused if the original item is gone or another player is active. Try again on the new chapter. A Bluetooth player that paused during a slow microphone switch can still link to its original item.
* After a linked note ends, pause the audiobook as soon as it resumes. Wait five seconds and check it stays paused. The app stops retrying after one successful Play request. An explicit **Pause** that ends a note also keeps it paused.
* An explicit standalone note has no linked player to pause or resume. The separate experimental automatic individual recording and voice filters are outside this branch.

## Pocket listening with Bluetooth

In **Home → Hands-free listening → Show settings**, enable **Handle hands-free when the phone is in a pocket**. Leave **Use Bluetooth mic when media is paused or idle** on to listen through the selected headset. Turning off that second option ends listening on pocket entry. The master switch keeps its saved value and defaults to off.

* With the screen off and the proximity sensor near, light must stay **below 2 lux for 2.5 seconds**. Exactly 2 lux does not qualify. Light above 4 lux, a far reading or screen on clears the pocket state after one second.
* With Bluetooth selected, the app retries a missing sensor reading once. If the light sensor has not reported since screen-off, a new near reading held continuously for five seconds can confirm a pocket. A fresh light reading restores the normal light thresholds. A far reading or screen-on cancels the fallback. Darkness alone cannot enable the microphone.
* The app checks the selected audio output once at screen-off. Media-session and headset inventory checks start after pocket confirmation and stop on removal. If a pause leaves the media route empty, the app can reuse a recent selection only while that same headset is still the sole matching communication device. There is no 30-second timer or pre-pocket playback polling. Even after a long pause, allow about 5.5 seconds from covering the locked phone (2.5 seconds to confirm the pocket plus 3 seconds of quiet), then allow the headset to connect. A gap during sleep restarts only the quiet check. If media is playing at entry, the idle mic closes and you hear “You are in pocket mode” once. The notice requests temporary audio focus. Your player may pause briefly. Rider Notes sends no Pause or Play commands for this notice and starts checking for quiet only after the notice ends. After more than three seconds of confirmed quiet, the selected headset can take over without restarting hands-free. The original session deadline still applies.
* If **Last screen-off reading** shows that your phone misses the proximity or light reading, try **Use pocket mode whenever the screen is off**. This optional setting bypasses both sensors. Every screen-off period lasting 2.5 seconds then counts as a pocket, including on a desk. Turn on the screen for one second to exit.
* Bluetooth signal-strength checks stop and any distance warning clears as soon as either entry check starts. If entry is interrupted, checks restart. After confirmation, a missing sensor reading keeps checks off. After confirmed removal, the saved weak-signal setting applies again using fresh readings. Headset connection and actual microphone routing are still checked in the pocket.
* Standalone recording uses the same headset. Starting media during Bluetooth listening, saying Play successfully, a confirmed headset loss or a call ends hands-free. Taking the phone out while still listening returns to phone wake detection.
* To check the result, look under **Show diagnostics** for **Last pocket check** after removal or **Last Bluetooth / pocket status** after stopping. Check for **Bluetooth mic verified**. A pending route or an unavailable playback reading is not a successful switch. Test once after a long pause and once with media playing. In the second test, wait through the announcement, pause playback using the headset and look for **Bluetooth mic verified**. Repeat while an away warning is active. Verify that only a new weak signal after removal can trigger another warning. Finally, restart playback while the Bluetooth mic is listening to check the normal exit.

## Wake phrases during phone-speaker playback

On Android 13 or later, **Lower phone speaker for wake phrases** is on by default in hands-free settings. During playback through the built-in loudspeaker, a sustained rise in microphone sound can lower media even if the speech classifier is uncertain or unavailable. A strong speech onset can trigger the dip sooner. The reduction is up to two steps on a 15-step phone for up to two seconds. **Show diagnostics** reports the confirmed output and the volume change Android reported. Playback continues. With continuous narration, the app also checks a short clip around the voice rise for a wake phrase. The ordinary wake and saved-voice requirements still apply. If the words do not match, the timer restores the level automatically.

With a steady background, a clear sustained increase can now lower the speaker after four 32 ms frames even when the speech detector misses your voice. Quieter rises still need six frames. This is the detection interval. Device volume changes may take longer.

On an accepted wake, Rider Notes remembers the local player and item, requests a temporary pause and asks for transient audio focus. It checks for quiet before restoring the level for the chime. After a second without confirmation the chime can still use audio focus. A player that ignores both requests may mask it. See **Wake audio focus** and **Last wake cue** for the result. A cancelled interaction releases the temporary pause. An explicit Pause takes precedence. Selecting a headset disables speaker playback commands.

For a linked speaker note, enable notification access for Rider Notes and use a player that exposes its current item and Android media controls. Say **Hey Notes**, wait for the full chime, then say **Record**. The app verifies a stable pause and live phone microphone input before **Media mode**. Speak after the beep. Early microphone frames, including the prompt and beep, are discarded. If playback restarts during the beep, wait for the repeat beep. During the note Rider Notes checks the same player and reissues Pause if needed. The usual stop commands and recording limits apply. After **Recording ended**, the app requests playback of the original item if it is still paused on the phone speaker and no other player is active.

To check a failure, open **Log → Copy results**. A successful handoff shows **Speaker media paused · phone microphone verified before Media mode** followed by **Recording started using**. Try a manual track change during setup, a player that resumes on focus gain, a failed wake, and then ordinary Bluetooth playback to check that the phone guard stays off.

The change affects the phone's media volume, including other apps using it. To protect manual adjustments, Rider Notes restores only if the same phone speaker is still selected, unmuted and at the reduced level. A route change, like connecting headphones during the dip, can leave the phone speaker at the reduced level. Fixed volume, a near-muted speaker and an unverified output skip the dip. The option is independent of echo reduction. No new voice is enrolled. A louder part of a recording can still sound like someone speaking nearby.

Try a non-wake phrase while an audiobook is playing, then wait for normal volume and a short break before saying **Hey Notes**. In **Show diagnostics**, compare **Last accepted wake**, **Last wake cue**, and **Wake audio focus**. A volume dip only indicates that speech was heard. Check the age of the accepted wake to distinguish a new attempt from a previous one. Repeat with the volume buttons during the dip to check that your adjustment wins.

## What changed

* The live keyword detector keeps the original waveform. A separate bounded phone worker can check soft speech even on one microphone. Three of five 32 ms speech frames can schedule a check. They cannot accept a wake. Complete literal phrases have a second chance without enrollment. Untrained text aliases cannot use this path. Existing registered phrases still require their speaker checks.
* Explicitly mapped, independent phone channels can yield up to two candidate delays. The app compares arrival time and shared energy every 32 ms, reduces competing frames within each beam and checks the candidates independently. Duplicate names can be resolved through Android microphone groups and indices. Mixed channels, duplicate or unverified inputs fall back to mono. A delay is a direction cue, and level is a loudness measurement. Neither provides distance or proves who spoke.
* With a saved phone wake, one short intervening filler can be isolated when the outside words have similar levels and the middle has a different delay, or is much quieter on mono. A stricter acoustic check can also try two voiced regions separated by a 120–400 ms quieter sound when the higher sensitivity setting is on and the transcript is missing or fragmentary. This extra check applies to Hey Notes only. Both checks use one short capture, rerun the keyword detector from scratch and require matching speaker and spectrum evidence. The app never concatenates separate sessions or microphone routes. Simultaneous, equally loud speech can still defeat the checks.
* A quiet enrolled phrase that previously failed before speaker comparison gets a bounded gain retry on a copy. Existing speaker thresholds remain in force. A measured speaker mismatch cannot borrow the surrounding conversation for a whole-clip retry.
* After confirmed headphone cue completion the acoustic drain is 20 ms. Speaker and uncertain outputs keep 120 ms. Short commands can qualify with three speech-positive 32 ms frames above the chosen threshold. A sustained level rise also works without the speech model. The endpoint compares the room level with sustained speech on the command microphone. It normally waits for a 500 ms break. If quieter dialogue continues, five consecutive voice frames can establish a foreground level. A drop of at least 15 dB to −44.4 dBFS or quieter for 700 ms can then finish the command. A new voiced onset after a pause restarts this interval. Both paths preserve the full clip. Three seconds without an endpoint discards that clip.
* The local decoder gets first chance. One bounded level-adjusted retry can recover a quiet command. If words remain unclear, Scrib and the optional Google ML Kit Basic recognizer can check the same complete clip concurrently. The first accepted result closes the window. A failed speaker check rejects that clip. No partial transcript triggers an action. Google has up to 2.2 seconds and post-chime Scrib has up to four seconds. Both must finish before the original command deadline. Existing recording and inline Back paths stay separate.
* Google receives only completed command audio in an on-device memory pipe. The SDK never opens the mic here. There is no cloud speech fallback. ML Kit can send usage and performance metrics. Model availability varies by device. See [Google speech recognition](https://developers.google.com/ml-kit/genai/speech-recognition/android), [data disclosure](https://developers.google.com/ml-kit/android-data-disclosure) and [microphone metadata](https://developer.android.com/reference/android/media/MicrophoneInfo).

## Reading the result

* **Experimental beamforming** checks Android's built-in microphone inventory, known positions, advertised channel counts, rates and unprocessed capability. On the wake path it can try two channel indices on a wider input, unprocessed capture where supported, and standard recognition stereo. Loudspeaker filtering takes priority during internal media playback. The app requires a verified direct pair at 16 kHz. A published list of three microphones or a native rate of 48 kHz cannot by itself establish two independent app channels.
* A Bluetooth chime describes output. **Post-cue capture** identifies the actual input. With compatible earphones on Android 12 or later, the app requests a matched Bluetooth communication microphone, verifies routing and waits for audio before the chime. In normal mode an unavailable headset mic can fall back to the phone. Pocket Bluetooth mode requires the headset. A mid-command switch cancels the attempt instead of joining audio from two microphones.
* **Partial** text is provisional. For a standalone Stop after the chime, speech evidence and a 384 ms break or 576 ms sustained drop can start the final check sooner. Only a complete supported command that clears the applicable voice check can act. **Command decision** shows that check. **Player action** shows the media app's response.
* Outside recording, Stop means Pause for media controlled by the phone. It cannot pause an unrelated PC video. A playing item is remembered before the wake chime. After the pause cue releases focus, the app checks that same item for a stable pause for 300 ms, allows at most one corrective pause if playback returns and reports failure if it cannot confirm the result. During an active note, use the wake phrase and Stop to end and save the note.

**Show diagnostics** reports the active wake route, microphone mapping, word levels and available voice and delay comparisons. The **Post-cue capture** line preserves the command route, strongest frame, effective threshold, peak speech probability and capture outcome when listening returns to the phone. Low levels point to admission. A missing speech break points to continuing sound. A transcript with a negative speaker decision points to enrollment or voice evidence. Speaker resemblance and the probability that a frame contains speech are different measurements.

## Verification

For a repeatable device check, use ten attempts at the same distance under each condition. Keep a separate count of chimes and correct actions. Record the command mic and selected decoder. Check a quiet room, PC dialogue, speech in the gap, the headset route and screen lock. Include a background-only run and a different speaker saying the wake. Check that Back twenty never becomes a default rewind and that the same command cannot fire twice.

Development probes used four synthetic Flite voices and five commands at −50 dBFS with an independent greedy decoder and the bundled model weights. A bounded gain retry changed exact command transcripts from 1/20 to 8/20 in quiet and 1/20 to 2/20 with competing speech. The independent decoder missed the exact three-word interrupted transcript in eight synthetic trials. That motivated an additional acoustic path. These small probes exclude the Android keyword implementation, real microphones, Google, Scrib, aliases and action dispatch. They cannot predict phone accuracy.

A separate capture simulation used the bundled Silero model, a −60 dBFS gate and synthetic commands at −38 dBFS. With steady −55 dBFS noise, 20/20 clips reached an endpoint compared with 0/20 before. With −56 dBFS dialogue, 19/20 reached an endpoint compared with 0/20. With much louder −44 dBFS dialogue, none reached an endpoint. This measures delivery to the decoder only. No dialogue-only or noise-only clip in these two sets of 20 reached an endpoint.
