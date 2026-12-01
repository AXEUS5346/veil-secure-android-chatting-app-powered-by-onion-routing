# Logging

Veil routes diagnostics through `app/src/main/kotlin/app/veil/log/VeilLog.kt`. One facade keeps tags
predictable and keeps private data out of logs.

## Tags

Logcat tags are `Veil/<category>`:

| Category | Constant | Covers |
| --- | --- | --- |
| `tor` | `VeilLog.TOR` | Tor service binding, bootstrap phases with timings, onion-service publication, control-port reloads, shutdown |
| `service` | `VeilLog.SERVICE` | Foreground service lifecycle, notification text updates |
| `engine` | `VeilLog.ENGINE` | Engine start/stop, Tor state transitions, reported errors |
| `notifications` | `VeilLog.NOTIFICATIONS` | Message notification posting, suppression, cancellation |
| `transport` | `VeilLog.TRANSPORT` | Reserved for peer transport diagnostics |
| `ui` | `VeilLog.UI` | User actions that need Tor, dropped or failed actions, waits for the connection |

## Levels

- `VeilLog.d` records are written only in debug builds. The message is a lambda so disabled builds
  do not build the string.
- `VeilLog.i`, `w`, `e` are always written. Errors accept an optional `Throwable`.
- Tor's own messages are subscribed over the control port (`SETEVENTS NOTICE WARN ERR`) and
  relayed as `Veil/tor`. Notice-level lines are debug-only; warnings and errors always. Tor runs
  with `SafeLogging 1`, so its messages never contain onion addresses.
- Nothing is written to a log file. Logging stays in logcat and dies with the process, so no
  diagnostic copy of message metadata is left on disk. Tor's own file target is deliberately not
  configured: on the bundled tor build a `Log notice file` line makes startup fail, and the control
  port subscription already carries the same events.
- Tor start failures are reported once, with the most specific message the library broadcast. A
  later generic "Tor could not start!" never overwrites the detailed reason.

## Capturing

```bash
# Everything Veil emits
adb logcat -s 'Veil-*'

# Tor startup only, with timings
adb logcat -s 'Veil-tor'

# Tor's own notices, warnings and errors as relayed by the control port
adb logcat -s 'Veil-tor'
```

A normal start logs the sequence below. The millisecond offset is measured from `TorController.start()`.
Values below are from a cold start on a mid-range Android 16 device:

```text
I/Veil/service: service created
D/Veil/tor: wrote torrc with local port 40599
I/Veil/tor: bound Tor service
D/Veil/tor: tor: Bootstrapped 5% (conn): Connecting to a relay
I/Veil/tor: control port ready after 223 ms
I/Veil/tor: bootstrap 14% (handshake) Handshaking with a relay at 2618 ms
I/Veil/tor: bootstrap 95% (circuit_create) Establishing a Tor circuit at 4290 ms
I/Veil/tor: bootstrap 100% (done) Done at 5835 ms
I/Veil/tor: onion service published at 5844 ms (abcdefgh…)
I/Veil/tor: Tor ready in 5846 ms after 1 attempt(s); socks port 9050, onion abcdefgh…
I/Veil/engine: engine started; connecting to 0 known contacts
I/Veil/service: Tor and the messaging engine are running
```

A failed attempt is retried after clearing the state it leaves behind, so the log of a start that
needs more than one try looks like this:

```text
W/Veil/tor: start attempt 1/3 failed: Tor rejected its startup configuration
W/Veil/tor: start attempt 2/3 failed: Tor could not create its control socket
I/Veil/tor: bound Tor service
I/Veil/tor: Tor ready in 4210 ms after 3 attempt(s); socks port 9050, onion abcdefgh…
```

Unusable client-authorization files are dropped before each start and logged as a count, never by
address:

```text
W/Veil/tor: removed 2 unusable client authorization entries
```

## Privacy rules

Logging must not weaken the threat model:

- Never log message bodies, attachment contents, keys, invite tokens, or full onion addresses. Use
  `VeilLog.onion(address)` for a short prefix.
- Tor runs with `SafeLogging 1`, so its own log redacts onion addresses and relay identities.
- Notification logs record counts and flags only, never the previewed text.
- Tor log events are relayed from the authenticated control port of this device's own Tor process
  and are never uploaded.

## What this buys troubleshooting

Before this change the service notification and the banner both said "connecting" with no further
detail until Tor was fully up, and no Veil code wrote to logcat at all. A slow start was therefore
indistinguishable from a stuck one. The log now separates the stages:

| Symptom in the log | Meaning |
| --- | --- |
| `no usable network yet; holding Tor start` | The device had no validated network when the service started; Tor start is deferred up to 20 s |
| `control port ready` never appears | Tor did not initialise; check the `Veil-tor` error lines and the `error broadcast:` messages |
| progress stalls below 100% | Bootstrap is network-bound; `bootstrap is slow after 30000 ms` names the stuck phase |
| `bootstrap complete` but no `onion service published` | Hidden-service descriptor or hostname file problem |
| `error broadcast: …` | Tor rejected its configuration or exited; the message is the tor error |
| `error broadcast: cannot read …/ControlSocket` | The control socket did not appear within the library's 10 s window, usually because Tor exited during startup |
