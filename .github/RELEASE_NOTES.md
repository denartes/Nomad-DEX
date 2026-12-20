Nomad DEX is an independent Android application for running Samsung DeX on a
compatible phone's internal display.

## Highlights

- Fullscreen local DeX desktop rendering.
- Touch trackpad gestures, physical mouse, and keyboard input.
- Saved Wireless debugging identity and viewer reconnection support.
- Physically confirmed on Samsung Galaxy S25 with Android 15 and One UI 7.0.

## Important first-release migration note

This release uses the new Android package `com.denartes.nomad.dex`. Android
treats it as a different app from earlier `app.nomaddex` builds. Install the
new app alongside or after removing the old one; Android does not migrate the
old app's private settings or Keystore-backed Wireless debugging identity. Pair
Wireless debugging once in this new installation. Future releases signed with
the same release key and package can install as updates and retain their data.

## Known limitations

- Compatibility currently confirmed only on Samsung Galaxy S25 running Android
  15 with One UI 7.0; other devices and firmware versions are unverified.
- Samsung display and mirroring APIs used by DeX activation are undocumented
  and firmware-dependent.
- Audio routing is not implemented. Video audio packets are discarded.
- Wireless debugging may need to be enabled again after reboot or network
  changes.
- The project does not include a project-level license yet; see `NOTICE` and
  `LICENSE-THIRD-PARTY` for third-party notices.

See the README for setup, gesture, security, and troubleshooting details.
