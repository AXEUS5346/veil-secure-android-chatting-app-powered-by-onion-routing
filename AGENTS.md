# Agent notes for Veil

Conventions for anyone (human or agent) changing this repository.

## Versions are bumped with every build that leaves the machine

Every APK that is built for install, sharing or release must carry a new `versionCode` and a new
`versionName`, set in `app/build.gradle.kts`:

- `versionCode` increases by one every time, never reused, never decreased.
- `versionName` follows `major.minor.patch`: patch for fixes and copy changes, minor for user-visible
  behaviour, major for protocol or storage breaks.
- A protocol change additionally updates `Limits.PROTOCOL_VERSION` and the signed models, because
  older peers reject incompatible envelopes.
- After bumping, rebuild, install, and confirm the phone reports the new `versionName` in
  `dumpsys package app.veil.debug` before calling the build done.
- Record the bump in `docs/BUILD.md` under **Versioning** so the current numbers are always visible.

## Build and verify

```bash
./gradlew :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Then install with `adb install -r -d` and read `files/log/veil.log` on the device for the start-up
sequence. Do not claim a build works without a device log or a test run behind it.

## Logging

All diagnostics go through `VeilLog`; they land in logcat and in the rolling `files/log/veil.log`.
Never log message bodies, keys, invite tokens or full onion addresses — use `VeilLog.onion(...)`.

## Documentation

Every behaviour change updates the matching file under `docs/` in the same commit: `ARCHITECTURE`
for flow changes, `LOGGING` for new categories, `TESTING` for new checks, `SECURITY` for anything
that moves a trust boundary.
