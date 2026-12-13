---
description: Review RustGram trust boundaries using concrete source and caller evidence
agent: security-reviewer
model: xingchi/gpt-6.3-astra
subagent: true
---

Security-review this scope: $ARGUMENTS

Read `.opencode/instructions/engineering.md` and load ECC `security-review`, or
read the canonical source in `docs/engineering-workflow.md`. Trace relevant
native buffers, authentication, dynamic runtime/module loading, SQLite, intents
and Worker authorization. Return concrete source-to-boundary findings and safe
regression designs, redacting sensitive values. Distinguish an exported local
API misuse from an app-reachable or network-reachable defect. Do not contact
live services, execute payloads, rotate credentials, publish or launch agents.
