# RustGram engineering workflow

This project adds 30 native OpenCode V2 subagent profiles and ten command entry
points. Profiles are reusable definitions. Their presence does not mean they
were launched or that their review work is complete. Runtime execution requires
a real parent dispatch and an evidence-bearing report.

The governing policy is
[engineering.md](../.opencode/instructions/engineering.md), loaded by
[the project config](../.opencode/opencode.json) alongside [AGENTS.md](../AGENTS.md).
The user's current task boundaries and authorizations win over imported workflow
examples. All specialized profiles and project commands select
`xingchi/gpt-6.3-astra`; this config sets no default model, provider, primary agent,
plugin, hook, global setting or third-party skill source.

## Native layout and portability

OpenCode discovers `.opencode/agents/*.md`, `.opencode/commands/*.md` and
`.opencode/skills/<id>/SKILL.md` automatically. Agent Markdown bodies are system
prompts. Agent frontmatter uses `description`, `mode: subagent`, `model` and the
V2 ordered `permissions` array; command frontmatter uses `description`, `agent`,
`model` and `subagent`. No V1 `tools`, `prompt`, singular `permission`, or model
aliases are imported.

V2 documentation used for these assets:
[agents](https://opencode.ai/docs/agents),
[commands](https://opencode.ai/docs/commands),
[permissions](https://opencode.ai/docs/permissions),
[skills](https://opencode.ai/docs/skills),
[instructions](https://opencode.ai/docs/instructions) and
[configuration](https://opencode.ai/docs/config).

The project deliberately omits a `skills` config field: local custom skills and
selected upstream skills installed by the skill owner use automatic discovery.
Seven custom RustGram skills, 17 curated ECC skills, and nine selected
Superpowers/Chris Banes skills are installed with supporting files, provenance,
licenses, and the RustGram execution policy. The native location registry on
2026-12-13 exposed 43 skills, including these 33 project skills.

If an installer later uses V2's `skills` option, it is an **array of source
directories or catalog URLs**, not `skills.paths`. Relative entries resolve from
the active OpenCode working directory, not the `.opencode` config directory.
Do not add a whole upstream catalog just to get a few skills. Prefer selected
native directories with their references and licenses. A symlink is usable only
while its target exists; use relative links for the documented sibling layout,
or a portable setup manifest that resolves canonical directories on each machine.
Do not commit a Termux absolute path as project configuration.

The source references below assume this workspace layout:

```text
work/
  RustGram-Android/
    .opencode/{agents,commands,instructions,skills}/
  setup-sources/
    everything-claude-code/
    superpowers/
    chrisbanes-skills/
```

Paths in profile prose are repository-relative unless they are Markdown links;
Markdown links resolve from the containing file. The canonical ECC checkout is
`../setup-sources/everything-claude-code` from the repository root. Read the
installed skill by exact ID first. If not installed, read the linked canonical
source, retaining its own base directory for references. On another machine,
locate the installed source or restore the documented sibling checkouts; disclose
an unavailable source instead of pretending it loaded. This fallback is a file
reference, not automatic skill registration or an upstream prompt import.

## Actual project boundaries

| Boundary | Source of truth and review concern |
| --- | --- |
| Android modules | [settings.gradle](../settings.gradle), `TMessagesProj`, `TMessagesProj_App`, `variants`, `TMessagesProj_Modules/media`; preserve variant and ABI relationships |
| Telegram client | `TMessagesProj/src/main/java/org/telegram/{messenger,tgnet,ui}`; trace existing queues/controllers/views rather than invent a presentation stack |
| RustGram integration | `TMessagesProj/src/main/java/me/s0nd3r/rustgram/{core,features,presence,pet,botstudio,web,ui}`; follow Android ownership and active consumers |
| Native compute and transport | `rustgram-core/src`, `rustgram-core/Cargo.toml`, `rustgram-core/build.rs`, `TMessagesProj/jni`; include direct JNI, generated UniFFI and ARM64/ARMv7 |
| Transfers | `FileLoader.java`, `FileLoadOperation.java`, `FileUploadOperation.java`, `ConnectionsManager.java`, `rustgram-core/src/{file_loader,mtproto}.rs`; distinguish normal app requests from separate exported helpers |
| Optional runtimes | `bot_contract`, `feature_bot_python`, `miniapp_contract`, `feature_geckoview`; match host interface, payload metadata, class loader, R8 and packaged libraries |
| Cloudflare service | `cloudflare-worker/src`, `cloudflare-worker/wrangler.toml`, Worker lockfile and deploy workflow; preserve auth, sync protocol and migrations |
| Build and evidence | `buildSrc`, `gradle`, `.github/workflows/build_rustgram.yml`, `Tools/tests`, `Tools/benchmarks`, [development](development.md), [verification](verification.md), [function inventory](testing/function-inventory.md) |

Generated `rustgram_core.kt`, JNI libraries and prebuilt archives require matched
build provenance. Do not hand-edit generated bindings or infer a binary's
contents from a nearby lockfile. Current stabilization observations live in
[stabilization-2026-12-13.md](stabilization-2026-12-13.md); revalidate them at the
assigned revision rather than treating historical results as current proof.

## Skill ownership and deduplication

Choose one primary workflow per concern. Read the actual selected source before
reuse; these links are not a claim that every skill has been installed.

| Concern | Primary source | Local adaptation |
| --- | --- | --- |
| TDD | ECC [tdd-workflow](../../setup-sources/everything-claude-code/skills/tdd-workflow/SKILL.md) | Regression first; RED/GREEN executes in CI; parent owns commits; report measured coverage only |
| Code review | ECC [code-reviewer](../../setup-sources/everything-claude-code/agents/code-reviewer.md) and [code-review](../../setup-sources/everything-claude-code/commands/code-review.md) | Real callers, triggers and invariants; no publication, mutation or blanket immutability/style findings |
| Verification | ECC [verification-loop](../../setup-sources/everything-claude-code/skills/verification-loop/SKILL.md) | Inspect exact-revision CI outcomes; static, host and device evidence remain distinct |
| Security | ECC [security-review](../../setup-sources/everything-claude-code/skills/security-review/SKILL.md) | Android/JNI/module/Worker trust boundaries; no live probes or credential operations |
| Team coordination | Installed ECC [team-agent-orchestration](../.opencode/skills/team-agent-orchestration/SKILL.md), [canonical source](../../setup-sources/everything-claude-code/skills/team-agent-orchestration/SKILL.md) | Parent owns tasks, native V2 dispatch and evidence; reuse the existing board without an external orchestrator |
| Optional team decision/role gap | ECC [dev-team](../../setup-sources/everything-claude-code/skills/dev-team/SKILL.md), [team-builder](../../setup-sources/everything-claude-code/skills/team-builder/SKILL.md) | Use inline lenses or role selection only as needed; no nested agents or Claude CLI dependency |
| Root-cause investigation gap | Superpowers [systematic-debugging](../../setup-sources/superpowers/skills/systematic-debugging/SKILL.md) | Trace evidence through boundaries; keep ECC TDD and verification; use CI for reproductions |
| Unsettled product decision gap | Superpowers [brainstorming](../../setup-sources/superpowers/skills/brainstorming/SKILL.md) | Use only for an actual missing decision; honor settled scope and existing authorization |
| Detailed interface/step gap | Superpowers [writing-plans](../../setup-sources/superpowers/skills/writing-plans/SKILL.md) | Supplement ECC plan with exact consumed/produced interfaces and acceptance, without another approval ritual |
| Inline execution/ledger gap | Superpowers [executing-plans](../../setup-sources/superpowers/skills/executing-plans/SKILL.md) | Use a task ledger and existing assignment; parent handles dispatch/commits/CI; no second workflow stack |
| Kotlin domain decisions | Chris Banes [API design](../../setup-sources/chrisbanes-skills/skills/kotlin-api-design/SKILL.md), [control flow](../../setup-sources/chrisbanes-skills/skills/kotlin-control-flow/SKILL.md), [concurrency and Flow](../../setup-sources/chrisbanes-skills/skills/kotlin-concurrency-and-flow/SKILL.md) | Caller contracts, actual Kotlin version, lifecycle and cancellation; retain existing views |
| Physical configuration comparisons | Chris Banes [android-benchmark-comparison](../../setup-sources/chrisbanes-skills/skills/android-benchmark-comparison/SKILL.md) | Comparable artifacts, workloads, repetitions, run order and device conditions; no claim from host timing |

Do not additionally install Superpowers TDD, review, verification or parallel
orchestration merely because another source links to them. Do not install Compose
skills or `gradle-run` as a reason to migrate views or run a local build. Optional
domain skills should add missing expertise rather than duplicate a primary
workflow. Skill installation must preserve supporting files and provenance.

## Thirty specialized profiles

Each file includes an actual source scope, role-specific acceptance criteria and
evidence contract. Review roles are read-only. `tdd-guide`, `build-error-resolver`
and `codemap-writer` allow edits only within declared eligible areas; a parent
assignment must narrow that further. Shell access is limited to Git inspection;
build/test execution, commits, pushes and nested dispatch are unavailable to
these profiles. Tool permissions support the workflow but do not replace the
parent's ownership ledger or constitute an operating-system sandbox.

| Profile | Responsibility | Output and acceptance |
| --- | --- | --- |
| `planner` | Source-grounded implementation plan | Tasks with files, dependencies, CI assertions and clear ownership |
| `architect` | Android/Rust/native/module boundaries | Active data flow, alternatives, ownership cost and compatibility |
| `team-planner` | Plan parent dispatch and synthesis | Non-overlapping waves and actual-evidence ledger schema |
| `code-reviewer` | Cross-language changes and callers | Concrete defects with defensible severity or bounded zero findings |
| `security-reviewer` | Trust boundaries and sensitive paths | Reachable failure, redacted evidence and safe remediation |
| `tdd-guide` | Assigned regression-first patches | Independent oracle, expected RED/GREEN and honest CI status |
| `build-error-resolver` | Supplied CI diagnostics | Minimal owned fix and exact CI job to rerun |
| `rust-reviewer` | Rust ownership, errors and concurrency | ARM32/64 contracts, panic/allocation implications and tests |
| `kotlin-reviewer` | Kotlin API, cancellation and Flow | Caller-visible lifecycle and interop behavior |
| `java-reviewer` | Telegram Java queues and controllers | Ownership, stale callbacks, null/error behavior and callers |
| `cpp-reviewer` | C/C++ and native integration | Lifetime/RAII, bounds, locks, ABI and actual load path |
| `jni-ffi-auditor` | Java/Rust/C boundary contracts | Handle and buffer lifetime, aliasing, signature and rejection evidence |
| `mtproto-reviewer` | Active protocol and connection state | Framing, session/handshake/reconnect invariants and production path |
| `transfer-specialist` | Downloads/uploads and scheduling | Byte integrity, accounting, retries, cancellation and isolation |
| `media-pipeline-specialist` | Decode/cache/avatar/video lifecycle | Exact decode/render ownership, bytes and cleanup regressions |
| `bitmap-dsp-optimizer` | Pixels, blur and PCM compute | Equivalence, stride/alpha/rounding and measured allocation plan |
| `lifecycle-power-reviewer` | Hidden work, callbacks and power | Owner/attach/resume/stop matrix and bounded measurement claims |
| `storage-sqlite-reviewer` | SQLite, persistence and vault | Row/handle/bind lifetime, encodings and preserved stored data |
| `sync-state-reviewer` | Dialog reload, drafts and effects | State transitions, local-send survival and account separation |
| `bot-runtime-reviewer` | JS/Python Bot Studio runtime | Application/context, cancellation, failure and host contract |
| `module-linkage-reviewer` | Optional APK/native payload linkage | Host/API metadata, R8/classloader and ABI evidence |
| `worker-reviewer` | Cloudflare API, auth and storage | Bounded inputs, authorization, protocol and migration compatibility |
| `dependency-auditor` | Locks, native/vendor provenance | Advisory applicability and source-to-artifact evidence limits |
| `ci-verifier` | CI and artifact verification | Exact revision/run/job results; unrun and device gaps explicit |
| `performance-analyst` | Benchmark evidence and bottlenecks | Comparable workload, raw data, variability and bounded conclusions |
| `test-coverage-analyst` | Behavioral gaps and measured coverage | Function/branch scope, denominator and meaningful missing cases |
| `device-qa-planner` | Authorized device test design | Synthetic scenarios, restoration ledger and device acceptance plan |
| `telegram-ui-reviewer` | Concrete existing UI defects | Telegram/iOS consistency, glass/themes and observable defect evidence |
| `codemap-writer` | Assigned architecture documentation | Verified paths/callers, inspection revision and unresolved edges |
| `harness-auditor` | Native V2 assets and skill overlap | Static config/permission/source checks and sanitized skill drafts |

## Commands and complete routing

Every command takes `$ARGUMENTS` as task text. Include the task ID, exact paths,
baseline, acceptance and supplied evidence; command arguments are never inserted
into shell blocks. A command template's `@path` is ordinary text in V2, so these
commands explicitly ask the agent to read files instead of implying attachments.

| Command | Native destination | Intended use |
| --- | --- | --- |
| `/plan <task>` | `planner`, child | Source-grounded tasks and CI/device acceptance |
| `/orchestrate <plan/scope>` | `build`, current parent | Real native dispatch, factual session ledger and integration |
| `/tdd <task + allowlist>` | `tdd-guide`, child | Focused regressions and an explicitly assigned minimal fix |
| `/code-review <scope>` | `code-reviewer`, child | Concrete source/caller review, returned to parent |
| `/security <scope>` | `security-reviewer`, child | Security review of the stated trust boundary |
| `/build-fix <CI evidence + allowlist>` | `build-error-resolver`, child | Minimal fix for an actual CI failure |
| `/verify <revision + CI evidence>` | `ci-verifier`, child | Verify observed checks and record remaining limits |
| `/checkpoint create/verify/list <name or record>` | `ci-verifier`, child | Non-mutating source/verification checkpoint returned to parent |
| `/learn <evidence>` | `harness-auditor`, child | Sanitized reusable guidance draft; no global persistence |
| `/update-codemaps <assigned docs + scope>` | `codemap-writer`, child | Existing-doc update based on verified modules and callers |

Three additional requested ECC operations are explicit modes of those ten entry
points, preserving complete routing without three near-duplicate commands:

| Requested operation | Invocation here | Canonical source |
| --- | --- | --- |
| `test-coverage` | `/code-review --coverage <scope + CI reports>` | [ECC test-coverage](../../setup-sources/everything-claude-code/commands/test-coverage.md) |
| `skill-create` | `/learn --skill-create <history/evidence>` | [ECC skill-create](../../setup-sources/everything-claude-code/commands/skill-create.md) |
| `harness-audit` | `/verify --harness <asset scope>` | [ECC harness-audit](../../setup-sources/everything-claude-code/commands/harness-audit.md) |

Coverage mode analyzes artifacts and gaps; use `/tdd` for an assigned test patch.
Skill-create mode returns a deduplicated draft to the skill owner. Harness mode
checks native V2 structure and links; it does not fabricate the ECC script's
score. If the deterministic ECC audit is separately requested, the parent must
read the real script/dependencies first and use its unmodified results. That
cross-harness rubric is not proof of native V2 compatibility.

Other adapted command sources:
[checkpoint](../../setup-sources/everything-claude-code/commands/checkpoint.md),
[plan](../../setup-sources/everything-claude-code/commands/plan.md),
[build-fix](../../setup-sources/everything-claude-code/commands/build-fix.md),
[learn](../../setup-sources/everything-claude-code/commands/learn.md),
[update-codemaps](../../setup-sources/everything-claude-code/commands/update-codemaps.md).
ECC no longer has canonical `verify.md`, `tdd.md`, `security-review.md` or
`orchestrate.md` command files at the recorded revision; the local commands route
to the real canonical skills above rather than linking missing legacy files.

## Planned execution waves

These are proposed audit/implementation waves, **not an execution record**. The
parent selects the subset needed for the authorized task, checks current agent
availability, and records each real launch. Thirty profiles do not imply that
thirty workers should run concurrently. Roles appearing together may inspect
overlapping code, but only separately owned files may have concurrent writers.

| Wave | Profiles | Dependency and acceptance |
| --- | --- | --- |
| 0: scope and interfaces | `planner`, `architect`, `team-planner` | Confirm active paths, ownership and invariants before assigning changes |
| 1: native contracts | `rust-reviewer`, `cpp-reviewer`, `jni-ffi-auditor`, `storage-sqlite-reviewer` | Use wave 0 map; return boundary/caller evidence and focused CI regressions |
| 2: network and state | `mtproto-reviewer`, `transfer-specialist`, `sync-state-reviewer`, `java-reviewer` | Preserve protocol, byte order/accounting, local sends and stale-callback isolation |
| 3: rendering and work | `media-pipeline-specialist`, `bitmap-dsp-optimizer`, `lifecycle-power-reviewer`, `performance-analyst`, `telegram-ui-reviewer` | Concrete defects, equivalence and bounded measurements; no UI redesign |
| 4: runtime and service | `kotlin-reviewer`, `bot-runtime-reviewer`, `module-linkage-reviewer`, `worker-reviewer`, `dependency-auditor`, `security-reviewer` | Match optional payloads and host contracts; verify auth/provenance without live operations |
| 5: integration evidence | `tdd-guide`, `build-error-resolver`, `code-reviewer`, `test-coverage-analyst`, `ci-verifier`, `device-qa-planner`, `codemap-writer`, `harness-auditor` | Integrate only assigned fixes; parent runs CI; record exact artifacts and pending device/coverage checks |

For each real task, maintain this ledger in the parent's existing task board:

```text
Task ID | owner/profile | exact allowed files | baseline and dirty paths
Depends on | acceptance behavior | required CI/device evidence
Actual session ID or inline | status | report/patch/evidence reference
Integration revision | remaining risks | next owner
```

Use `planned`, `running`, `returned`, `integrated`, `verified`, `blocked` or
`not run`. `running` requires an actual session; `returned` requires its report;
`verified` requires the named acceptance evidence. A source-only result may be
complete as an audit while its implementation/CI/device follow-up remains open.

## Asset task board

This board records only the work owned by this asset task. It makes no assertion
about the count or completion of other parent-session workers.

| ID | Owner | Deliverable | State and evidence |
| --- | --- | --- | --- |
| ASSET-01 | Asset author, inline child assignment | Read project boundaries, V2 docs and applied upstream sources | Inspected; module/build/docs/source references are recorded above |
| ASSET-02 | Asset author | 30 profiles, ten commands, policy and portable project config | Written and statically validated; 43 owned files total |
| ASSET-03 | Skill owners / parent | Seven custom skills plus selected canonical upstream installation and manifests | Installed: seven custom, 17 ECC, nine Superpowers/Chris; native registry confirms discovery |
| ASSET-04 | Asset author | Parse frontmatter/JSON, verify models/routes/permissions/links and whitespace | Static checks passed; results below; this does not test application behavior |
| ASSET-05 | Parent | Confirm native registry discovery and distinguish definitions from executions | Location API confirms 38 agents including all 30 project profiles, 43 skills and 14 commands including all ten project commands; execution ledger is separate |
| ASSET-06 | Parent / assigned verifier | Integrate product fixes and inspect current CI/device/coverage results | Separate task; no result inferred from these assets |

The actual dispatched-session index is
[agent-execution](audits/agent-execution.md). The current integration board
tracks owned follow-ups separately from installed profiles:

| Task | Owner session | Files / acceptance | State |
| --- | --- | --- | --- |
| JNI-01/02/07/08, SS-04/06, runtime startup | Parent; returned native/storage/game owners | Native ownership, SQLite/JNI/game fixtures and locked core in Actions | Integrated in `3cf0141f`; CI pending |
| SS-01/02/05 recovery | `ses_d9370ecacffebpV73oT7uW40c2` | Migration helper and recovery fixtures; preserve rows, params and recoverable files | Helper/fixtures integrated in `ed3ffcf8`; lifecycle integrated in `2ab099c0`; CI pending |
| SS-03/08 identity | `ses_d934ba5e8ffemarp4o7ZR04TJY` | Vault/storage exports, dispatcher, MessagesStorage/Controller; stale generation rejection and valid caller preservation | Integrated in `2ab099c0`; narrow inbound update seam assigned to network owner; CI pending |
| NET-INT-07 | `ses_d93714b30ffeEY1CkqsQ923OW1` | Java callbacks, request manager and lifecycle fixture; cancellation and cleanup ownership | Integrated in `e789e470`; follow-up review returned zero blockers; CI pending |
| NET-INT-13 | `ses_d93714b30ffeEY1CkqsQ923OW1` | ConnectionsManager inbound updates and callback fixture; carry origin token through stage queue | Integrated in `50b7c5e8`; ingress/decode/stage token regressions await CI |
| DEP-COMPAT | `ses_d937ecb16ffe9tbUgmcjuHw0Cp` | OkHttp declaration, compatibility fixture and dependency audit; AAR compile SDK gate | Integrated in `145be375`; CI pending |
| ECC-PATCH | `ses_d93668ed9ffenKrhGdkUSeNFYN` | External V2 adapter only; patch attribution, native reload/smoke evidence | 26 adapter tests passed; parent reload and real two-file patch attribution PASS, external parent-live-smoke.json |
| RV-NATIVE-05 / RV-CI-07 / RV-RECOVERY-09 | `ses_d938c2746ffe9fAyDfw5v14v29` | Read-only native/SQLite/JNI, workflow and recovery integration review | Consuming-callsite fixture corrected; workflow and final narrow recovery review returned zero new confirmed findings; runtime checks pending |
| RV-RECOVERY-04 / RV-IDENTITY-08 / RV-IDENTITY-11 / RV-IDENTITY-12 | `ses_d9389540effeFHwmAjFhFwx2W8` | Read-only recovery and asynchronous identity review | Prior blockers corrected; RV-IDENTITY-12 returned zero unresolved blockers in the bounded static review; CI pending |
| RV-NET-06 / RV-NET-10 | `ses_d93818889ffeCiO6K4BJiwgHDU` | Read-only native request lifecycle review | Initial two findings corrected; follow-up returned zero blockers in inspected source/regressions; execution pending |
| CI-WAMR-14 | `ses_d930d2b4fffeq5fQm2JYncUtxE` | Read-only handoff for `Tools/ci/verify_wamr.py` and builder, baseline `983c4ced`; parent owns patch/fixture/workflow | All four ABI validations and evidence artifacts PASS in 49051131535 at ecc533e7 |
| CI-RUST-15 | `ses_d930d2b4bffemH8rSZxD4SRJ06` | Test sections in `rustgram-core/src/lib.rs` and `src/tgnet/manager.rs`; baseline `983c4ced` | Test-only repair GREEN in 49050462513 at 51756c0e: 158/158 Rust tests and complete verify job PASS |
| CI-SDK-16 | Parent | `DatabaseMigrationHelper.syncRecoveryPath`, `Tools/tests/database_recovery*`; baseline ecc533e7 | Repair public-SDK directory sync and add type/fsync/descriptor regression; GREEN pending |
| RV-SDK-17 | `ses_d92f0e1ddffeYGWj4PDXJiaFWy` | Read-only current source at 508db679: recovery helper and five fixture files | Zero confirmed defects; API24 source compatibility supported; child diff denied by tool permissions, parent inspected exact diff; CI/device evidence separate |
| CI-FINAL | Parent | Workflow, exact-revision gates, APK/native/signature artifacts, merge/publication | Eight prerequisites PASS at ecc533e7; APK Java compile blocked by hidden O_DIRECTORY; device deferred, coverage not measured |

## Static acceptance for these assets

Validate JSON and parse all frontmatter as YAML. Require exactly 30 unique
profiles with nonempty descriptions/bodies, `mode: subagent`, the fixed Sol
model and native permission arrays. Require exactly ten commands with real
destinations, fixed Sol models and `$ARGUMENTS`. Check that `/orchestrate` stays
in the parent and that each child command cannot launch children.

Resolve every relative Markdown link from its file, every configured instruction
from the repository, and every cited scope path against the checkout. Check the
effective last-match permission behavior: children cannot dispatch, commit/push
or run a build/test; review roles cannot edit; writer scopes remain narrow.
Check that the project config sets no provider/default model/global source, and
that sources contain no imported V1 fields or model aliases. Review whitespace
with `git diff --check`; newly untracked files also need direct whitespace checks.
These checks are static validation only. Native registry discovery and actual
dispatch must be reported separately. No local Rust/Gradle build/test is needed
or authorized for this asset-only change.

Static validation recorded on 2026-12-13 inspected the working assets against a
checkout based on `1bc5a48a6bc20e9885a5634e8459ed5e279f5ecd`; this includes asset
changes in the working tree and does not imply that every asset was committed.
All 43 owned files passed direct whitespace and code-fence checks. JSON parsed,
and all 40 frontmatter headers passed a strict parser for the scalar fields and
ordered flow mappings used here, with native fields, models and routes checked.
The permission matrix passed 721 representative last-match decisions, including
denied nested dispatch, builds/tests, publication, out-of-scope edits and Git
output-file flags, plus the intended inspection and writer exceptions. All 130
relative Markdown links resolved, including 42 distinct upstream reference files;
the three upstream revisions matched this provenance record. Configured
instructions and cited module roots existed. Scoped `git diff --check` passed,
with direct checks also covering untracked asset files. This validates the
stored assets statically, not the native registry, runtime permission enforcement,
profile execution, application behavior or device appearance.

## Provenance and license notices

These assets are curated local adaptations and original RustGram-specific
scopes; they reference upstream prompts instead of duplicating giant bodies.
Upstream metadata, model choices, tools, approval loops and build snippets were
not imported as configuration. Applied sources were read before adaptation.

| Source | Inspected revision | License and attribution |
| --- | --- | --- |
| [Everything Claude Code](https://github.com/affaan-m/everything-claude-code) | `4adeee6732a12d1540f49a4d50a38ce8c97f9a53` | MIT, Copyright (c) 2026 Affaan Mustafa; [source license](../../setup-sources/everything-claude-code/LICENSE) |
| [Superpowers](https://github.com/obra/superpowers) | `522986dabe61efd8bee711a6ffe30df679cf6195` | MIT, Copyright (c) 2025 Jesse Vincent; [source license](../../setup-sources/superpowers/LICENSE) |
| [Chris Banes skills](https://github.com/chrisbanes/skills) | `f58bba67182c4a777a946e8c2989ba395025b3e9` | Apache-2.0; [complete source license](../../setup-sources/chrisbanes-skills/LICENSE) |

Per-profile ECC prompt links identify the applied role source. Kotlin and
benchmark profiles additionally reference Chris Banes's domain skills. Optional
Superpowers sources contribute only the gaps described in the routing table.
Other ECC prompts used for domain review are linked from their local profiles.
Local modifications replace tool/model selection, source scope, runtime-specific
examples and evidence/authorization behavior with the RustGram policy.

Retain original `LICENSE` and any applicable `NOTICE` files with installed or
redistributed upstream skill directories and their references. Symlink-based
installs retain these in the canonical checkout. An exporter that copies selected
skills must bundle the notices too; links in this document do not replace the
license accompanying redistributed source. Do not change the application's root
license as part of harness setup.

The MIT notice below applies to adapted material from the two MIT sources above:

```text
MIT License

Copyright (c) 2026 Affaan Mustafa
Copyright (c) 2025 Jesse Vincent

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
