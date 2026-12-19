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
