# Nomad DEX

Nomad DEX runs native Samsung DeX directly on your phone's screen, providing a fullscreen desktop experience with touchscreen, mouse and keyboard support. No root, external display, computer or companion app is required.

This is a personal project developed for my Samsung Galaxy S25 (SM-S931B), running Android 15 (API 35) and One UI 7.0. I am making it freely available to other members of the Samsung DeX community who may find it useful.

Compatibility with other devices, Android versions and One UI releases is not guaranteed or actively supported. Anyone interested in extending compatibility or functionality is welcome to contribute or fork the project.

## Download

Download the latest available APK from the [GitHub Releases page](https://github.com/denartes/Nomad-DEX/releases).

Each release includes a SHA-256 checksum file for verifying the integrity of the downloaded APK.

## Features

- Native Samsung DeX on the phone's internal display.
- Fullscreen landscape H.264 desktop rendering.
- Touchscreen trackpad gestures.
- Physical mouse and keyboard support.
- Native DeX cursor with automatic input fallback.
- Integrated Wireless debugging pairing.
- Persistent ADB pairing identity.
- DeX session and viewer reconnection.
- Troubleshooting tools and diagnostics.
- Local-only video streaming and input forwarding.

## Requirements and compatibility

Nomad DEX has been developed and tested on the following configuration:

| Component | Tested configuration |
| --- | --- |
| Device | Samsung Galaxy S25 |
| Model | SM-S931B |
| Android | Android 15 (API 35) |
| One UI | One UI 7.0 |

Wireless debugging must be available and enabled.

Nomad DEX relies on undocumented Samsung DeX APIs. Compatibility with other devices and firmware versions is unverified and is not actively supported.

## Installation

1. Download the APK from the [Releases page](https://github.com/denartes/Nomad-DEX/releases).
2. Verify the APK's SHA-256 checksum against the accompanying `SHA256SUMS` file.
3. Allow Android to install apps from the browser or file manager if prompted.
4. Install and launch Nomad DEX.

Subsequent releases using the same application package and signing identity can be installed as updates, preserving application data and pairing identity.

## First-time setup

### Enable Wireless debugging

1. Open **Settings → Developer options**.
2. Enable **Wireless debugging**.

If Developer options are not available, open **Settings → About phone → Software information** and tap **Build number** seven times.

### Pair Nomad DEX

1. Open Nomad DEX and select **Start DeX**.
2. Allow local network access and notifications when prompted.
3. If pairing is requested, open **Pair device with pairing code** in Android's Wireless debugging settings.
4. Enter the six-digit pairing code through the Nomad DEX pairing notification.
5. Return to Nomad DEX and select **Resume Start DeX** if required.

Nomad DEX stores its ADB identity using Android Keystore and reuses it for subsequent sessions.

Pairing may need to be repeated if Wireless debugging authorisation is revoked, application data is cleared or the application is reinstalled.

## Using Nomad DEX

Select **Start DeX** to activate the desktop environment and open the fullscreen viewer.

To end the session, return to the main application and select **Stop DeX**.

DeX runs independently of the viewer. Leaving and returning to the viewer allows it to reconnect to an existing session where available.

### Touchscreen gestures

The touchscreen acts as a relative trackpad rather than a direct-touch display.

| Gesture | Action |
| --- | --- |
| One-finger swipe | Move the cursor |
| Single tap | Left-click |
| Double tap | Double-click |
| Long press | Hold the left mouse button for dragging or selection |
| Two-finger tap | Right-click |
| Two-finger vertical swipe | Scroll |

Touch and scroll sensitivity can be adjusted in Troubleshooting.

### Mouse and keyboard

Physical mouse movement, mouse buttons, wheel scrolling and supported keyboard events are forwarded to the DeX desktop.

Android system navigation keys are not forwarded.

Nomad DEX uses a virtual UHID mouse to provide the native Samsung DeX cursor. If UHID initialisation or runtime input fails, Nomad DEX automatically falls back to MotionEvent input.

MotionEvent fallback can also be enabled manually through Troubleshooting.

## Known limitations

- Compatibility outside the tested device and firmware configuration is unverified.
- Samsung firmware updates may change or disable the undocumented DeX APIs used by Nomad DEX.
- Audio streaming and routing through the Nomad DEX viewer are not implemented.
- Wireless debugging may need to be enabled again after restarting the device or changing networks.
- Unexpected application or device termination may prevent normal DeX display cleanup.

## Security and privacy

Nomad DEX operates locally on the device. Video streaming and input forwarding use authenticated loopback connections and do not transmit video or input data off-device.

Wireless debugging provides access to powerful Android shell capabilities. Nomad DEX uses these capabilities to activate DeX, capture the desktop display and forward input events. It does not expose a general-purpose shell interface.

Pairing identity material is stored using Android Keystore.

Only use Wireless debugging on devices you own or are authorised to administer. You can revoke Nomad DEX's Wireless debugging authorisation through Android settings when it is no longer required.

### Permissions

| Permission | Purpose |
| --- | --- |
| Internet and network state | Connect to the device's local Wireless debugging service |
| Change Wi-Fi multicast state | Discover Wireless debugging services using mDNS |
| Local network access | Communicate with ADB and local streaming/input endpoints |
| Notifications | Display pairing prompts and setup progress |
| Foreground service/data sync | Keep pairing operations active while processing notification responses |

Root access is not required.

## Troubleshooting

### Wireless debugging unavailable

Ensure Wireless debugging is enabled in Developer options and the device is connected to a suitable network.

### Pairing prompt missing

Ensure notifications are enabled, open Troubleshooting and select **Pair Wireless debugging again**.

### Viewer or input unavailable

Return to Nomad DEX and attempt to reconnect or restart the DeX session.

If touchscreen pointer input is not working correctly, try enabling MotionEvent fallback in Troubleshooting.

### DeX display not found

Confirm that the device and firmware support the DeX activation mechanism used by Nomad DEX.

Nomad DEX deliberately avoids selecting a display when multiple eligible displays cannot be reliably distinguished.

### Collecting diagnostics

Troubleshooting provides tools for reviewing application status, collecting diagnostic logs and capturing screenshots directly from the active DeX display.

Use **Copy diagnostics** or **Save diagnostics** to collect logs. Enable verbose diagnostics only when required.

Display screenshots can be previewed and saved using **Save source display PNG**. Up to three recent captures are retained in the application cache and are not included in exported text diagnostics.

Review all diagnostics and screenshots before sharing them, as they may contain device identifiers, network information or private on-screen content.

## Architecture

Nomad DEX uses the [WADB Android library](https://github.com/trinadhthatakula/WADB) to discover and authenticate with the device's Wireless debugging ADB service.

A fixed-command `app_process` helper runs under Android's authorised shell identity (UID 2000) and is responsible for:

- Activating the native Samsung DeX environment.
- Discovering the active DeX display.
- Capturing and encoding the desktop display.
- Streaming H.264 video over an authenticated loopback connection.
- Forwarding pointer and keyboard input through a separate authenticated loopback connection.
- Restoring the previous display resolution when the session is stopped normally.

Touch input is handled through a separate non-focusable layer, allowing the viewer to retain focus for keyboard forwarding.

Virtual UHID mouse routing is managed by Samsung's native display routing mechanisms.

Samsung's `SemWifiDisplayConfig`, `IDisplayManager` and related display APIs are undocumented and firmware-dependent.

## Build from source

### Requirements

- JDK 17
- Android SDK platform 37
- Android SDK build tools 37
- Gradle 8.13, provided through the Gradle wrapper

### Debug build

```sh
./gradlew testDebugUnitTest assembleDebug
```

The resulting APK is available at:

`app/build/outputs/apk/debug/app-debug.apk`

The automated GitHub Actions workflow runs unit tests and publishes a debug-signed APK as a build artifact.

Debug builds use Android's debug signing identity and cannot be installed as updates to release builds signed with a different key.

### Release builds

Release builds require a persistent signing identity to support in-place application updates.

The following environment variables are required:

- `ANDROID_KEYSTORE_PATH`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`
- `VERSION_CODE`
- `VERSION_NAME`

GitHub Actions release publishing additionally requires the following repository secrets:

- `ANDROID_KEYSTORE_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`
- `ANDROID_SIGNING_CERT_SHA256`

Create and safeguard a release keystore outside the repository:

```sh
keytool -genkeypair -v -keystore nomad-dex-release.jks \
  -alias nomad-dex -keyalg RSA -keysize 4096 -validity 10000
```

Encode the keystore for GitHub Actions:

```sh
base64 -w 0 nomad-dex-release.jks
```

Obtain the signing certificate fingerprint:

```sh
keytool -exportcert -alias nomad-dex \
  -keystore nomad-dex-release.jks | sha256sum
```

Store the encoded keystore, passwords and certificate fingerprint as GitHub Actions secrets. Never commit signing credentials to the repository.

Back up the release keystore securely. Losing the signing key may prevent existing installations from receiving compatible updates.

The release workflow verifies the APK signature and certificate fingerprint, assigns version codes using GitHub Actions run numbers and derives the version name from the release tag.

For local signed builds, configure the required environment variables and run:

```sh
./gradlew testReleaseUnitTest assembleRelease
```

Verify the resulting APK using the Android SDK signing tools:

```sh
apksigner verify --verbose --print-certs \
  app/build/outputs/apk/release/app-release.apk
```

## Contributing

Nomad DEX is developed primarily for my own use. Issues and pull requests are welcome, but there is no commitment to investigate bugs, implement feature requests, extend device compatibility or provide ongoing support. Contributions may be reviewed and merged at my discretion and as time permits.

Contributions, improvements and forks are welcome, particularly those extending compatibility to additional devices and firmware versions.

Bug reports should include:

- Device model.
- Android version.
- One UI version.
- Nomad DEX version.
- Steps to reproduce the issue.
- Relevant diagnostics.

Please do not report device compatibility as confirmed without physical-device testing.

Issues and pull requests can be submitted through GitHub. Support for configurations outside the documented test environment is not guaranteed.

## Acknowledgements

Nomad DEX builds upon the work of the open-source community.

- [Dextop](https://github.com/NarYuki/Dextop) by Narito Yuki (NarYuki) — inspiration for running DeX directly on the phone.
- [ScrcpyDeX](https://github.com/Aureliano021/ScrcpyDex) by Aureliano Peixoto and contributors — upstream DeX activation mechanism adapted for Nomad DEX.
- [scrcpy](https://github.com/Genymobile/scrcpy) by Romain Vimont (rom1v) and contributors — technical reference for Android display capture, streaming and input handling.
- [WADB](https://github.com/trinadhthatakula/WADB) by Trinadh Thatakula — integrated Wireless debugging discovery, pairing and ADB connectivity.

Third-party copyright and attribution information is documented in [NOTICE](NOTICE) and [LICENSE-THIRD-PARTY](LICENSE-THIRD-PARTY).

## License

Nomad DEX is licensed under the Apache License, Version 2.0.

You are welcome to use, modify, redistribute and incorporate Nomad DEX into personal or commercial projects in accordance with the licence terms.

- [Project license](LICENSE)
- [Third-party licenses](LICENSE-THIRD-PARTY)
- [Copyright and attribution notices](NOTICE)

## Disclaimer

Nomad DEX is an independent project and is not affiliated with, endorsed by or sponsored by Samsung Electronics.

Samsung and Samsung DeX are trademarks of Samsung Electronics.

Nomad DEX is provided without warranty, subject to the terms of the Apache License 2.0.
