## Summary
<!-- Briefly describe what changed and why -->

## Affected Subsystems
- [ ] Android UI / App (`TMessagesProj`, `TMessagesProj_App`)
- [ ] Rust Core (`rustgram-core`)
- [ ] Feature Modules (`feature_geckoview`, `feature_bot_python`)
- [ ] Cloudflare Worker (`cloudflare-worker`)
- [ ] Build / Docs / Configuration

## Checklist
- [ ] Verified Light, Dark, and OLED theme compatibility (no visual regressions)
- [ ] `cargo test --manifest-path rustgram-core/Cargo.toml --locked --lib` passes (if Rust changed)
- [ ] `npm --prefix cloudflare-worker run typecheck` and `test` pass (if Worker changed)
- [ ] `./gradlew :TMessagesProj_App:assembleAfatDebug` succeeds
- [ ] No hardcoded secrets, third-party ad/tracker endpoints, or temporary debug stubs
