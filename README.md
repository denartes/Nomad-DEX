# NomadDEX

NomadDEX is a standalone native Android application that pairs with the device's Wireless debugging service, runs Samsung DeX activation under the explicitly authorised Android shell identity, and displays the discovered desktop in a fullscreen Android `SurfaceView`. It does not require root or another app. Wireless ADB pairing currently requires Android 12 or later.

## Build

- Open this directory in Android Studio, or install JDK 17, Android SDK platform 37, and Gradle 8.13.
- Build with `./gradlew assembleDebug`.
- The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Android's debug build is signed with the standard debug key.
- GitHub Actions builds this APK for pushes, pull requests, and manual runs. Download the `nomaddex-debug-apk` artifact from the workflow run.

## Use the app

1. Tap **Start DeX**. NomadDEX checks prerequisites and opens Developer options if Wireless debugging is disabled. A persistent notification tracks setup and provides a resume action.
2. When Wireless debugging is enabled, NomadDEX reuses its saved pairing credentials or discovers the pairing service over mDNS. If pairing is needed, open Android's **Pair device with pairing code** dialog and enter its six-digit code using the NomadDEX notification action.
3. NomadDEX stores its pairing identity in Android Keystore, discovers pairing and connection ports, connects to the shell, starts DeX, and opens the fullscreen landscape desktop. If Android does not return to the app after notification input, tap **Resume Start DeX** in the notification.
4. On later sessions, tap **Start DeX**; pairing is reused and ports are rediscovered. To stop, leave the viewer and press **Stop DeX**.

Progress and the current startup stage appear above the main action. On failure, press **Start DeX** to retry; NomadDEX does not repeatedly reopen Android settings. **Troubleshooting** shows the last detailed error, offers an explicit **Pair Wireless debugging again** action, and provides optional manual port overrides. A local Keystore key alone does not confirm pairing or current device authorization. Existing installations without a recorded pairing result can still try their saved identity.

Android may turn Wireless debugging off after reboot or network changes. Re-enable it in Settings; the app retains its pairing identity and reconnects when the service is available. You can revoke the pairing in Android's Wireless debugging settings.

## Current milestone

The app uses the Apache-2.0 WADB library for same-device wireless pairing, Android Keystore-backed ADB identity, TLS shell authentication, port discovery, and authenticated shell sessions. Its own fixed-command `app_process` service runs with shell UID (2000); the app does not expose a general-purpose shell UI.

WADB 1.0.2 loads the same named Keystore identity for pairing and TLS connection; pairing registers the public key from that identity's certificate. NomadDEX records a successful pairing exchange against the local public-key fingerprint only after WADB returns the device identity. A successful exchange does not guarantee that the device will continue to authorize the key: a later connection failure is reported separately. Samsung-specific TLS interoperability remains unverified without a physical-device retest.

The app-process service starts the retained RTSP loopback session and dynamically identifies a non-primary desktop display. It requests a landscape DeX display resolution matching the phone's physical pixel dimensions, then restores the previous dimensions when DeX stops. Across the app/shell process boundary, the renderer uses hardware H.264 encode/decode over authenticated loopback sockets and decodes directly to the fullscreen `SurfaceView`. Touch, mouse and keyboard events are sent through a separate token-authenticated local socket and injected only into the selected DeX display. No video or input data is sent off-device. Samsung firmware support for changing the DeX resolution and injecting input must be verified on physical hardware.

The wireless receiver display named `ScrcpyDeX` and Android display 0 are excluded from desktop selection. The app accepts a desktop only when exactly one eligible non-primary display is found; it deliberately fails rather than guessing when discovery is ambiguous. It never silently mirrors display 0.

Samsung's `SemWifiDisplayConfig`, `IDisplayManager`, and hidden display-mirroring APIs are undocumented and firmware-dependent. The code targets the Samsung Galaxy S25 / Android 15 scenario, but cannot claim compatibility until tested on physical hardware. Firmware may reject mirroring or the shell process may not be able to read the installed APK for `app_process` bootstrapping.

Touch input acts as a relative trackpad: the persistent cursor starts centered, finger placement/lifting does not reposition it, and movement beyond a threshold applies relative deltas. Android's `GestureDetector` distinguishes confirmed single taps, double-tap-and-hold primary drags, and long-press secondary holds. The first tap is confirmed only when it cannot become a drag; a drag releases the held button directly on touch-up and does not synthesize a click. Two-finger tap/scroll also provide right-click and scrolling. Touch-slop and scroll thresholds are configurable in Troubleshooting. The viewer draws the cursor for touch and physical mouse movement, and forwards physical mouse buttons and keyboard input as mouse/key events to the DeX display. Coordinate mapping accounts for the fitted video bounds and clamps events to the DeX display. Quick Settings, diagnostic export, and local audio routing are not implemented in this milestone. Audio packets offered during RTSP negotiation are drained and discarded; local audio routing is unverified. No physical-device tests have been run as part of this repository change.

## Physical-device checklist

Troubleshooting's recent diagnostics include recognized mouse gestures, cursor coordinates,
and shell-side button injection results (source, display ID, action, action button,
button state, and Android acceptance). A successful injection result is not proof that
a DeX application handled the click; verify primary click, right-click, and dragging
on Samsung hardware. The stream previously stopped its encoder and input listener whenever
the video client disconnected, closing the input socket as a side effect. Video clients
now reconnect independently; the authenticated input listener stays alive until an explicit
stream/session stop and accepts replacement clients. Input clients require a display-specific
`READY` handshake and maintain a ping/pong heartbeat. Input commands are queued in order
for background socket writes; a queue overflow closes the connection and is reported in
Troubleshooting rather than blocking the UI. Troubleshooting also records shell
`app_process` stdout/stderr, exception details, and exit status. Relative pointer movement
is unchanged by the input-connection changes.

- Fresh install, integrated Wireless debugging pairing, reconnection, and repeated Start/Stop.
- Samsung Wireless DeX activation on Galaxy S25 / Android 15 / One UI 7.
- Verify the receiver display is not selected and the actual desktop display is rendered.
- Verify the DeX resolution matches the phone's landscape pixel ratio and is restored after Stop DeX.
- Hardware-accelerated local streaming, fullscreen/cutout behavior, orientation, app switching, touch gestures, mouse, and keyboard input.
- Verify behavior when the renderer, shell helper, or Wireless debugging connection is interrupted.
- Separately test mouse, keyboard, touch, audio playback, and headset microphone before advertising those features.

## References and licensing

- The RTSP activation flow is based on the mechanism in [ScrcpyDeX v2.1.1](https://github.com/Aureliano021/ScrcpyDex/tree/v2.1.1/server), licensed Apache-2.0. The loopback server and desktop selection have been adapted for this Android app. See [NOTICE](NOTICE) and [LICENSE-THIRD-PARTY](LICENSE-THIRD-PARTY).
- [scrcpy](https://github.com/Genymobile/scrcpy) is Apache-2.0 and informed the display-mirroring API investigation; its source is not included here.
- [WADB](https://github.com/trinadhthatakula/WADB) is Apache-2.0 and is distributed as a Maven Central dependency. Its SPAKE2 notice and license are reproduced in [NOTICE](NOTICE) and [LICENSE-THIRD-PARTY](LICENSE-THIRD-PARTY).
- [Dextop](https://github.com/NarYuki/Dextop) is GPL-3.0-or-later and was consulted only as an architectural reference. No Dextop source is included or derived into this project.

Samsung and Samsung DeX are trademarks of Samsung Electronics Co., Ltd. NomadDEX is an independent project and is not affiliated with or endorsed by Samsung.
