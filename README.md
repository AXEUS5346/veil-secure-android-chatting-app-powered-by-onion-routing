# Veil

**A secure Android chatting app powered by onion routing.**

Veil is an account-free, serverless messenger. Every device publishes its own Tor v3 onion service,
so peers reach each other directly through the Tor network — no phone number, no central message
queue, no push provider, no analytics. Messages are protected end to end with the Signal Protocol.

```mermaid
flowchart LR
    A[Veil on device A<br/>onion service A] -->|client-authorized<br/>Tor circuit| T((Tor network))
    T -->|client-authorized<br/>Tor circuit| B[Veil on device B<br/>onion service B]
```

There is no application server to trust: the only third party in the path is the Tor network, and it
sees encrypted onion traffic, not identities or message contents.

## Why another messenger

| Common design | Veil |
| --- | --- |
| Phone number or e-mail as identity | A locally generated key pair and an onion address |
| Messages stored on a provider's server | Messages exist only on the two devices |
| Google FCM wakes the app | The app keeps its own Tor circuit; no push provider |
| Contacts discovered through an address book upload | Pairing happens through a signed, single-use invite |
| Transport encryption terminated at a server | Signal double ratchet, end to end only |

The trade-off is deliberate and stated up front: Veil is **online-only**. If the peer is offline, a
send fails instead of queueing on a server. See [Limitations](#limitations).

## Features

- **Direct chat** between two devices, with no account, registration, or directory.
- **Private groups** of up to eight members, relayed by the group owner.
- **Signal Protocol** double ratchet with mandatory Kyber prekeys; no plaintext fallback.
- **Per-contact onion client authorization** — an onion address alone is not enough to connect.
- **Pairing invites** as signed, expiring, single-use `veil://` links plus 60-digit safety-number
  verification.
- **Encrypted media**: images, GIFs, and videos sent as authenticated, digest-verified chunks.
- **SQLCipher storage** with the database key wrapped by the Android Keystore.
- **Notifications** that persist messages first, hide content by default, and thread a conversation.
- **No telemetry**, no crash reporting SDK, no cloud backup, no screenshot or screen recording
  (`FLAG_SECURE`).

## How it works

1. On first launch the device creates an identity key pair, a Tor v3 onion service, and a
   SQLCipher database whose key is sealed by the Android Keystore.
2. A pairing invite carries the sender's signed contact card and a fresh Tor client-authorization
   credential. The other device confirms the details, compares the safety number out of band, and
   verifies.
3. Direct messages travel over a loopback SOCKS5 connection into Tor, out to the peer's onion
   service, and into the peer's local `TorTransport` listener.
4. Frames are canonical-JSON signed envelopes; the payload is a Signal message. Replay scopes bind
   each message to the conversation shape it was written for.
5. Received messages are authenticated and persisted before any notification is posted.

Details: [Architecture](docs/ARCHITECTURE.md) · [Security model](docs/SECURITY.md).

## Requirements

| Component | Requirement |
| --- | --- |
| Android | API 31 / Android 12 or newer |
| Target SDK | 36 |
| Compile SDK | 37.2 |
| JDK | 17 |
| Gradle | 9.6.0 (wrapper included) |
| Android Gradle Plugin | 9.5.3 |
| Kotlin | 2.2.21 |
| ABIs | `arm64-v8a`, `armeabi-v7a`, `x86_64` |

## Build and install

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Windows:

```bat
gradlew.bat :app:assembleDebug
```

Full validation:

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```

The release build is minified and resource-shrunk but unsigned until a signing configuration is
supplied. SDK setup, native libraries, signing, and troubleshooting live in
[Build and release](docs/BUILD.md).

## First run

1. Install the APK and open Veil; enter a display name to create the identity.
2. Allow notifications when prompted.
3. Wait for Tor to bootstrap; the banner and the service notification show progress.
4. Create an invite from **Contacts → Invite** and share the `veil://` link over a channel you trust.
5. On the other device, open the link, confirm the sender details, then compare the safety number
   through a second channel and verify.
6. Send once both devices show the contact as verified and online.

For background delivery, disable battery optimization for Veil from **Settings → Connection** and
optionally enable **Restart on boot**.

## Project layout

```text
app/src/main/kotlin/app/veil/
  crypto/        Signal sessions, signatures, media encryption, Keystore wrapping
  data/          SQLCipher schema, repositories, invites, prekeys, media storage
  engine/        Dispatch, pairing, direct chat, groups, media handlers, connection upkeep
  log/           VeilLog facade
  net/           Tor controller, client authorization, SOCKS5 transport, wire frames
  notifications/ Channels, MessagingStyle delivery, active-conversation state
  protocol/      Canonical JSON, signed models, limits, encoding
  service/       Foreground service and boot receiver
  ui/            Compose screens, navigation, ViewModel, motion, widgets
```

## Documentation

| Document | Contents |
| --- | --- |
| [Architecture](docs/ARCHITECTURE.md) | Components, Tor lifecycle, protocol stack, storage, media, groups |
| [Security model](docs/SECURITY.md) | Threat model, protections, residual risks, release checklist |
| [Build and release](docs/BUILD.md) | Toolchain, SDK setup, Gradle tasks, signing, troubleshooting |
| [Testing](docs/TESTING.md) | Unit and device suites, manual matrix, verification record |
| [Motion](docs/MOTION.md) | Resource-derived motion tokens, Compose mappings, fidelity limits |
| [Logging](docs/LOGGING.md) | Log categories, capture commands, Tor startup sequence, privacy rules |

## Verification status

- 31 JVM unit tests pass; Android lint reports zero errors.
- Debug and R8 release builds complete; required native libraries are present in the release APK.
- Device tests cover cryptography, encrypted storage, the Signal handshake, notification delivery,
  suppression, and cancellation on a physical Android 16 device.
- Tor startup is instrumented and measured: control port in ~0.2 s, ready in ~3–6 s on a warm
  network.
- Android 12/13 compatibility rests on `minSdk = 31`, API guards, and lint; no Android 13 emulator
  was available.
- A live two-device pairing, media, and group run remains a release-validation step.

## Limitations

- **Online only.** No server-side queue: if the peer is unreachable, the send fails.
- **Battery.** A persistent Tor circuit costs more than a push-based messenger; Doze suspends app
  networking, so delivery pauses when the device idles.
- **Group trust.** The group owner relays traffic and can read or censor group content.
- **Revocation.** Deleting a local Tor authorization file blocks a device but does not invalidate a
  copied credential; strong revocation requires rotating the onion service.
- **Threat model.** Device seizure and a compromised operating system are out of scope.
- **No audit.** This is an independent project, not audited software. Review it before trusting it
  with anything that matters.

## Contributing

Issues and pull requests are welcome; see [CONTRIBUTING.md](CONTRIBUTING.md). Security reports
should follow [SECURITY.md](docs/SECURITY.md) rather than the public issue tracker.

## License

No license has been chosen yet, so all rights are reserved. Add a `LICENSE` file before distributing
or accepting contributions.
