# NomadDEX

NomadDEX is a native Android application that requests Samsung Wireless DeX through a loopback RTSP session and mirrors the identified desktop display into a fullscreen Android `SurfaceView`. It uses Shizuku to run Samsung's hidden display calls with the user's authorised shell identity; it does not require root.

## Build

- Open this directory in Android Studio, or install JDK 17, Android SDK platform 35, and Gradle 8.13.
- Build with `gradle assembleDebug`.
- The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Android's debug build is signed with the standard debug key.
- GitHub Actions builds this APK for pushes, pull requests, and manual runs. Download the `nomaddex-debug-apk` artifact from the workflow run.

## First run

1. Install and start [Shizuku](https://shizuku.rikka.app/) using its Wireless debugging setup on Android 11 or later.
2. Install and open NomadDEX, then approve its Shizuku permission request.
3. Tap **Start DeX**. When the RTSP activation succeeds and one non-primary desktop display is discovered, the app opens its fullscreen landscape viewer.
4. Tap **Stop DeX** on the main screen to end the loopback session.

Shizuku's non-root service must be started again after a reboot. Android may also revoke permissions or Wireless debugging access; restart Shizuku and grant permission again when prompted.

## Current milestone

This milestone implements the RTSP loopback activation, a Shizuku user service, dynamic non-primary display discovery, direct mirrored-surface rendering, fullscreen landscape presentation, and Start/Stop controls.

The wireless receiver display named `ScrcpyDeX` and Android display 0 are excluded from desktop selection. The app accepts a desktop only when exactly one eligible non-primary display is found; it deliberately fails rather than guessing when discovery is ambiguous. It never silently mirrors display 0.

Samsung's `SemWifiDisplayConfig`, `IDisplayManager`, and hidden display-mirroring APIs are undocumented and firmware-dependent. The code targets the Samsung Galaxy S25 / Android 15 scenario, but cannot claim compatibility until tested on physical hardware. The current direct-mirror call may also be rejected by some firmware or display security policies.

Input injection, touch-to-desktop mapping, Quick Settings, display scaling and resolution management, a persistent foreground session, diagnostic export, and local audio routing are not implemented in this milestone. Audio packets offered during RTSP negotiation are drained and discarded; local audio routing is unverified. No physical-device tests have been run as part of this repository change.

## Physical-device checklist

- Fresh install, Shizuku pairing/start, permission grant, and repeated Start/Stop.
- Samsung Wireless DeX activation on Galaxy S25 / Android 15 / One UI 7.
- Verify the receiver display is not selected and the actual desktop display is rendered.
- Direct surface rendering, fullscreen/cutout behavior, orientation, and app switching.
- Verify behavior when the renderer, Shizuku, or Wireless debugging is interrupted.
- Separately test mouse, keyboard, touch, audio playback, and headset microphone before advertising those features.

## References and licensing

- The RTSP activation flow is based on the mechanism in [ScrcpyDeX v2.1.1](https://github.com/Aureliano021/ScrcpyDex/tree/v2.1.1/server), licensed Apache-2.0. The loopback server and desktop selection have been adapted for this Android app. See [NOTICE](NOTICE) and [LICENSE-THIRD-PARTY](LICENSE-THIRD-PARTY).
- [scrcpy](https://github.com/Genymobile/scrcpy) is Apache-2.0 and informed the display-mirroring API investigation; its source is not included here.
- [Shizuku](https://github.com/RikkaApps/Shizuku) is Apache-2.0; [Shizuku-API](https://github.com/RikkaApps/Shizuku-API) is MIT. NomadDEX uses the published API artifacts as Gradle dependencies.
- [Dextop](https://github.com/NarYuki/Dextop) is GPL-3.0-or-later and was consulted only as an architectural reference. No Dextop source is included or derived into this project.

Samsung and Samsung DeX are trademarks of Samsung Electronics Co., Ltd. NomadDEX is an independent project and is not affiliated with or endorsed by Samsung.
