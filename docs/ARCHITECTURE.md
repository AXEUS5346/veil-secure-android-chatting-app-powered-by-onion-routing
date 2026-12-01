# Architecture

## Design goals

Veil is designed around four constraints:

1. No central provider or account system.
2. No cleartext network fallback.
3. Authenticated online messaging with replay resistance.
4. Feature additions that do not require changes to the socket or Tor layers.

The application uses manual dependency injection in `AppContainer`, repository boundaries for persistent state, a transport interface for networking, and a feature registry for protocol dispatch.

## Component overview

```mermaid
flowchart LR
    UI[Compose UI / ChatViewModel] --> Engine[MessengerEngine]
    Engine --> Registry[FeatureRegistry]
    Registry --> Pairing[PairingHandler]
    Registry --> Direct[DirectHandler]
    Registry --> Media[MediaHandler]
    Registry --> Group[GroupHandler]
    Engine --> Signal[SignalSessionManager]
    Engine --> Transport[PeerTransport]
    Transport --> Tor[TorTransport / SOCKS5]
    Tor --> Onion[Tor v3 onion service]
    Engine --> Repos[Repositories]
    Repos --> DB[(SQLCipher database)]
    Media --> Files[(Encrypted media files)]
    Engine --> Notifications[AndroidNotifications]
```

`VeilApplication` lazily creates `AppContainer`, which wires the key vault, encrypted database, repositories, Signal store, Tor controller/transport, notification presenter, media sender, and message engine.

## Source map

| Path | Responsibility |
| --- | --- |
| `protocol/` | Versioned wire models, canonical JSON, encoding, signatures, limits |
| `crypto/` | Signal sessions, Ed25519, XChaCha20-Poly1305, safety numbers, Keystore wrapping |
| `data/` | SQLCipher schema and repositories for identity, contacts, invites, messages, groups, media, and user settings |
| `net/` | Tor lifecycle, client authorization, SOCKS5 sockets, peer transport, framing |
| `engine/` | Authentication, replay checks, feature dispatch, pairing, direct chat, groups, media |
| `notifications/` | High-importance message notifications and deep links |
| `service/` | Foreground service and boot persistence |
| `ui/` | Compose screens, navigation, ViewModel, media rendering |

## Tor networking

Each device runs Tor in-process through `tor-android`; Orbot is not required.

- The device publishes a Tor v3 onion service.
- Tor maps public onion port `37107` to a random loopback-only listening port.
- Outbound connections use Tor's local SOCKS5 port and the same public onion port.
- `Socks5Socket` accepts only loopback SOCKS proxies and valid v3 onion addresses.
- There is no DNS, public-IP, or cleartext fallback.
- Per-contact X25519 client-authorization files are stored in app-private storage and reloaded through Tor's control connection.
- Connections are bounded, deduplicated per user, write-synchronized, and closed on idle timeout.

The fixed public onion port is defined by `Limits.ONION_PORT` and is used by both `TorController` and `TorTransport`.

### Startup sequence

`TorController.start()` is deliberately not tied to the `tor-android` status broadcast, which only
fires when Tor pre-builds a circuit and is easy to miss. Instead it:

1. Writes the torrc and registers for Tor status and error broadcasts.
2. Waits up to 20 s for a validated network, because Tor started on a dead network holds its own
   retry schedule long after connectivity returns.
3. Binds `TorService`, then polls `status/bootstrap-phase` on the control connection every 200 ms.
4. Reports ready at bootstrap 100% with a SOCKS port and a published onion hostname. A circuit that
   arrives earlier is a milestone, not a gate.
5. Fails fast on Tor's error broadcast with the real message, instead of blocking for the full
   four-minute budget.

Progress is published as `TorState.progress`/`TorState.summary`, which feed the home banner and the
foreground notification. Tor's own notice, warn, and error events are subscribed over the control
port and logged; see [Logging](LOGGING.md).

## Protocol stack

### 1. Wire frame

`WireFrame` is the outer socket format:

```text
"VEIL1" | uint32 body length | kind | 32-byte sender ID | Signal ciphertext
```

Supported kinds are prekey and established Signal messages. Frames are limited to 128 KiB.

### 2. Signal session

`SignalSessionManager` encrypts and decrypts each frame using libsignal. Persistent stores include identity keys, sessions, one-time EC prekeys, signed prekeys, Kyber prekeys, used Kyber tuples, and sender keys.

A changed Signal identity is never silently accepted. Unknown prekey attempts are globally rate-limited to ten per minute, and consumed state is replenished after failed unknown-sender processing.

### 3. Signed envelope

The decrypted plaintext is a canonical JSON `Envelope` containing:

- Protocol version and message type.
- Sender ID and UUID message ID.
- Monotonic counter and replay scope.
- Timestamp and typed JSON payload.
- Ed25519 signature over domain-separated canonical JSON.

Every envelope signature is verified before dispatch. The envelope scope must exactly match the scope derived from its type and payload.

### 4. Replay scopes

Counters are stored per `(sender_id, scope)` rather than globally per sender. This prevents traffic on one Tor connection from invalidating unrelated traffic on another.

| Message family | Scope |
| --- | --- |
| Direct chat, direct media metadata, reactions, acknowledgments | Conversation ID |
| Direct media chunks and completion | `media:<recipient user ID>` |
| Group setup, membership, leave, inner group messages | `group:<group ID>` |
| Outer group relay | `relay:<group ID>` |
| Group relay acknowledgment | `relay-ack:<recipient user ID>` |
| Pairing | `pairing` |
| Ping/pong | `control:<recipient user ID>` |

Outgoing allocation and socket writes are serialized with a coroutine mutex. Incoming counters and message inserts are updated transactionally.

## Pairing and identity trust

1. A device creates a Signal identity, an Ed25519 signing identity, registration ID, and prekey supply.
2. The inviter reserves one-time EC/Kyber keys, creates a random pairing secret and Tor credential, and signs the invite.
3. The contact card includes an additional signature made by the Signal identity private key over the complete card. This binds the Ed25519 signing key, onion address, and prekey bundle to the Signal identity.
4. The invite expires and is single-use. Pairing secrets are stored as hashes and compared in constant time.
5. The invite travels as a shareable `veil://invite?d=<base64url of the deflated JSON>` link (see `protocol/InviteLink.kt`) or as its raw JSON text. Deflate buys about a quarter of the size (a 24-hour invite measures 4,478 characters as plain JSON and 3,298 packed); the remaining bulk is the Kyber ML-KEM encapsulation key, which is random and cannot be compressed, so the payload stays far beyond any QR symbol's capacity and a link — not a QR — is the primary transport. Links minted before compression (`?data=`) still decode. The receiving app accepts it through the `VIEW` (browsable `veil://invite`) and `SEND` (`text/plain`) intent filters on `MainActivity`.
6. Nothing imported from another app is acted on automatically: an incoming invite opens a confirmation screen showing the sender's name, onion address, and expiry, and only an explicit tap proceeds to import. Link parsing failures return null rather than throwing, so malformed external input cannot crash the receiver. Full validation (`InviteManager.decode`) still runs at import and remains the only authority.
7. The importer installs Tor authorization, initiates Signal, and sends a signed pairing request. It waits for the socket to come up before sending: writing straight after the dial dropped the request, so the request looked unsent while the connection appeared a moment later.
8. The inviter atomically consumes the invite, installs stable contact authorization, revokes the invite-only credential, and deletes invite state. A repeated request from the same device is answered again instead of being refused, so a lost answer is recovered by the retry that follows every 15 seconds.
9. A request the inviter cannot accept is answered with a signed `pairing_reject` frame carrying a reason code (`invite-expired`, `invite-used`, `unknown-invite`, `rejected`). The importer clears its pending state and shows the reason instead of waiting for an answer that will never arrive. A peer that never answers at all is reported after 75 seconds.
10. Both users compare safety numbers generated from both Signal identity keys and stable user IDs.

Only verified contacts may send chat, reactions, or media.

## Direct message flow

```mermaid
sequenceDiagram
    participant A as Sender
    participant E as MessengerEngine
    participant S as SignalSessionManager
    participant T as TorTransport
    participant B as Recipient

    A->>E: sendText(contactId, body)
    E->>E: allocate scoped counter and persist outgoing message
    E->>E: sign canonical envelope
    E->>S: encrypt envelope
    E->>T: send Signal frame
    T->>B: Tor onion connection
    B->>B: decrypt Signal frame
    B->>B: verify signature, scope, timestamp, and replay counter
    B->>B: persist incoming message
    B->>B: post notification immediately
    B->>A: signed delivery acknowledgment
```

Reactions and acknowledgments use the same authenticated envelope path. Media metadata, chunks, and completion are separate message types so attachments can resume within a live connection and notify only after full verification.

## Private groups

Groups use Signal sender keys and an owner relay:

1. The owner creates a sender key and a pending group containing two to eight members.
2. Each member creates a sender key and seals its distribution message to each other member using HPKE.
3. Sender-key packages are forwarded through the owner with group, epoch, sender, and recipient bound as associated data.
4. The owner activates the group only after every member has the required keys.
5. Members send signed group plaintext inside sender-key ciphertext to the owner.
6. The owner verifies membership, epoch, distribution ID, signature, and replay counter, then forwards to the other members.

The owner is a group participant, not a blind relay. It can read and censor group content. A leaving member immediately removes local group state and sender keys even if the owner is offline. Two-person groups are disbanded instead of leaving an invalid singleton.

## Encrypted media

Supported media:

- JPEG, PNG, WebP, and animated GIF images.
- MP4, WebM, 3GPP, and QuickTime video.

Outbound media is sniffed rather than trusting only the MIME type. Dimensions, pixel count, duration, and size are checked before encryption.

Each attachment uses a random 32-byte XChaCha20-Poly1305-IETF key. The encrypted file contains:

```text
53-byte header:
  "VEILMED1" | version | chunk size | total plaintext size | SHA-256 digest

records:
  uint32 chunk index | 24-byte nonce | ciphertext | 16-byte tag
```

Associated data binds the format version, attachment UUID, chunk index, and plaintext digest. This prevents chunk swapping, reordering, and cross-attachment reuse. Incoming chunks are authenticated before being written; the full digest is verified before the attachment becomes ready.

Images and GIFs decrypt into memory. Video uses a random-access `MediaDataSource`, avoiding a plaintext video cache file.

Default limits:

| Limit | Value |
| --- | --- |
| Frame | 128 KiB |
| Text message | 16 KiB |
| Media file | 50 MiB |
| Image file | 20 MiB |
| Media chunk | 48 KiB |
| Video duration | 15 minutes |
| Image dimension | 8,192 pixels per side |
| Image pixels | 8,000,000 |
| Encrypted media storage | 256 MiB |
| Pending media per sender | 2 attachments / 50 MiB |
| Pending media globally | 16 attachments / 100 MiB |

## Persistent storage

`VeilDatabase` uses SQLCipher with a random 32-byte database passphrase wrapped by an Android Keystore AES-256-GCM key. Foreign keys and `secure_delete` are enabled, and SQLCipher is verified on open.

Main tables:

- `local_identity`, `contacts`, `pending_invites`, `key_reservations`.
- Signal `sessions`, `identities`, `prekeys`, `signed_prekeys`, `kyber_prekeys`, `used_kyber`, `sender_keys`.
- Scoped replay `counters`.
- `conversations`, `messages`, `attachments`, `message_attachments`, `reactions`.
- `groups`, `group_members`, `group_packages`, `group_ready`.

Identity, chats, reactions, and history persist until the user deletes them, clears Android app storage, or uninstalls the app. Automated storage tests use uniquely named test databases and do not delete `veil.db`.

Backup and device transfer are disabled. The database key is not user-authentication-bound because the messaging service must continue while the screen is locked.

## Interface and settings

The UI is Jetpack Compose (Material 3) hosted in a single `MainActivity`. `ChatViewModel` holds an explicit navigation stack (`List<Screen>`); `VeilApp` renders the top entry and `BackHandler` pops it, so system Back returns through screens instead of exiting. Notification deep links open `[Home, Chat]`, leaving Home beneath.

`data/SettingsStore.kt` is the sole owner of the `veil_settings` SharedPreferences file. Every read and write of user settings goes through it; synchronous properties serve imperative readers (notifications, boot receiver) and `StateFlow` views drive recomposition. Keys: `notification_preview`, `boot_restart`, `appearance`, `tor_auto_connect`, `notification_prompt_asked`. The legacy `service_enabled` key is read once at startup to seed `boot_restart` for upgrading installs and is never written again.

Settings is a root page plus six sections (`SettingsSection`): Profile, Connection, Notifications, Appearance, Privacy & security, About. All Tor lifecycle controls live only under Connection — Home shows a conditional banner instead of connection controls. Appearance selects light/dark/system; the theme is applied inside `VeilApp` so it changes without an Activity recreate, and `values-night` resources keep the window background consistent before first composition.

The invite screen produces a shareable link (`protocol/InviteLink.kt`); incoming links and shared text route to a confirmation screen before any import.

## Foreground service and notifications

`VeilService` is a non-exported `specialUse` foreground service. It:

- Starts Tor and the message engine.
- Holds a partial wake lock while running.
- Restarts after boot only when the user has enabled **Restart on boot** in Settings and an identity exists. The service no longer writes that preference; it is owned by `SettingsStore`.
- Is started by the UI on launch when **Connect at app startup** is enabled (default on). That preference is also owned by `SettingsStore`, and the UI attempts it at most once per launch so a deliberate disconnect is not overridden.
- Cleans up Tor, sockets, and the wake lock on stop.

Received messages are persisted first, then announced immediately through a high-importance channel.
Notifications use private lock-screen visibility and a generic public version, show a monochrome
status-bar icon, and accumulate the last six messages of the conversation in a `MessagingStyle`
thread. The transcript on screen owns its notification: `ActiveConversation` suppresses and cancels
it while that chat is open. Message previews are off by default. No FCM, WorkManager, polling, or
offline queue is used.

The service notification is not static: it follows `TorState` from "Starting Tor" through bootstrap
progress to "Veil is connected", and carries a Disconnect action.

The wake lock keeps the CPU available for the Tor and socket threads while the process runs. It does
not extend delivery through Doze, which suspends app networking regardless.

## Adding a feature

1. Add a versioned payload model and envelope type in `protocol/ProtocolModels.kt`.
2. Define a canonical, payload-bound replay scope in `MessengerEngine.scopeFor`.
3. Implement `FeatureHandler` for the new type.
4. Register the handler in `MessengerEngine.init`.
5. Add repository methods and UI state only if the feature needs persistence or presentation.
6. Add protocol validation and unit tests before adding device tests.

The Tor controller, SOCKS5 transport, framing, Signal session layer, and foreground service do not need to change for a new message feature.
