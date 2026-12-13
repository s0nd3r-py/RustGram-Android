---
description: Update only assigned RustGram architecture documentation from real callers
agent: codemap-writer
model: xingchi/gpt-6.3-astra
subagent: true
---

Update the assigned architecture map: $ARGUMENTS

Read `.opencode/instructions/engineering.md` and the canonical ECC
doc-updater/update-codemaps sources in `docs/engineering-workflow.md`. Map actual
Gradle modules, Telegram Java/Kotlin entry points, Rust/JNI ownership, optional
runtime contracts, Worker boundaries and CI artifact flow. Verify every source
path and distinguish production callers from exported helpers. Edit only the
assigned documentation; prefer the existing docs structure. Record inspection
date/revision and unresolved edges. Do not install a generator, fabricate scans,
overwrite another owner's map, or claim build/device verification.
