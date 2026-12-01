# Contributing

Veil is a security tool first and a messenger second. Changes that weaken a guarantee need to say so
explicitly in the pull request.

## Before you start

- Read [Architecture](docs/ARCHITECTURE.md) and [Security model](docs/SECURITY.md).
- For a security issue, do **not** open a public issue. Follow [SECURITY.md](docs/SECURITY.md).
- For anything that touches the wire format, replay scopes, storage keys, or Tor client
  authorization, open an issue first so the design can be reviewed before code.

## Development loop

```bash
./gradlew :app:compileDebugKotlin      # fast feedback
./gradlew :app:testDebugUnitTest       # JVM suite
./gradlew :app:lintDebug               # must stay at zero errors
./gradlew :app:assembleDebug
./gradlew :app:connectedDebugAndroidTest   # device required
```

Windows equivalents use `gradlew.bat`.

## Expectations

- Match the existing Kotlin style: small files, sealed types for protocol shapes, repositories that
  own SQL, Compose screens that own no business logic.
- Keep the wire protocol forward-compatible; add a version field rather than changing an existing
  payload.
- New protocol messages need a payload-bound replay scope plus unit tests.
- Never log message bodies, keys, invite tokens, or full onion addresses; use `VeilLog.onion()`.
- Do not add analytics, crash reporting, remote config, or any network call outside Tor.
- Do not commit build outputs, `local.properties`, signing material, or extracted third-party
  resources.

## Commit messages

State the behaviour that changes, not the file that changed. Example:

```text
tor: report readiness at bootstrap 100% instead of waiting for a circuit
```

## Pull requests

Describe:

1. The problem and who it affects.
2. The change in behaviour.
3. What you ran to verify it, and what you could not verify.
4. Any security-relevant trade-off.
