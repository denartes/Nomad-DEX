# NomadDEX

NomadDEX is a standalone native Android application that pairs with the device's Wireless debugging service, runs Samsung DeX activation under the explicitly authorised Android shell identity, and displays the discovered desktop in a fullscreen Android `SurfaceView`. It does not require root or another app. Wireless ADB pairing currently requires Android 12 or later.

## Build

- Open this directory in Android Studio, or install JDK 17, Android SDK platform 37, and Gradle 8.13.
- Build with `./gradlew assembleDebug`.
- The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Android's debug build is signed with the standard debug key.
- GitHub Actions builds this APK for pushes, pull requests, and manual runs. Download the `nomaddex-debug-apk` artifact from the workflow run.

## First run

1. Enable Developer options and Wireless debugging in Android Settings.
2. Open NomadDEX and tap **Open Wireless debugging settings**. Keep the **Pair device with pairing code** dialog visible (split-screen is useful), enter the displayed six-digit code in NomadDEX, and tap **Pair this device**. If the settings screen hides the pairing dialog, use Android split screen or return to NomadDEX while the dialog remains visible.
3. NomadDEX stores its pairing identity in Android Keystore and automatically rediscovers the authenticated shell connection when Wireless debugging is available.
4. Tap **Start DeX**. After the RTSP activation and dynamic desktop discovery, the app opens its fullscreen landscape viewer.
5. Return to NomadDEX and tap **Stop DeX** to end the loopback session.

Android may turn Wireless debugging off after reboot or network changes. Re-enable it in Settings; the app retains its pairing identity and reconnects when the service is available. You can revoke the pairing in Android's Wireless debugging settings.

## Current milestone

The app uses the Apache-2.0 WADB library for same-device wireless pairing, Android Keystore-backed ADB identity, TLS shell authentication, port discovery, and authenticated shell sessions. Its own fixed-command `app_process` service runs with shell UID (2000); the app does not expose a general-purpose shell UI.

The app-process service starts the retained RTSP loopback session and dynamically identifies a non-primary desktop display. Across the app/shell process boundary, the renderer currently uses hardware H.264 encode/decode over an authenticated loopback socket and decodes directly to the fullscreen `SurfaceView`. No video data is sent off-device. The direct cross-process Surface IPC route remains unavailable through the ADB shell transport; this native codec pipeline is the on-device fallback.

The wireless receiver display named `ScrcpyDeX` and Android display 0 are excluded from desktop selection. The app accepts a desktop only when exactly one eligible non-primary display is found; it deliberately fails rather than guessing when discovery is ambiguous. It never silently mirrors display 0.

Samsung's `SemWifiDisplayConfig`, `IDisplayManager`, and hidden display-mirroring APIs are undocumented and firmware-dependent. The code targets the Samsung Galaxy S25 / Android 15 scenario, but cannot claim compatibility until tested on physical hardware. Firmware may reject mirroring or the shell process may not be able to read the installed APK for `app_process` bootstrapping.

Input injection, touch-to-desktop mapping, Quick Settings, display scaling and resolution management, a persistent foreground session, diagnostic export, and local audio routing are not implemented in this milestone. Audio packets offered during RTSP negotiation are drained and discarded; local audio routing is unverified. No physical-device tests have been run as part of this repository change.

## Physical-device checklist

- Fresh install, integrated Wireless debugging pairing, reconnection, and repeated Start/Stop.
- Samsung Wireless DeX activation on Galaxy S25 / Android 15 / One UI 7.
- Verify the receiver display is not selected and the actual desktop display is rendered.
- Hardware-accelerated local streaming, fullscreen/cutout behavior, orientation, and app switching.
- Verify behavior when the renderer, shell helper, or Wireless debugging connection is interrupted.
- Separately test mouse, keyboard, touch, audio playback, and headset microphone before advertising those features.

## References and licensing

- The RTSP activation flow is based on the mechanism in [ScrcpyDeX v2.1.1](https://github.com/Aureliano021/ScrcpyDex/tree/v2.1.1/server), licensed Apache-2.0. The loopback server and desktop selection have been adapted for this Android app. See [NOTICE](NOTICE) and [LICENSE-THIRD-PARTY](LICENSE-THIRD-PARTY).
- [scrcpy](https://github.com/Genymobile/scrcpy) is Apache-2.0 and informed the display-mirroring API investigation; its source is not included here.
- [WADB](https://github.com/trinadhthatakula/WADB) is Apache-2.0 and is distributed as a Maven Central dependency. Its SPAKE2 notice and license are reproduced in [NOTICE](NOTICE) and [LICENSE-THIRD-PARTY](LICENSE-THIRD-PARTY).
- [Dextop](https://github.com/NarYuki/Dextop) is GPL-3.0-or-later and was consulted only as an architectural reference. No Dextop source is included or derived into this project.

Samsung and Samsung DeX are trademarks of Samsung Electronics Co., Ltd. NomadDEX is an independent project and is not affiliated with or endorsed by Samsung.
