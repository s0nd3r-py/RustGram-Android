# Contributing to RustGram

Thank you for contributing to **RustGram**! Before opening a pull request, please verify that your changes preserve protocol compatibility, UI smoothness, and a passing build.

## Branching & Commits

- Target branch: `main`
- Use descriptive branch names such as `feat/...`, `fix/...`, `refactor/...`, or `perf/...`.
- Write concise, descriptive commit messages.

## Engineering Guidelines

- **Android UI:** Keep Telegram's native visual language intact, resolve colors via `Theme.getColor(...)` / `ThemeBind`, support Light, Dark, and OLED themes, and avoid allocations on draw/scroll paths.
- **Rust (`rustgram-core`):** Keep queues bounded, check direct buffer bounds and read-only status across JNI boundaries, and cover new behavior with `cargo test --lib`.
- **Cloudflare Worker (`cloudflare-worker`):** Minimize KV writes, deduplicate requests, and validate types with `npm run typecheck`.
- **Safety:** Do not add hidden/automatic message deletion or alter `TL_initConnection` fields without verifying protocol compatibility.

## Pre-PR Verification

```bash
cargo test --manifest-path rustgram-core/Cargo.toml --locked --lib
npm --prefix cloudflare-worker run typecheck
npm --prefix cloudflare-worker test
./gradlew :TMessagesProj_App:assembleAfatDebug --no-daemon
```
