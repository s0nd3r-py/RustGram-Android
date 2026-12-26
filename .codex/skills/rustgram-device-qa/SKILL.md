---
name: rustgram-device-qa
description: Stress RustGram's Telegram UI, plugin isolation, rendering, media and reconnect on a GitHub Actions Android emulator before release.
---

1. Keep all Android actions in GitHub Actions. Never call ADB, use a physical device, launch a local AVD or run Gradle on the workstation. The only local test command is cargo test --locked --lib in rustgram-core.
2. Run build_rustgram.yml for the specific Git commit. Confirm the artifact digest, version, package name, compatible probe signature and ABI. Accept only an emulator serial and a build reporting ro.kernel.qemu=1 in the CI harness. Use synthetic content and a disposable AVD without user accounts or credentials.
3. Warm up the same fixture and record the display mode, viewport, theme and app PID. Save dumpsys meminfo before and after. Reset app gfxinfo before each timed scenario. Repeat matched swipes, chat transitions, theme changes, bubble-radius drags, profile animations and a static control. Toggle connectivity on the AVD, restore it and assert recovery. Exercise imports, hooks, errors and disposal of isolated plugins.
4. Collect dumpsys gfxinfo me.s0nd3r.rustgram framestats, janky frames, p50/p90/p95/p99, memory, bounded error-only logcat, screenshots and explicit scenario assertions even on failure. Inspect the screens for clipped rows, spacing, light and dark contrast, controls and correct navigation. Fail the job on crashes, ANRs, failed assertions or missing evidence.
5. Download the evidence with gh run download. Compare runs with matching AVD image, display mode, fixture and script. Distinguish renderer timings from actual vsync and host performance. Record dispersion, failed scenarios and unverified behavior. Never extrapolate AVD performance to phones or treat a simulated response as a live payment or real Telegram delivery.
