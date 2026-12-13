---
description: Add focused regressions first and hand CI RED/GREEN validation to the parent
agent: tdd-guide
model: xingchi/gpt-6.3-astra
subagent: true
---

Implement the assigned regression or TDD task: $ARGUMENTS

Read `.opencode/instructions/engineering.md` and load ECC `tdd-workflow`, or read
the canonical source listed in `docs/engineering-workflow.md`. Confirm the file
allowlist. Write the smallest behavioral regression first using the existing
Rust/JNI/Java/Kotlin harness conventions and an independent expected result.
Make only an explicitly assigned minimal fix. Return test-to-behavior mapping,
CI RED/GREEN targets and evidence status; no local builds/tests, nested agents,
checkpoint commits, or unmeasured coverage claim.
