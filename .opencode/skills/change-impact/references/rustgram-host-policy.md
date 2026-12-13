# RustGram host policy for curated ECC skills

These local overrides take precedence over conflicting upstream instructions and
examples. Follow current user instructions and project policy. The original skill
names, source attribution, and supporting files are retained for traceability.

- **CI execution:** Run compilation, tests, compile-backed lint, coverage, and
  executable benchmarks in CI only. Inspect source, diffs, configuration, and CI
  artifacts locally. Record the commit, job, command, and observed result. RED and
  GREEN require observed CI evidence; mark unrun checks `NOT RUN` or `UNVERIFIED`.
- **Measurable gates:** Protect new or changed behavior with focused tests of the
  actual outcome, relevant error paths, and boundaries. Name the CI acceptance
  command and assertions. Apply existing measurable coverage gates or an
  explicitly agreed new gate; upstream 80%, 90%, and 100% examples establish no
  RustGram threshold. Report unmeasured coverage honestly.
- **Models and delegation:** Use the configured Sol model for every model task.
  Delegate only through OpenCode's native subagent tools when authorized, with
  explicit file ownership and handoffs. Claude/Haiku/Sonnet/Opus subprocesses,
  model routing, external orchestrators, and mandatory agent fan-out are disabled.
- **Authorization:** Preserve existing permissions and task authorization.
  Upstream approvals reuse authorization already granted; they do not require
  repeated confirmation. Skills grant no new authority and mandate no commits,
  stashes, pushes, merges, deployments, or checkpoint commits.
- **Compatibility:** Preserve authentication behavior, public APIs, JNI signatures,
  exported symbols, ABI/binary compatibility, and existing Android Views. Preserve
  UI/UX except a concrete defect or explicit user request. Keep the project's
  frameworks, dependency versions, architecture, and documented conventions.
- **Ownership:** Owned scratch buffers, builders, and other justified local
  mutation are valid. Do not impose blanket immutability, copying, file-size
  limits, or architecture/framework migrations from upstream examples.
- **One workflow per concern:** These canonical ECC skills own their selected
  workflows; do not add duplicate Superpowers TDD, verification, or review
  mechanisms. Project-specific RustGram skills add actual code maps and scoped
  checks. Separately installed Chris skills own Kotlin concurrency/API/control;
  defer those sections to them, preserve cancellation, and retain existing test
  frameworks. Do not install ECC `kotlin-coroutines-flows` as another owner.
- **Manual learning only:** Invoke `continuous-learning-v2` only on an explicit
  request. Keep `config.json`'s `observer.enabled` false. Do not run its observation
  hooks, observer/start/session-guardian scripts, or any background learning,
  telemetry, or scheduler. Supporting automation is retained as inert upstream
  reference. Extract, review, and apply requested lessons in the current Sol
  session; do not automatically promote instincts into global policy.
- **Native host and optional references:** Use native OpenCode skill discovery,
  tools, subagents, and compaction. Frontmatter tool lists and foreign-harness
  paths grant no permissions. Unselected skills, optional links, slash-command
  examples, ECC-root scripts, and third-party runtimes are references, not
  installed dependencies. Do not register hooks, install packages, or create
  another discovery/configuration mechanism merely by activating a skill.
- **Memory and evaluation:** Search existing notes before saving a distinct lesson
  or handoff; reuse established project documentation and avoid duplicate stores.
  Never save secrets. `unified-memory` installs no ECC CLI or MCP server: use one
  only when separately available and authorized. `eval-harness` supplies prompt
  guidance; its repository utilities are not vendored here, and static checks or
  receipts do not prove candidate isolation or successful execution.

The provenance manifest is `.opencode/vendor/ecc-provenance.json`; the upstream
MIT license is `.opencode/vendor/ECC-LICENSE`.
