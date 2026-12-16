Pinned widget integration
=========================

Source cohort: Cherrygram `254241cfe5aa1ee6b73c991c4cd6818cc2c932c4`.
`widget-cohort.json` records SHA-256 hashes of the 68 upstream native, Java,
AIDL and asset files and the three gitlinks. It is checked in so verification
works in shallow CI checkouts without fetching the upstream application's history.
The upstream `twidget.cmake` is adapted for a standalone client archive.
Java and UI changes belong to their respective integration lanes.

Native separation
-----------------

* `libtwidget.so` links only the engine archive `libtwidget_rust.a`, with Nova,
  sandbox and renderer. Rust panics unwind so the upstream catch boundaries work.
* `libtmessages.49.so` links `libtwidget_client.a`, built from the unchanged client
  crate and its filters/gesture/wire dependencies with `panic=abort`.
* The complete client archive is first prelinked with NDK `ld.lld -r --whole-archive`.
  `llvm-objcopy --wildcard --keep-global-symbol='twc_*'` localizes its other
  definitions. `llvm-ar rcsD` produces a single-member deterministic archive.
  `verify_widget_client_symbols.py` checks the actual archive's global definitions
  against every C API declaration in the client header and rejects leaked symbols.
* Both packaged ARM ABIs are rebuilt; armeabi-v7a has overflow checks enabled.
  No upstream binary or stale `COMMITS` stamp is used. Nova provenance resolves
  `nova-safe` and fails for missing, incorrect or dirty pinned source trees.
* No `libtgrust.a`, MTProto engine, foreign SQLite, or QuickJS engine is imported.
  Speech archives must retain only their own `tinyasr_*` / `tinylid_*` APIs.

Focused validation
------------------

Run from the repository root after the Java writer's cohort is present:

```
python3 Tools/ci/verify_widget_cohort.py --java-root "$PWD" --output widget-source-contract.json
bash -n TMessagesProj/jni/prebuild/build_twidget_rust.sh
bash TMessagesProj/jni/twidget/rust/oracle/build.sh
```

The source check verifies the pinned hashes, gitlinks, assets' manifest hashes,
obsolete bytecode removal, CMake archive separation, engine header agreement,
registered JNI descriptors, and presence of engine JNI entry points. The remaining
Java native methods resolve by exported JNI name. The upstream engine export map
exposes `Java_*` and `JNI_OnLoad` only. Source agreement does not establish final
binary exports or runtime correctness.

The warm-ndk workflow provisions Rust **1.99.1** and both Android targets before
CMake. It builds both archives, checks the actual client symbols, builds the C++
encoding oracle, and runs the engine's session/render/encoding tests with
`TWIDGET_RUST_ENCODE_ORACLE` set, plus client/filter/gesture/wire tests. Cache keys
include source pins, toolchains, locks, assets and build scripts. It preserves
source contracts, per-ABI archive provenance, the symbol report and fresh engine
`COMMITS` in the native evidence artifact. Nested Nova tests/test262 and sandbox
QuickJS submodules are not initialized.

Local validation uses Termux Rust 1.96.0 without rustup; it cannot establish an
exact Rust 1.99.1 build. Android archive isolation and Rust behavior tests require
the configured CI run. The parent owns settled CI, final DSO exports and device
validation. No CI run or release is triggered by this lane.

Cross-lane requirements
-----------------------

The ApplicationLoader owner should add an early return in
`onConfigurationChanged` when `WidgetEngineService.isEngineProcess()` is true.
The existing delayed `WidgetSandboxSession.prewarmEngine` call is sufficient.
The manifest owner should add application
`android:zygotePreloadName="org.telegram.utils.twidget.WidgetEnginePreload"` and
the `WidgetEngineService$Forked` isolated service with process `:widgets`,
`android:useAppZygote="true"`, `android:exported="false"` and target API 29.
The parent should reconcile shared root native/workflow hunks with other lanes.

Licensing and preservation
--------------------------

The pinned twidget source carries BSD-3-Clause licensing and Nova carries MPL-2.0.
Existing source notices and upstream documentation remain preserved. At sandbox
pin `e4601ae1873e5421d46eb4020124241531460adf`, the prior licensing review found
no root license or manifest grant. This integration does not invent one; that
source-permission gap remains reported to the parent. The sandbox/renderer
assets remain byte-for-byte upstream, including minified sandbox bundle trailing
whitespace flagged by `git diff --check`.
