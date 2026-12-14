# Headphone signal diagnostic

This diagnostic tests whether this phone can return fresh signal responses for a
headphone connection that Android already knows is connected. It is an experiment
on `milestone-17.1-headset-signal-diagnostic`, based on working commit
`36e0618dc1b68d9b8b1181206eb032c09797f36f` of `milestone-17.1-openwakeword`.

It does not resolve or change the automatic weak-signal warning yet. The existing
BLE monitor, thresholds, pocket behavior, wake words, recording and playback logic
are untouched. These diagnostic samples never enter the hands-free policy.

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
| Successful, changing raw values | Evidence that this experimental path returns data. Transport, units and usefulness still need checking before any warning threshold can be designed. |
| Successful values that remain zero | Preserved as raw evidence. Zero is not labelled strong, weak, missing or a particular distance. |
| Request accepted but no response | The API accepted the call; it did not provide a usable measurement within the time budget. |
| Request never accepted | The client-registration/query path did not become available on this phone during the test. |
| GATT connection callback reports an error | Expected on the researched AOSP path; it is logged separately from the independently checked audio-profile connection. |
| Selected headphone connection no longer confirmed | Stop instead of reading another device or treating it as a weak-signal measurement. |

The scan entries previously labelled `EF-R3P90810` and `Android Device` are not
used to infer anything about the AeroFit Pro. The diagnostic selects actual
connected A2DP/HFP devices by their Android Bluetooth address.

## Implementation and limits

The production monitor waits for a connected LE GATT endpoint before requesting
RSSI. Classic audio connectivity does not establish that endpoint. This diagnostic
instead uses the public `connectGatt` API with `autoConnect=true` and an explicit
`TRANSPORT_BREDR`, then requests RSSI without requiring a GATT-connected callback.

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

Radio calls and cleanup run on a serial worker so slow Bluetooth IPC cannot block
the screen. Session invalidation on Stop/disposal fences late callbacks. An IPC
call already in flight cannot be interrupted; cleanup resumes when it returns.
Late GATT callbacks close their own stale client again to cover registration that
completes after the first `close()`.

The timing policy allows one pending read, at least one second between accepted
read attempts, a three-second response timeout, a bounded registration retry and
a 15-second sampling deadline. It preserves raw values and statuses, including
zero. The unit tests cover these timing and cancellation boundaries; phone and
headset behavior still requires the report from an actual device.

### Primary references

- [Android 13 BluetoothGatt](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/android13-release/framework/java/android/bluetooth/BluetoothGatt.java): registration, RSSI dispatch and client cleanup.
- [Android 13 GATT API](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/android13-release/system/stack/gatt/gatt_api.cc): background BR/EDR connection rejection.
- [Android 13 ACL implementation](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/android13-release/system/stack/acl/btm_acl.cc): transport selection in `BTM_ReadRSSI`.
- [Bluetooth Core 5.4, Vol 4 Part E §7.5.4](https://www.bluetooth.com/wp-content/uploads/Files/Specification/HTML/Core-54/out/en/host-controller-interface/host-controller-interface-functional-specification.html): connected BR/EDR and LE RSSI semantics.
