---
description: Produce a source-grounded RustGram plan with ownership and acceptance evidence
agent: planner
model: xingchi/gpt-6.3-astra
subagent: true
---

Plan this work: $ARGUMENTS

Read `.opencode/instructions/engineering.md`, the real module layout and the ECC
planner/plan sources linked in `docs/engineering-workflow.md`. Return requirements,
specific source paths, task IDs, dependencies, file owners, acceptance criteria,
CI targets and device limits. Use the existing authorization and scope. Do not
reopen settled choices or add an approval gate to already-authorized work.
Return the plan to the parent; do not modify runtime code or launch agents.
