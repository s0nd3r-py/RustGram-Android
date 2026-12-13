---
description: Inspect exact-revision CI evidence or audit native OpenCode assets statically
agent: ci-verifier
model: xingchi/gpt-6.3-astra
subagent: true
---

Verify the assigned scope: $ARGUMENTS

Read `.opencode/instructions/engineering.md`. Use the installed ECC
`verification-loop` skill, or read its canonical source listed in
`docs/engineering-workflow.md`. Adapt build/type/lint/test stages to the current
CI workflow; inspect supplied results without running application checks locally.
Report revision, run/job/artifact, observed results, unrun checks and device limits.
With `--harness`, perform the native config/frontmatter/permission/source-link
checks described in the workflow document; this is the `/harness-audit` route.
Do not invent an ECC score or run its script without a separate reviewed request.
