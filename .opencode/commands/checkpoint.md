---
description: Record or compare a non-mutating source and verification checkpoint
agent: ci-verifier
model: xingchi/gpt-6.3-astra
subagent: true
---

Checkpoint request: $ARGUMENTS

Apply `.opencode/instructions/engineering.md`. Read the canonical ECC
`commands/checkpoint.md` referenced in `docs/engineering-workflow.md` for the
comparison structure. For `create <name>`, return a checkpoint record containing
HEAD, assigned dirty paths, task IDs and available exact-revision CI evidence.
For `verify <record>`, compare those fields; for `list`, use records supplied by
the parent or its existing task ledger. Do not create a stash, commit, ref or
private harness log. Return the record for the parent to persist in its task
board. No measured coverage means “coverage not measured.”
