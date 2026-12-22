# RustGram engineering and visual direction

RustGram follows Telegram's iOS design language. Keep added screens consistent
with Telegram's typography, icon family, spacing, grouped settings, navigation,
and interaction patterns. Prefer the project's existing Telegram components.

Liquid glass is intentional, particularly for in-app notifications. Preserve it
while optimizing capture and rendering. Do not replace glass with an opaque
surface solely to simplify implementation; use an accessible fallback when blur
is disabled or unsupported. Avoid invented neon glows, decorative borders,
unrelated gradients, redundant cards, and marketing copy in settings.

Inspect changed UI on the connected device when available, including scrolling,
keyboard and system insets, light/dark appearance, text clipping, and gestures.
Report observed defects and verification limits. Preserve user-selected themes
and customizations unless the user requests a change.

Optimize measured work and allocations. Keep expensive media decoding off the
UI thread and stop animation/capture work when hidden. Move substantial compute
to Rust where the JNI boundary and data ownership justify it. Run relevant Rust
tests, build the Android APK, and distinguish host microbenchmarks from device
latency, frame-time, and power measurements.

## Cloned Dependency Source

Read-only dependency source repositories are available under
`.slim/clonedeps/repos/` for inspection. Do not edit these clones.

- `.slim/clonedeps/repos/compose-miuix-ui__miuix/` — `compose-miuix-ui/miuix` at `25f832fc0c85b7f3cb6b4a87a7201c513566c40d`; use its component source and examples for MIUIX layout, colors, typography and interactions.

## RustGram delivery checks

- Reuse Telegram cells, selectors, typography, insets and navigation. Keep user-facing copy short and localized. Compare the actual light and dark screens, including large text. Use a subtle theme-derived separating line only where adjacent surfaces blend.
- Measure active display refresh and actual frame intervals on the test phone. Compare identical warmed gestures on the same account and display mode. Avoid fixed 60/120/144 Hz timers, per-frame allocation and off-screen animation, polling or blur capture.
- Bound network and media input, timeouts, retries and queues. Preserve request ownership, cancellation, account isolation and exactly-once completion. Validate Java buffers, lengths, lifetimes and pending exceptions at JNI boundaries. Never log tokens, messages or raw media.
- Keep private services, deployment configuration, credentials, logs and device captures outside this repository. Never stage other checkouts or incidental submodule changes.
- Run cargo test --locked --lib in rustgram-core. Build APKs only with GitHub Actions build_rustgram.yml and retrieve them with gh run download. Preserve the installed app and its data.
- Follow .codex/skills/rustgram-device-qa/SKILL.md before shipping Android changes. Report the measured results and any untested path explicitly.
