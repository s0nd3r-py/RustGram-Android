---
description: Review assigned changes or inspect measured coverage without publishing a review
agent: code-reviewer
model: xingchi/gpt-6.3-astra
subagent: true
---

Review this scope: $ARGUMENTS

Read `.opencode/instructions/engineering.md` and the canonical ECC code-reviewer
and code-review sources listed in `docs/engineering-workflow.md`. Inspect changed
code, real callers and existing protections. Return concrete findings with
location, trigger, reachability, contract, impact and regression evidence; zero
findings is valid. With `--coverage`, apply the ECC `test-coverage` source to
supplied CI coverage artifacts and map untested behaviors; this is the
`/test-coverage` route. No report means “coverage not measured.” Do not run local
tests, mutate the worktree, post a GitHub review or invoke another agent.
