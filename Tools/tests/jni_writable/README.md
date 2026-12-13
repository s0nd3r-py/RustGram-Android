# JNI-08 writable-buffer regression handoff

Parent CI command, from the repository root:

```sh
python3 Tools/tests/jni_writable.py
```

Add it after JDK 17 setup and the locked Rust core checks in the existing
GitHub Actions `verify` job. Python 3.11+ is required. The script refuses
compilation/test execution outside GitHub Actions. Workflow integration belongs
to the parent; this task does not edit or dispatch workflows.

The temporary crate uses the complete current `jni_buffers.rs`, the actual
six AES export bodies, the actual `nativeSortDialogsBuffer` export body, both
production AES compute implementations, and the complete production packed
dialog sorter/comparator/scratch code. It extracts these regions with unique
source anchors and removes only the three Utilities exports' Android cfg gates.
Imports and containing modules/types are fixture scaffolding; mutation,
validation, algorithms, and buffer access are production code. The only error
variant these methods need is represented with its existing payload. There is
no substitute AES implementation or substitute JNI mutator in the Rust fixture.

Java class shells use the six native declarations extracted from production,
including Utilities' private IGE visibility (invoked via reflection). A Java
static declaration stands in for the sorter after checking its actual Kotlin
`@JvmStatic` declaration. JDK native symbol resolution invokes the actual exports;
production `JNI_OnLoad`, the full Kotlin class and its wrapper are not exercised.

The release cdylib uses the production optimization/panic profile. Direct
dependencies match the production lockfile; the isolated fixture lockfile is
generated offline, then the build uses `--locked --offline`. This does not replace
locked checks of the full production crate. The fixture directory, input hashes,
library hash and JVM crash logs are retained on the CI runner for diagnosis.

The seven separate JVM groups run with `-Xcheck:jni`; a native crash or timeout
fails its group and the command. The Java checks throw explicitly and do not
depend on JVM assertions being enabled.

| Target | Expected assertions |
| --- | --- |
| All six AES exports | Read-only direct views, their duplicates and slices reject without changing any backing bytes, key, IV or cursor; bridge returns false; Utilities returns void |
| Writable AES controls | Encrypt/decrypt bytes against independent expectations; explicit offsets and unaligned sliced addresses; full-owner guard bytes, cursor/mark preservation, zero lengths, negative/out-of-capacity ranges, heap/null rejection |
| CBC/CTR | Published AES-256 NIST SP 800-38A CBC/CTR vectors, including partial CTR blocks and counter carry; expected CBC IV policy differs between the two APIs; CTR leaves the Java IV unchanged |
| IGE | Independent JCE AES/ECB recurrence validated against a published AES-256 ECB vector; multiple blocks and nonzero IV halves; Utilities updates ciphertext/plaintext IV halves, bridge preserves its existing output/original-second-half policy and both change-IV settings |
| Sorter | Read-only rejection without mutation; writable sorted and unsorted records in both modes; literal expected order with folder/pin/unread/date/tie cases; only output-prefix bytes change; heap/short/huge-count rejection; current null/nonpositive-count no-op success |

This handoff was prepared against `f4b09aab0bab8f28f32c8eea2f3f62825684949b`
with unrelated concurrent changes present. JNI-08 changes and fixtures remain
uncommitted. Check `sources.json` from a future CI run for the exact source inputs.

**NOT RUN:** baseline reproduction, the new host harness, Rust/JVM compilation
or tests, the full crate's test/check/clippy/fmt commands, Android ABI builds,
APK assembly/installation, and device checks. No CI run was dispatched or rerun.
No runtime RED/GREEN evidence is claimed. **Coverage not measured.**

Host results cannot establish ART behavior, production registration/loading,
Kotlin wrapper behavior, generated bindings, real app concurrency/exclusive
ownership of direct memory, or ARMv7 address-width behavior. The intended future
Android checks use matching production libraries on ARM64 and ARMv7 and synthetic
buffers with the same rejection/no-mutation and writable control cases. Host
`-Xcheck:jni` does not prove Rust aliasing safety. No device/account/UI/data/protocol
operations are part of this task.
