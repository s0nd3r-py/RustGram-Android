# Development and verification

## Toolchain

- JDK 17 (the CI version; a local JDK 21 host harness also works).
- Android SDK platform 36, Build Tools 36.0.0, NDK 27.2.12479018, CMake 3.22.1.
- Rust stable, cargo-ndk, Android targets aarch64-linux-android and
  armv7-linux-androideabi. Gradle wrapper pins Gradle 8.13.
- Node.js 24 for Worker tooling, npm, and PowerShell 7 for host JNI harnesses.
- Initialized git submodules. Keep the TL schemas and native/vendor revisions in
  sync with the checked-out commit.

The Android source targets Java/Kotlin JVM 17 and Android API 24–36.
The Rust release profile currently uses size optimization, thin LTO and four
codegen units. Cargo.lock is committed and production builds use --locked.

## Android

Clone recursively, install the SDK/NDK above, and configure sdk.dir in ignored
local.properties or ANDROID_HOME. Install cargo-ndk and the two Rust Android
rustup targets. Set TELEGRAM_APP_ID / TELEGRAM_APP_HASH to your own Telegram API
credentials. Do not put credentials into source control.

Linux/macOS:

```bash
export ANDROID_HOME=/path/to/Android/Sdk
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
export TELEGRAM_APP_ID=<your_app_id>
export TELEGRAM_APP_HASH=<your_app_hash>
./gradlew :TMessagesProj_App:assembleAfatRelease -PABI_FILTERS=arm64-v8a,armeabi-v7a -PRUST_ABIS=arm64-v8a,armeabi-v7a --build-cache
```

Windows PowerShell (the repository uses its shell wrapper; Git Bash is needed):

```powershell
$env:ANDROID_HOME = 'C:\path\to\Android\Sdk'
$env:ANDROID_NDK_HOME = Join-Path $env:ANDROID_HOME 'ndk/27.2.12479018'
$env:TELEGRAM_APP_ID = '<your_app_id>'
$env:TELEGRAM_APP_HASH = '<your_app_hash>'
bash ./gradlew :TMessagesProj_App:assembleAfatRelease -PABI_FILTERS=arm64-v8a,armeabi-v7a -PRUST_ABIS=arm64-v8a,armeabi-v7a --build-cache
```

Gradle invokes cargo-ndk and UniFFI. APK output is under
TMessagesProj_App/build/outputs/apk. The generated JNI libraries and Kotlin
binding are ignored output, not hand-edited sources. Use RUST_ABIS and
ABI_FILTERS together when selecting ABIs. For other variants, see settings.gradle
and the module build.gradle files.

The CI signing properties are RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS and
RELEASE_KEY_PASSWORD; the keystore is provisioned by workflow secrets. Local
signing follows the application Gradle configuration. Never replace the
production signing key with a temporary key for an in-place update.

Pull requests to main/master and manual workflow checks build with a disposable
CI key and public API defaults, without release or server secrets. Such APKs do
not replace the installed production APK. Only push builds on main/master use
the release key and API credentials; a separate contents-write job publishes
APKs and optional runtimes downloaded from that same successful run. Normal PR
checks use a read-only token. Workflow syntax/shell checks also run in CI with
a checksum-pinned actionlint binary.

## Wallet source rebuild

GitHub Actions rebuilds the app-owned wallet adapter and its pinned engine on
Linux for ARM64 and ARMv7, regenerates the six matching C++ bindings, and runs
the adapter unit tests. The compatible upstream dependency patch is versioned
in TMessagesProj/jni/prebuild/patches; the builder checks the exact upstream
revision and original/patched manifest and lockfile hashes. Unexpected source
changes fail the build. It uses Rust 1.96.1 and NDK 27.2.12479018.

The wallet artifact includes archive/binding hashes and per-ABI provenance with
source revision, security patch, manifests/locks, compiler and API level. NDK
jobs consume this artifact before CMake. Updating a nearby lockfile alone does
not update the checked-in prebuilt archive. Other vendor prebuilts remain
separate audit targets. Use the CI artifact from the desired workflow SHA; the
maintenance session runs all further builds and tests in GitHub Actions.

## Host checks

```bash
cargo test --manifest-path rustgram-core/Cargo.toml --locked --lib
cargo check --manifest-path rustgram-core/Cargo.toml --locked --all-targets
pwsh -File Tools/tests/pcm_direct_jni.ps1
pwsh -File Tools/tests/buffer_jni.ps1
mkdir -p /tmp/rustgram-java-tests
javac -d /tmp/rustgram-java-tests TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustDialogOrder.java Tools/tests/RustDialogOrderTest.java
java -cp /tmp/rustgram-java-tests RustDialogOrderTest
python3 Tools/tests/banner_header.py
python3 Tools/tests/chat_effects.py
python3 Tools/tests/dialog_reset.py
python3 Tools/tests/pending_messages.py
python3 Tools/tests/bot_runtime_context.py
python3 Tools/tests/typing_effect.py
python3 Tools/tests/chat_effects_localization.py
```

The banner harness compiles the production playback/layout helpers with Android
lifecycle fakes and executes the production AnimatedFileDrawable repeat policy.
It covers loop/visibility/attachment ownership and vertical layout bounds; it
does not decode actual GIF/MP4 files or verify Canvas/system-bar rendering.

The chat effects harness compiles the production frame generator and send/edit
controller against deterministic host storage, scheduler and transport fakes.
It checks final text, Unicode clusters, pacing, server waits, pause, cancellation,
recovery conflicts and account separation without sending Telegram messages.
It does not verify Android Canvas/IME behavior or real Telegram rate limits.

The typing harness checks production draw-span timing/lifecycle with host fakes,
including rapid input, composition and single editor drawing. It does not render
glyphs. After an APK build, run the localization check with
`--apk-dir TMessagesProj_App/build/outputs/apk` to verify actual translation assets
and resource bindings; CI runs this before uploading or publishing APKs.

The JNI harnesses compile the actual exported functions and their compute code
into temporary host libraries and invoke the real Java declarations. They cover
buffer contracts on the host JVM, not Android ART or rendering. They need cached
JNI dependencies or an initial Cargo dependency fetch (the temporary builds use
--offline). CARGO_TARGET_DIR may be an absolute path on a larger disk; both
harnesses honor it. Temporary harness source remains under the OS temp directory.

Optional dependency audit (install cargo-audit separately):

```bash
cargo audit --file rustgram-core/Cargo.lock
```

An audit result covers that lockfile and the advisory database at that time; it
does not prove the contents of checked-in or downloaded native binaries.

## Worker

```bash
cd cloudflare-worker
npm ci --no-fund
npm run typecheck
npm audit --audit-level=moderate
npx wrangler deploy --dry-run --outdir dist
```

The dry run packages the Worker without deployment. Actual deployment requires
Cloudflare credentials and the configured bindings/secrets. The main-only deploy
workflow uses the committed lockfile. Configuration in wrangler.toml, existing
Durable Object migrations, and Worker application code are preserved by this
maintenance cycle. Never commit JWT_SECRET or API tokens.

## Performance and device checks

Tools/benchmarks contains repeatable host microbenchmarks for dialog ordering and
PCM mixing. Their output describes those loops and native allocations, not app
startup, network throughput, battery drain, or JNI cost on a phone.

Tools/tests/android_smoke.ps1 accepts an already-installed, foreground RustGram
and records frame/memory/crash evidence while scrolling. Read its parameters
before use; device logs and screenshots stay outside the public repository.
Test light/dark appearance, system insets, keyboard, navigation/Back, loading/error
states, rotation, multi-account behavior and hidden animations on the actual APK.
Do not send messages or modify account data as an incidental smoke test.
