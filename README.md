# RustGram for Android

RustGram is an experimental open-source Android client for Telegram built on a native Rust core (`rustgram-core`) for MTProto networking, local encrypted/SQLite storage, update synchronization, media processing, and interactive client features, paired with optional on-demand dynamic feature modules for GeckoView Mini Apps and Chaquopy Python bots.

> **Disclaimer:** RustGram is an independent third-party Telegram client. Always comply with Telegram's Terms of Service.

## Architecture Overview

The repository is organized around three clear architectural boundaries:

| Boundary | Location | Responsibility |
| --- | --- | --- |
| **Telegram Core** | `rustgram-core/src/tgnet/`, `rustgram-core/src/protocol/`, `TMessagesProj/src/main/java/org/telegram/tgnet/` | MTProto encryption, transport framing, TL schema encoding/decoding, datacenter sessions, update gap resolution, and parallel chunked transfers. |
| **Original RustGram** | `rustgram-core/src/engine/`, `media/`, `features/`, `jni/`, `TMessagesProj/src/main/java/me/s0nd3r/rustgram/`, `feature_geckoview/`, `feature_bot_python/`, `cloudflare-worker/` | UniFFI & JNI bridge, bounded Tokio/Rayon runtime, SQLite FTS5 cache & vault, media/DSP/blur acceleration, Bot Studio, Pets, Live Presence sync, and Control Center UI. |
| **CherryGram Legacy** | `TMessagesProj/src/main/java/uz/unnarsx/cherrygram/` | Inherited UI preferences framework, CameraX extensions, chat utilities, translators, and customization hooks retained for client compatibility (with legacy CherryGram remote servers, ads, and anti-tamper stubs removed). |

See [docs/architecture.md](docs/architecture.md) for module details and [docs/credits.md](docs/credits.md) for upstream attribution and licenses.

## Repository Structure

```text
rustgram-android/
├── TMessagesProj/            # Shared Android library (Telegram UI, tgnet Java bindings, JNI/C++, RustGram & CherryGram packages)
├── TMessagesProj_App/        # Primary Android application module (`me.s0nd3r.rustgram`)
├── miniapp_contract/         # Contract interfaces for the GeckoView dynamic feature module
├── feature_geckoview/        # Optional on-demand Mozilla GeckoView Mini App runtime
├── bot_contract/             # Contract interfaces for the Python bot runtime module
├── feature_bot_python/       # Optional on-demand Chaquopy Python runtime for Bot Studio
├── TMessagesProj_Modules/    # Upstream AndroidX Media3 submodules
├── variants/TMessagesProj_AppTests/ # Protocol TL schema fixtures and test module
├── rustgram-core/            # Rust workspace crate (`tgnet`, `protocol`, `engine`, `media`, `features`, `jni`)
├── cloudflare-worker/        # Optional Cloudflare Worker & Durable Objects relay for live presence / pets / badges
├── Tools/                    # Host JNI regression tests and microbenchmarks
└── docs/                     # Architecture, development, and attribution documentation
```

## Prerequisites

- **JDK:** 21
- **Android SDK:** Compile SDK 36, Build Tools, CMake 3.22.1, Android NDK `27.2.12479018`
- **Rust:** Stable toolchain with targets `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`, and `cargo-ndk`
- **Node.js:** 22+ (only required if modifying/testing `cloudflare-worker`)

## Building & Testing

### 1. Rust Core

Run host unit tests (fast logic, protocol, crypto, storage, and JNI safety tests):

```bash
cargo test --manifest-path rustgram-core/Cargo.toml --locked --lib
```

Build Android native libraries and regenerate UniFFI Kotlin bindings:

```bash
./gradlew :TMessagesProj:buildRustCore --no-daemon
```

### 2. Android Application

Build the debug or release APK (all ABIs or `arm64-v8a`):

```bash
./gradlew :TMessagesProj_App:assembleAfatDebug --no-daemon
```

To skip invoking `cargo-ndk` when prebuilt `.so` binaries are already staged in `TMessagesProj/src/main/jniLibs`:

```bash
./gradlew :TMessagesProj_App:assembleAfatRelease -x buildRustCore -PABI_FILTERS=arm64-v8a,armeabi-v7a --no-daemon
```

### 3. Cloudflare Worker (Optional)

```bash
npm --prefix cloudflare-worker run typecheck
npm --prefix cloudflare-worker test
```

For full setup details (Telegram API keys, Firebase push notifications, and GitHub Actions CI secrets), see [docs/development.md](docs/development.md).

## License

Licensed under the **GNU General Public License v2.0 or later** ([LICENSE](LICENSE)). See [docs/credits.md](docs/credits.md) for upstream notices.
