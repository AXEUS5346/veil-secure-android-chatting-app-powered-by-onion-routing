# Build and release

## Toolchain

| Tool | Version |
| --- | --- |
| JDK | 17 |
| Gradle wrapper | 9.6.0 |
| Android Gradle Plugin | 9.5.3 |
| Kotlin | 2.2.21 |
| Compile SDK | API 37.2 |
| Target SDK | API 36 |
| Minimum SDK | API 31 |
| Java bytecode | 17 |
| Native ABIs | `arm64-v8a`, `armeabi-v7a`, `x86_64` |

AGP 9 provides built-in Kotlin support. The project intentionally does not apply `org.jetbrains.kotlin.android`.

## Android SDK setup

Install:

- Android SDK Platform 37.2.
- Android SDK Platform 36.
- Build-Tools 36.0.0 or a compatible current version.
- Platform-tools.
- An arm64 Android device or emulator for instrumentation tests.

Set `sdk.dir` in the project-root `local.properties`. The colon in a Windows drive letter must be escaped:

```properties
sdk.dir=C\:/Android/Sdk
```

For a standard user SDK location:

```properties
sdk.dir=C\:/Users/<you>/AppData/Local/Android/Sdk
```

`local.properties` is machine-specific and should not be committed or shared as a portable configuration.

## Repositories

The build resolves dependencies from:

- Google Maven.
- Maven Central.
- Gradle Plugin Portal.
- Guardian Project's raw Maven repository for `tor-android`.

Project-level repositories are disabled in favor of the centralized `dependencyResolutionManagement` configuration.

## Common commands

Run from the project root.

### Debug APK

```bash
./gradlew :app:assembleDebug
```

Windows:

```bat
gradlew.bat :app:assembleDebug
```

Output:

```text
app/build/outputs/apk/debug/app-debug.apk
```

The debug application ID is `app.veil.debug`.

### Unit tests

```bash
./gradlew :app:testDebugUnitTest
```

Reports:

```text
app/build/reports/tests/testDebugUnitTest/index.html
app/build/test-results/testDebugUnitTest/
```

### Lint

```bash
./gradlew :app:lintDebug
```

Reports:

```text
app/build/reports/lint-results-debug.html
app/build/reports/lint-results-debug.txt
```

Lint is configured to fail the build on errors.

### Instrumentation APK

```bash
./gradlew :app:assembleDebugAndroidTest
```

Output:

```text
app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

### Device tests

With a device connected and authorized for USB debugging:

```bash
./gradlew :app:connectedDebugAndroidTest
```

The instrumentation runner is `androidx.test.runner.AndroidJUnitRunner`.

### Release APK

```bash
./gradlew :app:assembleRelease
```

Output:

```text
app/build/outputs/apk/release/app-release-unsigned.apk
```

The release variant enables R8 minification and resource shrinking.

### Full validation

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
```

For a resource-constrained PC:

```bash
./gradlew :app:assembleDebug --no-daemon --no-parallel --max-workers=2 -Dorg.gradle.jvmargs="-Xmx2g -Dfile.encoding=UTF-8"
```

## Native libraries

The APK must contain these libraries for each shipped ABI:

```text
libtor.so
libsignal_jni.so
libsqlcipher.so
libsodium.so
libjnidispatch.so
```

JNA is explicitly packaged as an Android AAR and Lazysodium's transitive JNA JVM artifact is excluded to avoid duplicate classes.

To inspect an APK:

```bash
unzip -l app/build/outputs/apk/release/app-release-unsigned.apk | grep 'lib/arm64-v8a/'
```

R8 keep rules cover Tor JNI, libsignal, and required Lazysodium interfaces/exceptions. Native libraries are unaffected by Java shrinking but remain subject to ABI filtering and packaging.

## Release signing

The repository does not contain a production keystore or production signing password. The release APK is intentionally unsigned.

For local testing only, a release APK may be signed with a debug keystore. Never distribute a debug-signed build as production.

For publication:

1. Generate a secure release keystore and retain an offline backup.
2. Add a release `signingConfig` using environment variables or a local, ignored signing file.
3. Assign it to `release.signingConfig`.
4. Build a signed APK or Android App Bundle.
5. Verify the signature with `apksigner verify --verbose`.
6. Test the exact signed artifact on physical devices before distribution.

Do not commit keystores, passwords, `local.properties`, or signed release artifacts.

## Versioning

Current values:

```text
applicationId = app.veil
versionCode = 7
versionName = 0.2.5
```

`versionCode` increases by one for every build that leaves the machine — install, share or release —
and is never reused. `versionName` is `major.minor.patch`: patch for fixes and copy, minor for
user-visible behaviour, major for protocol or storage breaks. Confirm the phone reports the new name
(`adb shell dumpsys package app.veil.debug | grep versionName`) before calling a build done. Protocol changes must also update `Limits.PROTOCOL_VERSION` and the relevant signed models; old peers will reject incompatible envelopes.

## Troubleshooting

### Tor AAR requires a newer compile SDK

Use compile SDK 37.2. The project configures it through:

```kotlin
compileSdk {
    version = release(37) {
        minorApiLevel = 2
    }
}
```

### Duplicate JNA classes

Keep the explicit `jna:5.18.1@aar` dependency non-transitive and exclude `net.java.dev.jna:jna` from Lazysodium.

### SQLCipher unresolved methods

Use SQLCipher's actual package:

```kotlin
net.sqlcipher.database.SQLiteDatabase
net.sqlcipher.database.SQLiteOpenHelper
```

Open databases with the passphrase explicitly:

```kotlin
helper.getReadableDatabase(key)
helper.getWritableDatabase(key)
```

### Emulator will not start

An x86_64 Android emulator requires hardware acceleration. Install the Android Emulator hypervisor driver or enable a supported Windows hypervisor, then recreate the AVD. This is an emulator setup issue, not an app-build issue.

### Gradle uses too much memory

Limit workers and the Gradle heap as shown above. Avoid running multiple emulators or release builds concurrently.
