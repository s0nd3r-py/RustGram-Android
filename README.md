<div align="center">

# RustGram Android

**High-performance Telegram client (`me.s0nd3r.rustgram`) — CherryGram UI & UX powered by a Zero-GC Rust Core (`rustgram-core`)**

[![Build RustGram APK](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/build_rustgram.yml/badge.svg)](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/build_rustgram.yml)
![Telegram Layer](https://img.shields.io/badge/Telegram%20API-Layer%20233-2481cc?style=flat-square)
![Rust](https://img.shields.io/badge/Rust-2021%20(Zero--GC)-dea584?style=flat-square&logo=rust)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-7f52ff?style=flat-square&logo=kotlin)
![Min SDK](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%E2%80%9336)-3ddc84?style=flat-square&logo=android)

</div>

---

## Overview

**RustGram** combines the complete **CherryGram** feature set and native Android UI with a custom **Rust systems engine (`rustgram-core`)** bridged via **UniFFI 0.28**. Compute-heavy, crypto, storage, FTS5 indexing, image DSP, and networking hot paths run inside Rust with zero Java GC pressure while preserving 100% of CherryGram's UI/UX, CameraX round videos, folders, tabs, and privacy controls.

---

## Architecture (`Strangler Fig` + `UniFFI`)

```
Android UI (CherryGram / Telegram Views, 120–144Hz RecyclerListView)
   │
   ├── me.s0nd3r.rustgram.core.RustEventDispatcher   (Zero-copy UniFFI bridge)
   ├── me.s0nd3r.rustgram.core.RustThemeController     (MUIUX / AIOS + 14 Color Schemes)
   │
   ▼
rustgram-core (Rust cdylib, opt-level = "z", LTO fat)
   ├── runtime.rs       — OnceLock<tokio::Runtime> + rayon pool + Priority Queue + 144Hz scroll throttling
   ├── tl.rs / build.rs — Build-time TL Layer 233 schema compiler (CRC32 magic constructors)
   ├── mtproto.rs       — MTProto 2.0 KDF, AES-IGE/CBC/CTR, SHA-256/512, PBKDF2, BigUint modpow
   ├── storage.rs       — L1 DashMap + Moka cache & L2 bundled SQLite WAL + FTS5 full-text search
   ├── file_loader.rs   — Parallel DC chunk planner & resumable crash-safe disk writer
   ├── updates.rs       — Lock-free pts/qts gap resolver & channel state tracker
   ├── media.rs         — Native TGS (zlib-ng/zlib-rs) decoder & stripped JPEG preview builder
   ├── dsp.rs           — Stereo-to-mono beamforming mixer & real-time PCM beat energy analyzer
   ├── image_fx.rs      — Integer RGBA StackBlur, bilinear downscaler & dominant palette extractor
   ├── text_engine.rs   — UTF-16 entity scanner (URLs, @mentions, #tags, code) & CRC32
   └── theme_engine.rs  — 14 Dark/Light palette presets & MUIUX / AIOS stylesheet compiler
```

---

## Key Features

### Interface Styles (`MUIUX` & `AIOS`)
Switch styles live inside **Settings → RustGram Preferences → Appearance** or **Chats**:
- **MUIUX (HyperOS):** clean card spacing, smooth `18dp` bubbles, borderless layout (`disableDividers`), pill/OneUI switches, crisp Pixel navigation transitions.
- **AIOS (Liquid Glass):** centered action-bar titles, translucent glass rim/glare accents, iOS-style message input field & unread badges, spring navigation physics.
- **Default:** classic CherryGram ergonomics.

### 14 Curated Dark & Light Color Schemes
Live runtime color engine (dark/light automatic polarity switching + per-token contrast balance):

| Dark Palettes | Light Palettes |
| :--- | :--- |
| **OLED Black (AMOLED)** | **Paper White (AIOS Light)** |
| **Tokyo Night** | **Catppuccin Latte** |
| **Catppuccin Mocha** | **Solarized Light** |
| **Dracula** | **GitHub Light** |
| **Nord** | **Nord Snow** |
| **Gruvbox Dark** | |
| **Kanagawa Wave** | |
| **Rosé Pine** | |
| **Monochrome Minimal** | |

### Rust Engine Controls & Client Features
- **Auto-update app components** toggle (**General → Updates**) controlling background checks & badge/list refreshes.
- **Rust Zero-GC Performance Boost** (`RG_RustPerfBoost`): prioritizes Rust thread pools and parallel file chunking.
- **144Hz Scroll Background Throttle** (`RG_ScrollThrottleBg`): pauses background I/O while scrolling lists/chats.
- **Rust FTS5 Full-Text Indexing** (`RG_FtsIndexing`) + **One-tap L1/L2 Cache Flush & Stats**.
- **Rust Crypto & StackBlur Acceleration** (`RG_RustCryptoAccel`).
- **Chat Customizations**: Message bubble corner radius slider (`4dp–24dp`), confirm sticker/GIF send, hide floating date on scroll, quick message ID copy.

---

## APK Packaging & Optimization
- **Package ID:** `me.s0nd3r.rustgram` (can be installed alongside official Telegram and CherryGram).
- **Split ABI builds:** separate lightweight `arm64-v8a` (~100 MB range), `armeabi-v7a`, and `universal` release APKs with `llvm-strip --strip-unneeded` + Rust `opt-level = "z"` + `lto = "fat"`.
- **Parallel CI Pipeline:** `warm-rust` (`sccache` + `cargo-ndk`) + parallel per-ABI `warm-ndk` (`ccache`) → `build-android` APK assembly & automatic GitHub Release publishing.

---

## Building from Source

```bash
git clone --recursive https://github.com/s0nd3r-py/RustGram-Android.git
cd RustGram-Android
export TELEGRAM_APP_ID=33113944
export TELEGRAM_APP_HASH=<your_app_hash>
./gradlew :TMessagesProj_App:assembleAfatRelease --build-cache
```

Requires JDK 17, Android NDK `27.2.12479018`, CMake `3.22.1`, Rust stable with `aarch64-linux-android` & `armv7-linux-androideabi`, and `cargo-ndk`.

---

## Downloads
Prebuilt signed Release APKs (`arm64-v8a`, `armeabi-v7a`, `universal`) are automatically published on the [Releases](https://github.com/s0nd3r-py/RustGram-Android/releases) page by GitHub Actions.
