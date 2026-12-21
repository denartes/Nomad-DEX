# Nomad DEX

Nomad DEX is an independent Android application for running Samsung DeX on a
compatible Samsung smartphone's internal display. It activates the DeX desktop
locally and renders it fullscreen on the phone; it does not require root or a
companion app.

> **Compatibility:** Physical operation has been confirmed on a Samsung Galaxy
> S25 running Android 15 and One UI 7.0. Other devices and firmware versions are
> not confirmed.

## Download

Download the initial pre-release APK directly:
[NomadDEX-v0.1.0.apk](https://github.com/denartes/NomadDEX/releases/download/v0.1.0/NomadDEX-v0.1.0.apk).
See the [GitHub Releases page](https://github.com/denartes/NomadDEX/releases)
for newer versions. Each release includes a SHA-256 checksum file; verify it
before installing.

## Screenshots

No distributable screenshots are available yet. Add genuine, current-device
screenshots under `docs/images/` and replace these placeholders:

- `[Screenshot placeholder: main screen and Start DeX button]`
- `[Screenshot placeholder: DeX desktop displayed on the phone]`
- `[Screenshot placeholder: Troubleshooting and diagnostics]`

Do not use mockups as screenshots of working application behavior.

## Features

- Starts and displays Samsung DeX on the phone's internal screen.
- Fullscreen landscape H.264 desktop rendering.
- Relative trackpad cursor, touch gestures, physical mouse, and keyboard input.
- Wireless debugging pairing with a saved Android Keystore identity.
- DeX session and viewer reconnection support.
- Troubleshooting status and diagnostics.
- No video or input data is sent off-device; streaming and input use authenticated
  loopback connections.

## Requirements and compatibility

- Android 12 or later (Wireless debugging pairing).
- Samsung Galaxy S25 with Android 15 and One UI 7.0 is the only configuration
  confirmed by physical-device testing.
- Wireless debugging must be available and enabled.
- Other Samsung models, Android releases, and One UI versions may not support
  the undocumented display APIs used by the app.

## Installation

1. Download `NomadDEX-v0.1.0.apk` from the Releases page and verify its SHA-256
   using the adjacent `SHA256SUMS` file.
2. Allow Android to install apps from the browser or file manager that opened
   the APK, if Android requests this permission.
3. Install and launch **Nomad DEX**.

The package migration from earlier `app.nomaddex` builds creates a distinct
Android app. Android does not transfer the old app's private settings or
Keystore identity into the new package. Pair Wireless debugging once in Nomad
DEX. Later releases with the same package and release signing key install as
updates and preserve that installation's data and pairing identity.

## First-time Wireless debugging setup

1. Open Android **Settings → Developer options → Wireless debugging** and turn
   Wireless debugging on. On some devices, Developer options must first be
   enabled from **About phone**.
2. In Nomad DEX, choose **Start DeX** and allow local-network access and
   notifications when prompted. These are used to discover/connect to the
   device's Wireless debugging service and to show setup/pairing progress.
3. If pairing is requested, open **Pair device with pairing code** in Android's
   Wireless debugging settings.
4. Enter the six-digit code through the Nomad DEX pairing notification. Return
   to Nomad DEX and use **Resume Start DeX** if Android did not automatically
   return to setup.
5. The app saves the ADB identity in Android Keystore and reuses it on later
   starts. Pairing may need to be repeated if Wireless debugging authorization
   is revoked, app data is cleared, or the app is reinstalled.

## Starting and stopping DeX

- Choose **Start DeX** and follow the progress shown in the app/notification.
- When startup succeeds, the fullscreen viewer opens on the selected DeX
  display.
- To intentionally end the session, return to the main app and choose **Stop
  DeX**.
- Troubleshooting provides diagnostic details and a manual wireless-pairing
  action. Wireless debugging can be disabled by Android after reboot or network
  changes; enable it again in Settings if necessary.

## Touchscreen gestures

| Gesture | Result |
| --- | --- |
| One-finger swipe | Move the cursor relatively; lifting/repositioning a finger does not reposition it. |
| Single tap | Left-click at the cursor. |
| Double tap | Double-click at the cursor. |
| Long press | Hold the left mouse button until the finger is released or the gesture is cancelled. |
| Two-finger tap | Right-click at the cursor. |
| Two-finger vertical swipe | Scroll the DeX desktop. |

The cursor is a visible white desktop arrow with a black outline. It stays at
its desktop position when a finger is lifted. The custom arrow is hidden while
an enabled external mouse is detected so it does not duplicate DeX's native
mouse cursor; internal, disabled, virtual and NomadDEX UHID devices are not
counted as physical mice. Android device metadata is a heuristic and does not
confirm which display a mouse controls. Touchscreen trackpad input remains
available. Touch-slop and scroll sensitivity can be adjusted in Troubleshooting.

## Mouse, keyboard, and session behavior

The viewer forwards supported physical mouse movement, buttons, wheel scrolling,
and keyboard events to the selected DeX display. Android system navigation keys
are not forwarded. DeX continues separately from the viewer surface; returning
to the app recreates the video surface and reconnects the viewer where the
session and local helper remain available. Stop DeX explicitly to terminate the
session.

Troubleshooting contains an off-by-default **Experimental: non-focusable touch
viewer** setting for investigating context-menu dismissal. It takes effect the
next time the viewer opens and may prevent keyboard or system navigation input
and affect immersive mode or desktop previews. The alternative **Experimental:
separate non-focusable touch layer** keeps the ViewerActivity window focusable
and forwards touchscreen, mouse, and scroll input through a transparent,
touchable application-panel window that cannot take focus. The two focus
experiments are mutually exclusive. The alternative leaves the existing
keyboard forwarding handler on the focusable viewer window while testing
whether trackpad touches can avoid taking DeX focus.

Separately enable **Experimental: display composition diagnostics** to collect
best-effort window-focus, SurfaceFlinger layer-name/composition-state, and
video-frame snapshots during trackpad use. This option takes effect when the
viewer next opens and works in either focus mode, so normal and non-focusable
behavior can be compared. Layer names are sampled while the cursor moves (at
most once every three seconds) and compared with the first snapshot to
highlight changes; Android may not expose all display composition details.
These snapshots may include application and window names. Use **Exit
experiment**, disable the selected focus experiment in Troubleshooting, and
stop and restart the session to return to the normal viewer. Turn off
composition diagnostics when the comparison is complete. Review diagnostics
before sharing them: focus and layer snapshots may include window and
application names.

Troubleshooting also has an off-by-default **Experimental: virtual UHID mouse
input** setting. When enabled for a new session, the privileged shell service
tries to create a `/dev/uhid` mouse and associate it with the active DeX display
using Android 15's display-association API. Its UHID event format follows the
Linux UHID interface and scrcpy's Android 15 approach in
[PR #6009](https://github.com/Genymobile/scrcpy/pull/6009). Trackpad movement,
clicks, dragging and scrolling are sent through that device; keyboard
forwarding remains on the existing path. Relative movement follows Android's
mouse pointer speed and acceleration settings, so use the native DeX cursor as
the visual position for clicks. If creation, permissions, display association,
or Android device recognition fails, the session records the reason and uses
MotionEvent input instead. An additional off-by-default **allow native UHID
display routing** option skips the explicit display association; Samsung then
chooses the pointer destination. Disconnect physical mice, test native DeX
cursor movement and a harmless click, and select **Native cursor and click
work** only after observing both. Until then the custom cursor remains visible
and may not match the native cursor position; select **Use Motion fallback**
if the test fails. This can be tested together with the separate
non-focusable touch-layer experiment. Samsung Wireless DeX pointer-flow behavior
may vary; scrcpy
[issue #6451](https://github.com/Genymobile/scrcpy/issues/6451) reports pointer
recentering and a freeze/reboot when Flow pointer is used on Android 16, with a
later scrcpy change suspected but not confirmed as the cause. Test pointer-flow
cautiously. Disable the UHID setting and restart the session to return to
MotionEvent input.

The shell records targeted input viewport and physical/virtual mouse information,
including on recognition failure before destroying the device. These diagnostics
can contain device identifiers; review them before sharing.
Recognition and association-call success do not prove that the native cursor
is visible or routed to the intended display.

While a DeX session is running, Troubleshooting can capture a PNG screenshot
directly from the active DeX display through the privileged shell service.
Review the image preview, then save it with **Save source display PNG**. Compare
this source-display image with the viewer during a taskbar preview to determine
whether black pixels are already present in the captured DeX display or appear
later in the viewer pipeline. Captures are stored in the app cache (up to three
recent images) and are not included in exported text diagnostics. The screenshot
may contain private on-screen content; review it before saving or sharing.

## Architecture

Nomad DEX uses the WADB Android library to discover and authenticate to the
device's Wireless debugging ADB service. It starts a fixed-command `app_process`
helper under Android's authorized shell identity (UID 2000). The helper
activates the Samsung DeX display, discovers the eligible non-primary display,
and streams H.264 video over an authenticated loopback socket. A separate
token-authenticated loopback socket carries pointer and keyboard input to that
display. The app does not expose a general-purpose shell interface.

Samsung's `SemWifiDisplayConfig`, `IDisplayManager`, and related mirroring APIs
are undocumented and firmware-dependent. The helper restores the prior display
resolution on normal Stop DeX; abrupt process/device termination may prevent
cleanup.

## Permissions

| Permission | Purpose |
| --- | --- |
| Internet and network state | Connect to the device's local Wireless debugging service. |
| Change Wi-Fi multicast state | Discover Wireless debugging pairing/connection services using mDNS. |
| Local network access | Communicate with ADB and authenticated loopback streaming/input endpoints. |
| Notifications | Show pairing prompts and setup progress. |
| Foreground service/data sync | Keep the pairing reply operation alive while Android processes a notification response. |

No root permission is requested. Grant only the permissions needed for the
features you use.

## Security

ADB grants powerful device-level shell capabilities. Pair only with your own
trusted device and revoke Nomad DEX's Wireless debugging authorization from
Android settings when no longer needed. Pairing identity material is stored
using Android Keystore. Do not share APK signing credentials: loss or compromise
of the release key affects the ability to publish trusted updates. The release
workflow requires signing credentials to be stored as GitHub Actions secrets;
no private key belongs in this repository.

## Known limitations

- Compatibility beyond the Galaxy S25 / Android 15 / One UI 7.0 configuration
  above is unverified.
- DeX activation and display APIs can change or be blocked by Samsung firmware.
- Audio routing is not implemented; negotiated stream audio is discarded.
- Wireless debugging may need to be enabled after reboot or network changes.
- Changing package IDs means first-time installation of this package cannot
  inherit another package's private app data or Keystore identity.
- The project has not yet declared a project-level license. Third-party notices
  are in [NOTICE](NOTICE) and [LICENSE-THIRD-PARTY](LICENSE-THIRD-PARTY).

## Troubleshooting

- **Wireless debugging unavailable:** Enable it in Developer options and keep
  the phone on the same local network.
- **Pairing prompt missing:** Allow notifications, open Troubleshooting, and
  choose **Pair Wireless debugging again**.
- **Viewer or input unavailable:** Return to the app, try its reconnect/start
  flow, and review Troubleshooting diagnostics. Do not assume a successful APK
  build proves hardware input works.
- **Collecting input diagnostics:** Reproduce the interaction, return to
  Troubleshooting, and use **Copy diagnostics** or **Save diagnostics**. The
  recent history includes touch, gesture, injected mouse events, and input device
  names, descriptors and identifiers. Review it for device or network information
  before sharing. An accepted asynchronous
  injection indicates it was queued, not necessarily delivered to a window.
- **DeX display not found or ambiguous:** Confirm the device/firmware is
  compatible. The app deliberately refuses to guess between multiple candidate
  displays.
- For remaining issues, include device model, Android/One UI version, app
  version, and exported Troubleshooting diagnostics in the issue report. Never
  attach pairing codes, signing keys, or other credentials.

## Build from source

Install JDK 17, Android SDK platform 37/build tools 37, and Gradle 8.13. Then:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is written to
`app/build/outputs/apk/debug/app-debug.apk` and uses Android's debug signing
key. It is not signed with the release identity and is not suitable for
upgrading a release installation. GitHub Actions runs tests and uploads a
short-lived debug artifact for CI inspection.

### Release signing configuration

Release builds require a permanent keystore and these environment variables:
`ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
`ANDROID_KEY_PASSWORD`, `VERSION_CODE`, and `VERSION_NAME`.
GitHub Actions release publishing additionally requires repository secrets
`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
`ANDROID_KEY_PASSWORD`, and `ANDROID_SIGNING_CERT_SHA256`.

Create and safeguard the keystore outside the repository. For example:

```sh
keytool -genkeypair -v -keystore nomad-dex-release.jks -alias nomad-dex \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w 0 nomad-dex-release.jks
keytool -exportcert -alias nomad-dex -keystore nomad-dex-release.jks \
  | sha256sum
```

Store the base64 output and passwords only as GitHub Actions secrets; set the
`ANDROID_SIGNING_CERT_SHA256` secret to the SHA-256 digest printed by the second
command (hexadecimal, with or without colons). In GitHub, add these under
**Settings → Secrets and variables → Actions**. Back up the keystore securely.
Never rotate or lose it for an already released package.
The release workflow verifies the APK signature and checks that its certificate
fingerprint matches `ANDROID_SIGNING_CERT_SHA256`. It assigns monotonically
increasing GitHub Actions run numbers as version codes and derives the version
name from the release tag. The initial release is intended to be `v0.1.0` and a
pre-release.

For a local signed build, set the required variables above and run
`./gradlew testReleaseUnitTest assembleRelease`; then verify the resulting APK
with Android SDK `apksigner verify --verbose --print-certs`.

## Contributing and issues

Bug reports and contributions are welcome through the repository's GitHub
Issues and Pull Requests. Include reproducible steps and relevant test/device
details. Do not report unverified device support as confirmed.

## Project license

No project-level license has been declared in this repository. Do not assume
that the project is licensed for redistribution or modification. Third-party
dependency/source notices and license texts are documented in [NOTICE](NOTICE)
and [LICENSE-THIRD-PARTY](LICENSE-THIRD-PARTY); a project license must be
selected by the project owner.

## Disclaimer

Nomad DEX is an independent project and is not affiliated with, endorsed by, or
sponsored by Samsung Electronics. Samsung and Samsung DeX are trademarks of
Samsung Electronics. Use Wireless debugging only on devices you own or are
authorized to administer.
