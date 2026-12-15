# Headphone signal guard, spoken status, and pocket detection

This diagnostic tests whether this phone can return fresh signal responses for a
headphone connection that Android already knows is connected. It is an experiment
on `milestone-17.1-headset-signal-diagnostic`, based on working commit
`36e0618dc1b68d9b8b1181206eb032c09797f36f` of `milestone-17.1-openwakeword`.

The optional automatic warning now uses the controller-query method for confirmed
Classic Bluetooth audio routes, across headphone brands and addresses. There is
no per-device registration or binding. Explicit BLE audio routes retain the BLE
method and dBm thresholds. Pocket detection combines proximity and light with
timed entry/exit; its existing Bluetooth listening pipeline still applies. Diagnostic samples themselves
never enter the live hands-free policy; a separate reader obtains fresh samples
when listening starts.

## Run the test

1. Build and run this branch using the existing Android Studio project and its
   usual signing key. Keep the existing app and its data installed.
2. Connect the AeroFit Pro through Android Bluetooth settings as usual. For the
   first test, connect only that headset to this phone.
3. In Rider Notes, end hands-free listening if it is active, then open
   **Hands-free listening → Show diagnostics**. Recording must also be idle.
4. Tap **Run headphone signal test (15 s)**. Grant **Nearby devices** permission
   if requested. If more than one headset is connected, choose the headset by name.
5. Keep Rider Notes visible and the phone stationary. Begin beside it; walk a few
   steps away wearing the headphones, then return during the test. There is no
   need to force a disconnection. The test can finish earlier if no response is
   available.
6. Tap **Copy report** and send the full text for analysis. Include whether audio
   was playing during the test and whether playback remained normal.

The report includes the phone model/Android version, selected headphone name and
address, confirmed audio profiles, timing, raw RSSI responses and callback status.
It stays in memory; copying is manual. Starting another test replaces it. The UI
also lets you stop the test. Hiding diagnostics, leaving the foreground, starting
hands-free, or leaving the settings composition cancels it.

## Use the common warning rule

After installing this update, connect any compatible Bluetooth headphones normally
and enable **Hands-free listening → Show settings → Pause when Bluetooth signal
is weak**. A diagnostic run is optional; no per-headset setup is required. No
headset name or address is hardcoded in the source.

Start hands-free listening normally. For confirmed Classic Bluetooth audio routes:

| Decision | Rule |
| --- | --- |
| Pause hands-free listening | Distinct, fresh raw readings remain **strictly below −16 for more than 6 seconds**. |
| Resume hands-free listening | Distinct, fresh raw readings remain **strictly above −5 for at least 3 seconds**. |
| Between those thresholds | Keep the confirmed state and reset any unfinished confirmation timer. |
| Missing, failed, stale, or unidentified readings | Break pending confirmation. Preserve an already confirmed pause until valid recovery or a confirmed route change. |

The guard uses measurement timestamps, not the number of polls. A stale cached
value cannot complete the six-second condition. Samples older than 2.5 seconds,
or gaps greater than 2.5 seconds, cannot bridge a confirmation interval. The raw
sentinel-looking values 127 and −128 are not usable confirmation evidence.

The optional guard pauses listening and announces: “Hands-free mode is temporarily
suspended. You appear to be more than three metres away from your phone.” This is
an approximate proximity message, not a measured distance. On recovery it says
“Hands-free listening resumed.” The existing announcement path temporarily pauses
controllable playing media, speaks, and restores the same media that it paused.
It also speaks when no media is playing; it does not start previously paused or
idle media. If known playing media cannot be safely paused/restored, or a pause
request remains unconfirmed at the bounded deadline, spoken feedback is skipped
and the existing status/notification remains available. Command/recording
ownership behavior is retained. The reader
continues during temporary suspension so returning near the phone can resume the
same hands-free session; the original session expiry still applies.

Calls retain priority. Existing call detection ends hands-free in every mode,
including when the optional pocket setting is off. A call requires starting
listening manually afterward. Guard speech checks for a call again before starting
and immediately before speaking; cancellation stops speech, and media restoration
already defers while a call is active.

The reader automatically follows the confirmed selected audio route. Selecting a
different headset starts with new evidence; addresses are used only to establish
identity and reject stale callbacks. The route's audio type selects Classic/raw
or BLE/dBm, without guessing from a device name or numeric reading. Unknown or
disconnected routing cannot silently switch raw readings into the LE policy.
The optional weak-signal setting is read when a hands-free session starts.
Restart listening after changing session settings.

Automatic RSSI reads require both a live hands-free session and a confirmed
connected Bluetooth audio route. Stopping hands-free releases the reader. A
confirmed headset disconnect or switch to phone audio also closes the reader;
the active hands-free session keeps only passive route checks to detect a return.
An unknown route pauses signal requests. Temporary weak-signal suspension is part
of the same live hands-free session, so monitoring continues for recovery while
Bluetooth audio remains connected. The separately requested 15-second diagnostic
is a manual test and never runs automatically.

These are provisional common raw thresholds, not a calibrated distance. AeroFit
Pro is the headset tested on the user's phone so far; support on other earphones
must not be described as already verified.
The user's OPPO A301OP / Android 13 tests returned 15 successful responses both
without media and during playback. The media sequence was:

```text
0, 0, 0, 0, -2, -10, -5, -8, -12, -17, -20, -18, -16, -18, -17
```

That sequence establishes changing responses during playback. The screenshot does
not establish return/recovery behavior or an exact distance. A policy test uses
explicitly synthetic one-second spacing for that sequence; it does not confirm the revised
away rule: the values are not strictly below −16 for more than six continuous seconds. The recovery threshold is an initial setting
to verify on the phone.

## Clearer spoken announcements

Version `0.2.1-milestone17.1-bt-guard2` and later select the highest reported quality among
installed offline English voices, preferring the default/locale and lower latency
when quality is tied. Speech rate is 1.05 and pitch is 1.02, keeping delivery close
to natural speech with slightly brisker articulation. These are engine requests;
the audible result still depends on the installed voice.

Each utterance uses its own generated audio session and requests a modest
200-millibel (+2 dB) loudness effect. If that effect is unsupported, speech uses
ordinary full per-utterance volume. The effect is released on completion, stop,
cancel, error, and timeout before media restoration. No shared stream volume is
changed. Existing call checks and pause/announce/restore behavior apply.

## Pocket sensitivity and timers

With **Handle hands-free when the phone is in a pocket** enabled, the active
hands-free session listens to both the proximity and ambient-light sensors.

| Condition | Pocket decision |
| --- | --- |
| Screen off, proximity NEAR, and light **strictly below 3 lux** | Enter after the condition lasts **2.5 seconds**. |
| Light **strictly above 4 lux**, proximity FAR, or screen on | Leave after a clear condition lasts **1 second**. |
| Screen off, NEAR, and light between **3 and 4 lux inclusive** | Hold the confirmed state and cancel an unfinished transition timer. |
| Missing or invalid sensor evidence, without another explicit clear condition | Wait, cancel the pending timer, and retain the confirmed state. |

Both usable sensors are required for pocket entry. A blocked proximity sensor
alone does not establish a pocket. Valid on-change readings remain valid until
replaced or the session stops; an unchanged sensor does not have to send a
continuous stream. Pre-registration, duplicate, out-of-order, and future sensor
events cannot be used as fresh changes.

**Show diagnostics → Last Bluetooth / pocket status** includes NEAR/FAR, the
reported proximity value and sensor maximum, light in lux, and screen state. The
proximity value is labelled as a sensor report because some phones expose only
near/far states rather than a precise distance in centimetres.

A lit car holder with light above 4 lux clears pocket detection after the exit
timer, even if proximity remains NEAR. A dark closed compartment that reports
NEAR and below 3 lux can still look like a pocket to these sensors. Compare the
diagnostic readings in the actual holder and pocket; the light threshold cannot
establish a physical gap or identify the type of enclosure.

The existing pocket pipeline still requires a usable Bluetooth microphone and
more than 3 seconds without media for standalone listening. Entering a confirmed
pocket with media active or without a usable headset ends hands-free according
to that existing policy. Clearing pocket detection cannot restart a session that
already ended; start listening manually afterward.

### Android Studio terminal

From the existing project directory, with local work committed or otherwise saved:

```shell
git fetch origin
git switch milestone-17.1-headset-signal-diagnostic
git pull --ff-only origin milestone-17.1-headset-signal-diagnostic
```

Then sync Gradle and run the `app` configuration. If Android Studio builds are
signed differently from a downloaded CI APK, use the usual Studio build for an
in-place update; do not uninstall the existing working app to try this test.

To return to the ordinary development branch, switch to
`milestone-17.1-openwakeword` and build/run it with the same signing key.

## What the result means

| Report | Interpretation |
| --- | --- |
| Successful, changing raw values | Evidence that this path returns data. Transport and units remain unverified; the common raw threshold is an empirical setting, not a distance conversion. |
| Successful values that remain zero | Preserved as raw evidence. Zero is not labelled strong, weak, missing or a particular distance. |
| Request accepted but no response | The API accepted the call; it did not provide a usable measurement within the time budget. |
| Request never accepted | The client-registration/query path did not become available on this phone during the test. |
| GATT connection callback reports an error | Expected on the researched AOSP path; it is logged separately from the independently checked audio-profile connection. |
| Selected headphone connection no longer confirmed | Stop instead of reading another device or treating it as a weak-signal measurement. |

The scan entries previously labelled `EF-R3P90810` and `Android Device` are not
used to infer anything about the AeroFit Pro. The diagnostic selects actual
connected A2DP/HFP devices by their Android Bluetooth address.

## Implementation and limits

The legacy production method waits for a connected LE GATT endpoint before
requesting RSSI. Classic audio connectivity does not establish that endpoint. The
diagnostic and the common Classic-headphone method instead use the public `connectGatt` API
with `autoConnect=true` and an explicit `TRANSPORT_BREDR`, then request RSSI without
requiring a GATT-connected callback.

In Android 13 AOSP, client registration precedes the failed background BR/EDR GATT
open, and a registered client can issue a controller RSSI query for an existing
ACL. This is an implementation-dependent experiment, not a documented SDK
registration-only feature or a guarantee about an OEM Bluetooth stack. There is
no AUTO transport fallback, scanning, pairing, service discovery, audio routing,
microphone use, preference write or media-control operation.

The requested GATT transport does not establish the provenance of the response:
the native RSSI lookup can prefer an existing LE link for the address. Connected
BR/EDR HCI RSSI and LE RSSI also have different meanings. The report therefore
does not assert dBm, calculate distance or reuse the production LE thresholds.
The live sample has an explicit source and separate raw/dBm fields. The policy
wrapper never feeds the unused value field into the other scale's policy.

Radio calls and cleanup run on one shared serial worker so slow Bluetooth IPC
cannot block the screen. A worker-owned lease prevents diagnostic and production
clients from coexisting; production takes priority. Each production session has
one GATT slot and chooses raw or LE before opening it. Session invalidation on
Stop/disposal fences late callbacks. An IPC
call already in flight cannot be interrupted; cleanup resumes when it returns.
Late GATT callbacks close their own stale client again to cover registration that
completes after the first `close()`.

The diagnostic timing policy allows one pending read, at least one second between accepted
read attempts, a three-second response timeout, a bounded registration retry and
a 15-second sampling deadline. It preserves raw values and statuses, including
zero. The unit tests cover these timing and cancellation boundaries; phone and
headset behavior still requires the report from an actual device. Live raw reads
run approximately once per second and retain the existing bounded connection
attempt budget; a failed reader is not repeatedly reconnected in the background.
Restarting hands-free retries an unavailable reader. Tests also cover raw guard
duration boundaries, gaps, stale/duplicate values, source separation and headset
identity changes.

### Primary references

- [Android 13 BluetoothGatt](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/android13-release/framework/java/android/bluetooth/BluetoothGatt.java): registration, RSSI dispatch and client cleanup.
- [Android 13 GATT API](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/android13-release/system/stack/gatt/gatt_api.cc): background BR/EDR connection rejection.
- [Android 13 ACL implementation](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/android13-release/system/stack/acl/btm_acl.cc): transport selection in `BTM_ReadRSSI`.
- [Bluetooth Core 5.4, Vol 4 Part E §7.5.4](https://www.bluetooth.com/wp-content/uploads/Files/Specification/HTML/Core-54/out/en/host-controller-interface/host-controller-interface-functional-specification.html): connected BR/EDR and LE RSSI semantics.
- [Android position sensors](https://developer.android.com/develop/sensors-and-location/sensors/sensors_position): proximity may report distance or only near/far.
- [Android environment sensors](https://developer.android.com/develop/sensors-and-location/sensors/sensors_environment): ambient light is reported in lux.
- [Android TTS Voice](https://developer.android.com/reference/android/speech/tts/Voice): reported voice quality, latency, and network requirements.
- [Android TTS Engine](https://developer.android.com/reference/android/speech/tts/TextToSpeech.Engine): installed voice features, per-utterance volume and audio session identifiers for effects.
- [Android LoudnessEnhancer](https://developer.android.com/reference/android/media/audiofx/LoudnessEnhancer): audio-session effect and target gain in millibels.
