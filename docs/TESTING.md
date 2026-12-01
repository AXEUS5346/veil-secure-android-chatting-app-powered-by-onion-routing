# Testing

## Automated tests

### JVM unit tests

Run:

```bash
./gradlew :app:testDebugUnitTest
```

Current suite: 33 tests.

| Test | Coverage |
| --- | --- |
| `EncodingTest` | Base32 round trips, invalid input, stable user IDs, full-size media Base64, constant-time comparison |
| `CanonicalJsonTest` | Recursive key ordering, punctuation preservation, array order |
| `WireFrameTest` | Frame round trip, truncation, invalid magic, oversized frames |
| `ModelsTest` | Envelope validation, scope validation, emoji sequence validation |
| `GroupAssociatedDataTest` | Group, epoch, sender, and recipient binding |
| `InviteLinkTest` | Deflated `veil://invite?d=` round trip, legacy `?data=` decoding, truncated-stream rejection, base64url alphabet, unicode names, malformed-input rejection, case rules, duplicate parameters, realistic invite sizing |
| `MotionTest` | Emphasized path anchors, monotonicity, bounds, and Android framework quadratic interpolators |
| `TorBootstrapPhaseTest` | Tor `status/bootstrap-phase` parsing, completion detection, malformed payloads, progress clamping |

### Instrumentation tests

Run on a physical device or hardware-accelerated emulator:

```bash
./gradlew :app:connectedDebugAndroidTest
```

| Test | Coverage |
| --- | --- |
| `CryptographyTest` | Ed25519 signing/tamper detection, Tor X25519 keys, encrypted media round trip and context binding |
| `SignalProtocolTest` | Prekey/Kyber handshake, bidirectional Signal messages, identity trust, contact-card identity proof |
| `EncryptedStorageTest` | SQLCipher header, identity persistence |
| `NotificationDeliveryTest` | Real notification channel and permission state, threaded `MessagingStyle` content, suppression for the open conversation, cancellation, tap-intent routing |

`EncryptedStorageTest` creates a uniquely named `veil-test-<UUID>.db` database and deletes only that test database. It does not delete the user's `veil.db`.

The test APK is built with:

```bash
./gradlew :app:assembleDebugAndroidTest
```

### Lint and build validation

```bash
./gradlew :app:lintDebug :app:assembleDebug :app:assembleRelease
```

Required checks:

- Unit tests pass.
- Lint reports zero errors.
- Debug and release builds complete.
- Release R8 minification succeeds.
- Required native libraries exist for each shipped ABI.

### Diagnosing a Tor start on a device

Records are appended to `files/log/veil.log` (512 KiB, one rolled file) as well as logcat:

```bash
adb shell run-as app.veil.debug cat files/log/veil.log
```

A debug build reads `files/torrc-override` instead of writing the generated torrc, so a
configuration can be bisected without rebuilding:

```bash
adb shell run-as app.veil.debug cp /data/local/tmp/candidate.torrc files/torrc-override
adb shell am force-stop app.veil.debug && adb shell am start -n app.veil.debug/app.veil.MainActivity
adb logcat -s 'Veil-tor'
```

Delete the file to return to the generated configuration. Release builds ignore it entirely.

## Current verification record

The following checks passed for the moved project:

- 27 JVM unit tests.
- Android lint with zero errors.
- Debug APK build.
- Instrumentation APK build.
- R8 release APK build.
- Native-library inspection for Tor, libsignal, SQLCipher, libsodium, and JNA.
- Gradle configuration loaded from the project root.

During development, Android 16 device runs passed cryptography, Signal handshake, encrypted storage, contact-card identity-proof, and manual onboarding checks. The storage test was subsequently changed to use a unique test database; rerun `connectedDebugAndroidTest` on the final source before release.

Not yet completed:

- Android 12 and Android 13 physical-device or emulator runs.
- A live two-device Tor pairing, chat, media, notification, and group test.
- OEM-specific battery/doze and boot-restart validation.

The development PC lacked the Android Emulator hypervisor driver, so an Android 13 emulator could not be started. No test profile or cloned app should be created on a personal device merely to automate this; use two dedicated test devices.

## Manual device test matrix

Use test identities and non-sensitive content. Record device model, Android version, OEM skin, network type, Tor bootstrap time, and battery-optimization state.

### Onboarding and identity

- [ ] Fresh install shows onboarding.
- [ ] Invalid/blank display name is rejected.
- [ ] Identity creation succeeds and persists across process restart.
- [ ] User ID and onion address are shown.
- [ ] Clearing app storage or uninstalling removes identity and history as documented.

### Tor and foreground service

- [ ] Connect starts Tor and publishes a v3 onion address.
- [ ] Foreground-service notification appears.
- [ ] Disconnect stops Tor, sockets, and the wake lock.
- [ ] Service restarts after reboot only when **Restart on boot** is enabled in Settings.
- [ ] Airplane mode and loss of network produce a visible offline/error state.
- [ ] No cleartext fallback connection is attempted.

### Pairing and verification

- [ ] Invite link and raw invite text are generated only while Tor is connected.
- [ ] The share sheet and clipboard copy carry the same `veil://invite` link shown on screen.
- [ ] Add a contact → **Paste invite from clipboard** with a full link: the sender name appears and
      **Import invite** stays visible at the bottom of the screen while the field holds the whole
      link (it is capped at three lines).
- [ ] Opening a `veil://invite` link or receiving shared text shows the confirmation screen with the sender name; nothing is imported until Import is tapped.
- [ ] Malformed, truncated, foreign-scheme, and oversized link inputs are rejected without crashing.
- [ ] Expired, altered, replayed, and already-used invites are rejected.
- [ ] Pairing works in both directions.
- [ ] Safety numbers match on both devices.
- [ ] Unverified contacts cannot send or receive chat/media.
- [ ] Replacing a pending invite does not orphan Tor credentials.
- [ ] Contact removal deletes direct history and Signal state and revokes local authorization.

### Direct messaging

- [ ] Verified online peers exchange text in both directions.
- [ ] Delivery acknowledgments update outgoing status.
- [ ] Offline sends fail without queueing or false delivery state.
- [ ] Replayed and cross-scope messages are rejected.
- [ ] Unicode text and emoji render correctly.
- [ ] Emoji reactions persist and display.
- [ ] Rapid alternating messages do not invalidate each other.

### Media

- [ ] JPEG, PNG, animated GIF, MP4, and WebM transfer successfully.
- [ ] GIF animation plays.
- [ ] Video plays from encrypted random-access storage.
- [ ] No plaintext video file is created.
- [ ] Corrupt, reordered, swapped, or truncated chunks fail authentication.
- [ ] Wrong sender cannot complete another sender's attachment.
- [ ] Oversized images, excessive pixel counts, long videos, and unsupported MIME types are rejected.
- [ ] Partial transfers expire without consuming permanent quota.
- [ ] Media survives process restart after completion.

### Groups

- [ ] Two to eight members complete setup and reach active state.
- [ ] Owner and non-owner messages relay in both directions.
- [ ] Group text, reactions, and media use the correct sender and epoch.
- [ ] Unknown members and changed member keys are rejected.
- [ ] A member can leave while the owner is offline and stops receiving locally.
- [ ] Owner removal updates remaining membership and rotates sender keys.
- [ ] Two-person groups disband cleanly.
- [ ] Removed members cannot continue sending or receiving.

### Notifications and privacy

- [ ] Notification appears immediately after authenticated persistence while backgrounded.
- [ ] Lock-screen public version hides sender and content.
- [ ] Message preview setting defaults off and persists.
- [ ] Notification deep link opens the correct conversation.
- [ ] Notification permission denial does not crash the app.
- [ ] Screenshots are blocked.
- [ ] Cloud backup and device transfer exclude Veil data.

## Two-device end-to-end procedure

1. Use two dedicated Android devices or two isolated test environments.
2. Install the same signed build on both.
3. Create different test identities and connect both to Tor.
4. Exchange an invite link (share sheet or `veil://` deep link), confirm the sender on the import screen, and verify matching safety numbers. There is no approval step on either side: the inviter's app answers as soon as the request arrives, and the importer's app opens the new conversation by itself.
5. Send direct text in both directions and confirm acknowledgments.
6. Send an image, animated GIF, and short video in both directions.
7. Add reactions and restart both apps to confirm persistence.
8. Create a private group and send messages from owner and non-owner.
9. Leave the group with the owner offline, then reconnect and verify owner-side removal.
10. Background the app, lock the screen, and verify notification privacy and timing.
11. Reboot one device and verify expected service behavior.
12. Remove the contact and confirm local history/session deletion.

Do not use live personal invites, production credentials, or real message content in automated reports.
