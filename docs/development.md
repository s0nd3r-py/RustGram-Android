# Development & Build Guide

## 1. Environment Setup

| Tool | Required Version / Target | Notes |
| --- | --- | --- |
| JDK | 21 | Required by Android Gradle Plugin 8.13.2 |
| Android NDK | `27.2.12479018` | Set in `TMessagesProj/build.gradle` (`ndkVersion`) |
| CMake | `3.22.1` | Used by `:TMessagesProj` native C++ build |
| Rust | Stable (`rustup`) | Install targets: `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android` |
| `cargo-ndk` | 4.x | Invoked by `:TMessagesProj:buildRustCore` |
| Node.js | 22+ | Required only for `cloudflare-worker/` |

Configure `local.properties` in the repository root with your local SDK path if not set via `ANDROID_HOME` / `ANDROID_SDK_ROOT`:

```properties
sdk.dir=/path/to/Android/Sdk
```

For release/CI builds, optional environment variables (`TELEGRAM_APP_ID`, `TELEGRAM_APP_HASH`, keystore credentials, and Worker secrets) are documented in [Tools/secrets_for_ci.env.example](../Tools/secrets_for_ci.env.example).

## 2. Firebase Configuration

RustGram uses Google Firebase in `:TMessagesProj_App` (`me.s0nd3r.rustgram`) for:
- **Firebase Cloud Messaging (FCM)** — wake-up push delivery (`GcmPushListenerService`, `PushListenerController`)
- **Firebase Analytics & Crashlytics** — optional opt-in telemetry & crash reporting (`FirebaseAnalyticsHelper`, `FirebaseCrashlyticsHelper`)
- **Firebase App Indexing** — deep-link indexing hooks in `LaunchActivity`

The repository includes `TMessagesProj_App/google-services.json` configured for the `rustgram-android` Firebase project (`applicationId` `me.s0nd3r.rustgram`). If you build your own fork under a different package name, replace `TMessagesProj_App/google-services.json` with credentials for your own Firebase project from the Firebase Console.

Legacy Huawei AppGallery (`agconnect-services.json`) and upstream HockeyApp (`tmessages2`) variant configs have been removed.

## 3. Common Commands

### Gradle Build

```bash
# List subprojects
./gradlew projects --no-daemon

# Compile Rust Core for Android + regenerate UniFFI bindings
./gradlew :TMessagesProj:buildRustCore -PABI_FILTERS=arm64-v8a --no-daemon

# Assemble Debug APK
./gradlew :TMessagesProj_App:assembleAfatDebug --no-daemon

# Assemble Release APK + Dynamic Feature Modules (skipping Rust rebuild if already staged)
./gradlew :TMessagesProj_App:assembleAfatRelease :feature_geckoview:assembleRelease :feature_bot_python:assembleRelease -x buildRustCore --no-daemon
```

### Rust Verification

```bash
# Run unit & protocol regression tests
cargo test --manifest-path rustgram-core/Cargo.toml --locked --lib

# Check all Cargo targets
cargo check --manifest-path rustgram-core/Cargo.toml --locked --all-targets
```

### Host JVM & JNI Regression Tests

```powershell
pwsh -File Tools/tests/buffer_jni.ps1
pwsh -File Tools/tests/pcm_direct_jni.ps1
pwsh -File Tools/tests/android_smoke.ps1
```

### Cloudflare Worker

```bash
npm --prefix cloudflare-worker run typecheck
npm --prefix cloudflare-worker test
```
