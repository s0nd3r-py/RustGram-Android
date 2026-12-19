# RustGram Architecture

This document describes the module boundaries and runtime data flow across Android, Rust, C++, and the optional edge worker.

## 1. Three Code-Ownership Boundaries

### Telegram Core
- **`rustgram-core/src/tgnet/`** — Rust implementation of Telegram's transport layer: TCP/obfuscated/MTProto intermediate framing, `TLSHello`, RSA handshake, datacenter auth-key management, session tracking, and request scheduling (`manager.rs`, `connection.rs`, `transport.rs`).
- **`rustgram-core/src/protocol/`** — Stateless and stateful protocol helpers: `tl.rs` (generated from `TLRPC.java` & `*.tl` schemes at build time), `tl_codec.rs`, `mtproto.rs`, `updates.rs` (bounded common/channel PTS/QTS/Seq gap resolver), `file_loader.rs` (bounded worker pool + synchronized `.rmeta` bitset), and `net_engine.rs`.
- **`TMessagesProj/src/main/java/org/telegram/tgnet/`** — Java TL schema classes and JNI wrappers delegating transport/crypto/database calls into `librustgram_core.so`.

### Original RustGram
- **`rustgram-core/src/engine/`** — `runtime.rs` (Tokio runtime, Rayon pool, bounded `VecDeque` event queue + coalescing flusher callback), `controller.rs` (dialog sorting & search helpers), `storage.rs` (SQLite L1/L2 & FTS5 search), `vault.rs` (deleted message persistence), and `error.rs`.
- **`rustgram-core/src/media/`** — `dsp.rs` (audio mixer & enhancement), `bitmap_blur.rs`, `image_fx.rs`, `media.rs`, and `ndk_media.rs` (direct `ByteBuffer` JNI exports for AES-IGE/CBC/CTR, SHA-256, spoiler particles, and PCM mixing).
- **`rustgram-core/src/features/`** — Rust backend for interactive Clawd chat pets (`pet_engine.rs`, `pet_sprites.rs`), plugin VM, presence sync (`presence_sync.rs`), profile gradient/presence extraction, text utilities, and theme math.
- **`rustgram-core/src/jni/`** — Direct JNI adapters (`jni_sqlite.rs`, `jni_storage.rs`, `jni_buffers.rs`, `jni_pet.rs`, `jni_image.rs`, `jni_intro.rs`, `jni_ocr.rs`, `jni_utilities.rs`).
- **`TMessagesProj/src/main/java/me/s0nd3r/rustgram/`** — Android-side integration:
  - `core/`: `RustNativeBridge`, `RustEventDispatcher`, `RustHttpClient` (shared OkHttp pool), `RustLifecyclePowerObserver`, UniFFI bindings (`rustgram_core.kt`), fonts, themes, and plugins.
  - `ui/` & `ui/settings/`: `RustControlCenterEntry`, `RustDiagnosticsEntry`, `RustEnginePreferencesEntry`, `BannerAndActivityPreferencesEntry`, `PluginsPreferencesEntry`, `RustInAppNotificationOverlay`.
  - `botstudio/`: Local JavaScript (Rhino) & Python (via `bot_contract` + `feature_bot_python`) bot IDE, vault, and foreground service.
  - `web/`: `GeckoModuleManager` integrating `miniapp_contract` + `feature_geckoview`.
  - `presence/` & `pet/`: Live activity banners, media notifications, supporter badges, and pet overlays.
- **`cloudflare-worker/`** — Stateless edge worker and Durable Objects relay for live presence, DM pet choreography, and supporter badges.

### CherryGram Legacy
- **`TMessagesProj/src/main/java/uz/unnarsx/cherrygram/`** — Retained CherryGram UI/customization layer (`preferences/`, `camera/`, `chats/`, `helpers/`, `donates/` Supporter Badge UI, `profile/`, `misc/`).
- Legacy CherryGram adware (`AdsGram`), partner referral promotions (`SafeStars`/`SafeSurf`/`SafePay`/`Edify`), dead remote config endpoints, Huawei AppGallery credentials, and anti-tamper/backdoor hooks have been removed.

## 2. Native Build Integration

1. `rustgram-core/build.rs` parses `TMessagesProj/src/main/java/org/telegram/tgnet/TLRPC.java` and `TMessagesProj/jni/tgnet/{MTProtoScheme.h, ApiScheme.h}` to generate `tl_generated.rs`.
2. `:TMessagesProj:buildRustCore` invokes `cargo ndk` for configured ABIs, stages `librustgram_core.so` into `TMessagesProj/src/main/jniLibs/<abi>/`, and runs `uniffi-bindgen` into `TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/rustgram_core.kt`.
3. `TMessagesProj/jni/CMakeLists.txt` compiles `libtmessages.49.so` (FFmpeg, WebRTC/`tgcalls`, `tde2e`, `rlottie`/`tlottie`, `prisma`, `wallet_engine`, and media JNI). Legacy C++ files replaced by Rust (`tgnet/*.cpp`, `TgNetWrapper.cpp`, `sqlite/`, `SqliteWrapper.cpp`, `image.cpp`, `secureid_ocr.cpp`, `fast-edge.*`, `genann.*`) have been removed.
