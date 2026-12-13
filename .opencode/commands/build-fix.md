---
description: Repair an assigned CI build failure with a minimal scoped patch
agent: build-error-resolver
model: xingchi/gpt-6.3-astra
subagent: true
---

Diagnose and repair the supplied CI failure: $ARGUMENTS

Read `.opencode/instructions/engineering.md` and the canonical ECC
build-error-resolver/build-fix sources in `docs/engineering-workflow.md`. Require
the failing job, revision, diagnostic and file allowlist. Trace the first causal
error through actual Gradle/Cargo/NDK/Worker inputs. Apply only an assigned minimal
fix; explain downstream errors and the exact CI recheck needed. If ownership or
diagnostics are missing, return the bounded diagnosis. Do not build locally,
delete caches/lockfiles, install tools, weaken gates, commit, push or dispatch CI.
