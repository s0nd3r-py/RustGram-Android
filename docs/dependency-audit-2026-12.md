# RustGram dependency audit — December 2026

Audit date: **2026-12-13**. Source baseline: `d9a026ef6320fce6bcb1bc9a5a61887e14f5643f`, with the existing working-tree changes visible during review. Inventory tables describe that audit baseline. The initial audit produced only this report; the maintenance amendment below records subsequent bounded edits, the Rhino compatibility blocker, and the CI work still required.

The strongest patch candidates are Rhino's published security fixes, WAMR's fixes for the pinned source revision, OkHttp's certificate distrust update, and a supported Kotlin plugin version outside its advisory range. GeckoView needs a release refresh and an explicit security-update cadence. The Rust locks produced four maintenance notices and one crypto advisory whose affected backend is absent on Android ARM64. Most newer crate releases do not, by themselves, justify migration.

## Scope, method, and limits

- Read the ECC `rust-patterns`, `security-review`, and `search-first` instructions before applying their review guidance.
- Read manifests, locks, build scripts, native gitlinks, and representative source consumers. Inspected `settings.gradle`, application variants, `buildSrc`, the downloadable Gecko/Python modules, Rust core, wallet adapter, and Cloudflare Worker. No version catalog or Gradle dependency lock/verification metadata was found in the inspected root configuration.
- Parsed both local Cargo format-4 locks: **240 packages / 239 registry packages** in core; **222 packages / 217 registry packages** in the wallet adapter. Path packages account for the remaining entries.
- Parsed the Worker's npm format-3 lock: **140 entries including the root**, with all 139 non-root entries marked development dependencies; these represent 138 unique name/version pairs. Queried OSV for **525 unique registry Cargo/npm coordinates**, combining these locks, and retrieved every matched advisory.
- Queried OSV for **83 active, explicit Maven name/version coordinates**, including six CameraX coordinates expanded from `camerax_version` and the test module's separate Kotlin plugin. This is declaration coverage, not a resolved Gradle graph. It excludes dependencies selected through the Firebase BOM and arbitrary transitive Maven dependencies.
- Checked current stable release information against crates.io, Maven Central, Google Maven, Mozilla Maven, npm, PyPI, and upstream releases/tags. Results are an observation on the audit date. Registry `latest`, highest stable version, and most recently published version can differ; prereleases are not upgrade targets.
- Supplemented registry matching with upstream advisories. In particular, the Maven OSV results did not include Rhino's December 11 advisories, and a Cargo/npm query cannot cover native WAMR. An empty registry result is not a security clearance.
- The initial audit performed no package installation, dependency resolution, build, test execution, benchmark, device action, commit, or push. The maintenance follow-up also leaves compilation, fixture execution, and Android validation to CI. Size, performance, exploitability in a released APK, and full Android compatibility remain unmeasured. Existing parallel work was preserved.

Several gitlink directories are empty locally, including wallet-engine, tlottie, and the Media3 fork. Remote files at their exact revisions supplied limited version/manifest evidence; their complete nested dependency graphs were not audited. Checked-in native archives exist for four ABIs, but no provenance sidecars were present beside them in this checkout. Source pins and generated headers therefore describe intended inputs, not verified archive contents.

## Findings and disposition

Priority here orders the next maintenance patches. **P1** means a concrete security or dependency-correctness reason; **P2** means bounded cleanup or a migration experiment. “Source affected” and “version affected” do not assert that an attacker can reach the defect in the shipped application.

| Priority | Finding | Evidence and applicability | Disposition |
| --- | --- | --- | --- |
| P1 | Rhino `1.7.15` has a reachable expensive-number-conversion path | `TMessagesProj/build.gradle:76`; `JsBotRuntime.kt:50–86` enters interpreted ES6 mode, initializes standard objects, and evaluates bot source. [CVE-2025-66453 / GHSA-3w8q-xq97-5j7x](https://github.com/mozilla/rhino/security/advisories/GHSA-3w8q-xq97-5j7x) explicitly includes `1.7.15` and describes excessive CPU consumption in `toFixed()` for certain inputs. This requires a script/value to be executed; no independent remote delivery path was established. | `1.9.3` contains the fixes, but its documented Android minimum is API 26. The follow-up retains `1.7.15` for this API-24 app and adds a host-only candidate fixture; promotion remains blocked. `1.7.15.1` fixes this older advisory alone and is not a complete December advisory response. |
| P1, conditional | Three newer Rhino advisories also include the declared version | [GHSA-xw97-gmxq-pqhm](https://github.com/mozilla/rhino/security/advisories/GHSA-xw97-gmxq-pqhm): Java object exposure through `initSafeStandardObjects`, fixed `1.9.3`. [GHSA-xgh8-rfvw-459v](https://github.com/mozilla/rhino/security/advisories/GHSA-xgh8-rfvw-459v): stale class caches bypass a changed `ClassShutter`, fixed `1.9.3`. [GHSA-f4j5-jgvj-7xmv](https://github.com/mozilla/rhino/security/advisories/GHSA-f4j5-jgvj-7xmv): deserialization gadget, fixed `1.9.2`. The inspected runtime uses `initStandardObjects`, and no `ClassShutter` use was found there. A search found date-parser serialization callbacks, but did not establish an attacker-controlled `ObjectInputStream` or exported Serializable ingress. | Update for the published fixes; keep application exploitability conditional. Rhino's own advisory says its Java-level controls are insufficient as a sole boundary for untrusted scripts. Evaluate process isolation separately if that is the product's trust model. |
| P1, source affected | WAMR source pin is `2.4.5`, inside published affected ranges | Exact gitlink `25bd7eb6…`; upstream `build-scripts/version.cmake` reports `2.4.5`. `build_wamr.sh:64–72` enables classic/fast interpreter, AOT, built-in libc, and WASI. [GHSA-3963-9c35-mqhg](https://github.com/wasm-micro-runtime/wasm-micro-runtime/security/advisories/GHSA-3963-9c35-mqhg) describes an unchecked guest allocator offset and native out-of-bounds write; [GHSA-7r9m-5m8j-w9gw](https://github.com/wasm-micro-runtime/wasm-micro-runtime/security/advisories/GHSA-7r9m-5m8j-w9gw) covers a 64-bit `strtol`/`strtoul` pointer write; [GHSA-v5m3-pg8j-fqrv](https://github.com/wasm-micro-runtime/wasm-micro-runtime/security/advisories/GHSA-v5m3-pg8j-fqrv) names this exact commit for an invalid `realloc` pointer crash. | Advance to `WAMR-2.4.6` and regenerate all `libiwasm.a` archives. The [upstream comparison](https://github.com/wasm-micro-runtime/wasm-micro-runtime/compare/25bd7eb63e828e4bd242cc9b38d260b4b31c6605...WAMR-2.4.6) places the pin before the fixes. Module loading, guest imports/allocator configuration, and shipped archive provenance still need tracing; no app-level RCE is claimed. |
| P1, conditional | WAMR feature-specific issues need separate classification | [GHSA-759c-wrgv-373r](https://github.com/wasm-micro-runtime/wasm-micro-runtime/security/advisories/GHSA-759c-wrgv-373r) requires access to a preopened directory containing device nodes; WASI is enabled but those preopens were not established. [GHSA-g6c4-rrg2-2r9g](https://github.com/wasm-micro-runtime/wasm-micro-runtime/security/advisories/GHSA-g6c4-rrg2-2r9g) requires WASI threads; this build explicitly disables both pthread and WASI-thread libraries. | Retain these distinctions when recording the `2.4.6` upgrade; do not describe every upstream issue as reachable. |
| P1, conditional build exposure | Kotlin Gradle plugin `2.3.21` and test-module `2.1.0` match CVE-2026-53914 | [GHSA-r937-wjx7-w2jp](https://github.com/advisories/GHSA-r937-wjx7-w2jp) identifies unsafe cache deserialization before `2.4.20`. The [JetBrains fix](https://github.com/JetBrains/kotlin/commit/bf51df665b458fda7c3eaf436c4d88dc119d7ec6) specifically filters KAPT incremental-cache classes. No KAPT application was found in the inspected Gradle sources, so active vulnerable deserialization was not established. This is a build-host issue. | Unify declarations on stable `2.4.21` after plugin compatibility checks. It is outside the affected range and within the published Gradle/AGP support matrix for the current versions. Do not force Kotlin `2.5.0` into Gradle `8.13`: its documented minimum is `8.14`. |
| P1 | OkHttp `5.4.0` misses a documented trust-store safeguard useful to AOSP/Huawei users | Live clients include `BotModuleManager.kt`, `JsBotRuntime.kt`, `BotFatherClient.kt`, and `UpdateHelper.java`. [OkHttp `5.5.1` changelog](https://github.com/square/okhttp/blob/parent-5.5.1/CHANGELOG.md) blocks eight compromised eMudhra intermediates. Upstream says Google Play Services already supplies the corresponding protection, while JVM/AOSP users need the library update. | **Deferred:** `5.5.1` Android AAR metadata requires compile SDK 37, above both consumers' 36. Retain `5.4.0` under the existing toolchain/API-24 constraint; the certificate safeguard remains pending. This is upstream release-note evidence, not an OSV match or proof that this app accepted a malicious certificate. |
| P1, security lifecycle | Downloadable GeckoView is pinned to `150.0.20260511200624`; current stable metadata reports `162.0.20261204170453` | `feature_geckoview/build.gradle:88`; `GeckoEngineProviderImpl.kt` constructs Gecko sessions and loads URLs. [Mozilla advisories](https://www.mozilla.org/en-US/security/known-vulnerabilities/firefox/) contain many fixes after 150, including [Android 158.0.2](https://www.mozilla.org/en-US/security/advisories/mfsa2026-116/) and [Firefox 162](https://www.mozilla.org/en-US/security/advisories/mfsa2026-136/). These do not prove that every Firefox product vulnerability affects this GeckoView artifact. | Refresh the module to a tested stable GeckoView release, map relevant engine advisories, and publish matching per-ABI module artifacts. Existing module hash/signature checks are valuable; they do not update an old engine. |
| P1, dependency correctness | Python runtime installer discards requirement constraints | `_rustgram_runner.py:413–502` extracts only a package name, fetches the latest PyPI project JSON, accepts a universal wheel, and recursively queues dependency names. It does not enforce version specifiers or `Requires-Python`; marker handling is partial, and the metadata SHA-256 is not checked before extraction. `pkg<next-major` can therefore install an incompatible latest release. | Resolve complete requirements for Python 3.11, verify the selected artifact hash, and record the solved requirements and artifact provenance alongside installed versions. Lock the bundled baseline separately. This is a source-confirmed correctness/provenance gap, not a finding that PyPI itself is compromised. |
| P2 | Tokio `1.54.1` has a compatible patch with runtime panic/waker fixes | [Tokio `1.54.2` release](https://github.com/tokio-rs/tokio/releases/tag/tokio-1.54.2) fixes caught panic payloads and panicking task/join/LocalSet wakers. The core uses a multithreaded runtime, tasks, channels, and TCP. The release profile aborts on panic, so not every unwinding-related change applies. | Target a lock-only `1.54.2` update. Treat it as runtime maintenance, not an identified RustSec vulnerability or a measured speed improvement. |
| P2 | Removable direct declaration: wallet `url = "=2.5.9"` | Full adapter `src/**/*.rs` search found no `url` reference. The lock still has `wallet-engine -> url`, so it remains transitive. Other adapter dependencies have direct consumers. | Remove the adapter declaration after a locked compile and TON Connect regression check; expect manifest simplification, not a binary-size reduction. |
| P2 | Avoidable feature/build-tool scope in core | UniFFI CLI is enabled on the main dependency, Tokio uses `full`, and rusqlite enables unused high-level `blob`/`backup` APIs. Source-specific candidates and caveats appear below. | Trim one feature family at a time; verify target-specific graphs and artifacts before claiming savings. |

## Rust core: direct inventory and actual use

Evidence: [manifest](../rustgram-core/Cargo.toml), [lock](../rustgram-core/Cargo.lock), and [source](../rustgram-core/src). “Stable” is crates.io `max_stable_version` on the audit date, queried at `https://crates.io/api/v1/crates/<crate>`. It is not a recommendation to upgrade every row.

| Direct crate / declared constraint | Locked | Current stable | Representative live consumer and decision |
| --- | --- | --- | --- |
| `uniffi 0.28`, `cli,tokio` | `0.28.3` | `0.33.0` | `lib.rs`, records/errors, callback interface in `runtime.rs`, and `bin/uniffi_bindgen.rs`. Keep; isolate CLI first, then benchmark a binding migration. |
| `jni 0.21`, defaults off | `0.21.1` | `0.22.4` | `jni_buffers.rs`, `jni_sqlite.rs`, image/audio/crypto JNI, and `tgnet/jni_bridge.rs`. Keep; broad API migration needs a concrete safety/performance case. |
| `tokio 1`, `full` | `1.54.1` | `1.54.2` | `runtime.rs`, `tgnet/connection.rs`, `tgnet/manager.rs`, `file_loader.rs`. Patch, then narrow features. |
| `rayon 1.10` | `1.12.0` | `1.12.0` | `media.rs`, `jni_utilities.rs`, `jni_ocr.rs`, `image_fx.rs`. Current; do not replace the parallel runtime without device evidence. |
| `rusqlite 0.44`, `bundled,blob,backup` | `0.44.0` | `0.44.0` | `storage.rs`, `vault.rs`, `plugin_vm.rs`; `jni_sqlite.rs` uses its bundled FFI. Current. High-level blob/backup features are candidates for removal. |
| `dashmap 6.0` | `6.2.1` | `6.2.1` | `controller.rs`, `storage.rs`, `file_loader.rs`, update and account maps. Current and live. |
| `moka 0.12`, `sync` | `0.12.16` | `0.12.16` | `storage.rs` and `presence_sync.rs` use synchronous caches. Current and live; no removal recommendation. |
| `bytes 1.7` | `1.12.2` | `1.12.2` | `tl_codec.rs` uses `BufMut`/`BytesMut`. Current and live. |
| `aes 0.8` | `0.8.4` | `0.9.4` | `mtproto.rs`, `jni_utilities.rs`, `tgnet/transport.rs`. Protocol crypto; hold until vector parity and backend benchmarks justify a cipher API migration. |
| `sha2 0.10` | `0.10.9` | `0.11.3` | `mtproto.rs`, `tgnet/handshake.rs`, `tgnet/tls_hello.rs`, `net_engine.rs`. Hold with the crypto cohort. |
| `sha1 0.10` | `0.10.7` | `0.11.0` | `tgnet/datacenter.rs`, `tgnet/handshake.rs`, `mtproto.rs`. Protocol-required hashing; an algorithm replacement would change protocol behavior. |
| `num-bigint 0.4` | `0.4.8` | `0.5.1` | `tgnet/handshake.rs`, `tgnet/datacenter.rs`, `tgnet/tls_hello.rs`. Live modular arithmetic; hold pending evidence. |
| `rand 0.8` | `0.8.8` | `0.10.5` | `tgnet/session.rs`, handshake/DC/manager random bytes; also deterministic tests. Keep cryptographic entropy semantics through any migration. |
| `ureq 2.10`, `tls,gzip` | `2.12.1` | `3.6.0` | Shared agent, capped response reads, and retry policy in `presence_sync.rs`; reused by profile presence. Live; bounded migration experiment only. |
| `flate2 1.0`, `zlib-rs`, defaults off | `1.1.11` | `1.1.11` | `media.rs`, `mtproto.rs`, `tgnet/mtproto_scheme.rs`; gzip and packed TL data. Current. Backend feature unification is documented below. |
| `thiserror 2.0` | `2.0.21` | `2.0.21` | `error.rs` derives the exported error. Current. Version 1 remains transitive through other crates. |
| `log 0.4` | `0.4.35` | `0.4.35` | Warnings in presence and TCP handling; logger initialization in `lib.rs`. Current. |
| `android_logger 0.15` | `0.15.1` | `0.15.1` | Android-only initialization in `lib.rs:141`. Keep; host-only analysis must account for conditional use. |

The highest recently checked crate MSRV in this direct set is already Rust **1.89** (`rusqlite 0.44.0`); `libsqlite3-sys 0.41.0` declares 1.88. Tokio's patch does not raise its existing 1.85 requirement. AES 0.9.4 declares 1.89, SHA2 0.11.3 declares 1.88, and JNI/ureq/Rand's listed new releases declare 1.85. Passing an MSRV check would still not establish API or Android compatibility. Core has no local toolchain pin; CI selects moving `stable`. Wallet's separate reviewed toolchain is 1.96.1.

crates.io reports SHA1's `newest_version` as `0.10.7` while `max_stable_version` is `0.11.0`; num-bigint similarly reports newest `0.4.8` versus highest stable `0.5.1`. Maintenance releases on an older line are not evidence that the major migration has already happened.

### Wallet adapter and existing mitigations

Evidence: [adapter manifest](../TMessagesProj/jni/gram-wallet/Cargo.toml), [lock](../TMessagesProj/jni/gram-wallet/Cargo.lock), [adapter source](../TMessagesProj/jni/gram-wallet/src), [build](../TMessagesProj/jni/prebuild/build_wallet_engine.sh), and [checked patch](../TMessagesProj/jni/prebuild/patches/wallet-engine-5c65e47-compatible-security.patch).

| Direct dependency | Locked | Current stable / review result |
| --- | --- | --- |
| Path `wallet-engine`, `ton-connect-core`, `ton` | `0.0.7`, `0.0.7`, `0.1.3` | Source comes from the pinned engine gitlink, including vendored TON; do not substitute crates.io releases for these path dependencies. |
| `async-trait =0.1.89` | `0.1.89` | `0.1.92`; live implementation in `ton_connect.rs`. No demonstrated benefit requiring a coordinated pin change. |
| `base64 =0.22.1` | `0.22.1` | `0.23.1`; live protocol encoding/decoding. Hold with engine pins. |
| `futures =0.3.31` | `0.3.31` | `0.3.34`; live `executor::block_on` calls. Hold unless a relevant fix is established. |
| `hex =0.4.3` | `0.4.3` | Current; used for TON Connect public-key output. |
| `serde =1.0.230`, derive | `1.0.230` | Current; typed TON Connect parameters. |
| `serde_json =1.0.157` | `1.0.157` | Current; event/parameter serialization. |
| `thiserror =2.0.17` | `2.0.17` | `2.0.21`; live error derives, upstream exact pin. No advisory match for the locked version. |
| `uniffi =0.32.0` | `0.32.0` | `0.33.0`; reexported engine scaffolding plus matching custom C++ generator. Change them together if migration is justified. |
| `url =2.5.9` | `2.5.9` | Current; no adapter source reference. Remove only the direct declaration, preserving engine constraints. |
| `zeroize =1.9.0` | `1.9.0` | `1.9.2`; `Zeroizing` protects live parameter/session material. Keep; evaluate patch rationale before disturbing the reviewed engine baseline. |

The wallet build already checks engine revision `5c65e47…`, the patch digest, and before/after hashes of reviewed manifests/locks. It applies compatible updates, uses `--locked`, forces Rust 1.96.1, builds **one combined adapter/engine archive**, namespaces the exception-personality symbol for coexistence with tlottie, regenerates matching C++ bindings, and emits source/binding/archive provenance. CI packages and verifies that provenance. These are existing controls, not recommendations to add a second wallet archive or to redo already completed patching. The absence of sidecars next to the checked-in archives still prevents confirming this checkout's archive inputs.

### Cargo advisory results

| Advisory | Locked package and path | Meaning and action |
| --- | --- | --- |
| [RUSTSEC-2026-0374](https://rustsec.org/advisories/RUSTSEC-2026-0374.html) | `basic-toml 0.1.10` in both locks; core `uniffi_bindgen -> askama -> askama_derive`, wallet's generator stack also reaches `askama_derive` | **Unmaintained**, not a disclosed memory-safety vulnerability. Keep an explicit owner/date if the project accepts the notice; isolate generators and seek an upstream Askama/UniFFI path that removes it. |
| [RUSTSEC-2025-0141](https://rustsec.org/advisories/RUSTSEC-2025-0141.html) | Core `bincode 1.3.3 <- uniffi_macros 0.28.3` | **Unmaintained**. This is proc-macro metadata use, not evidence of network-facing Bincode deserialization. Replacing the app's serialization format would not fix this path. |
| [RUSTSEC-2024-0436](https://rustsec.org/advisories/RUSTSEC-2024-0436.html) | Core `paste 1.0.15 <- uniffi_bindgen, uniffi_core` | **Unmaintained** macro crate. Removing CLI alone does not remove `uniffi_core`'s use. Prefer an upstream binding migration to a blind fork/patch override. |
| [RUSTSEC-2026-0543](https://rustsec.org/advisories/RUSTSEC-2026-0543.html) | Wallet `chrono 0.4.45 <- serde-aux 4.7.0 <- ton 0.1.3` | **Unmaintained**. Establish whether TON uses any date-specific serde helpers; remove/disable or migrate them upstream if feasible. Do not add `jiff`/`time` without changing the actual consumer. |
| [RUSTSEC-2026-0620](https://rustsec.org/advisories/RUSTSEC-2026-0620.html) | Wallet `curve25519-dalek 4.1.3`, reached by engine, `ed25519-dalek`, and `crypto_box` | **Vulnerability with backend prerequisite**. Only x86_64 AVX-512 is affected; serial, fiat, and AVX2 are unaffected. For `4.0.0–4.1.3`, the advisory requires nightly plus the relevant AVX-512 CPU. Android ARM64 has no exposure to that backend. Stable 1.96.1 is also the documented workaround for these versions on x86_64. Keep stable/backend constraints and crypto vectors; do not force incompatible `5.1.0` into the wallet merely to silence a version match. |

No additional vulnerability IDs were returned for the queried core/wallet registry coordinates or Worker lock. This conclusion is limited to those coordinates, the advisory data on the audit date, and the architecture/feature interpretation above.

## Android declarations and upstream release observations

The application library uses minSdk **24**, compile/target **36**, Java **17**, NDK **27.2.12479018**, and CMake **3.22.1**. Gecko/Python modules use minSdk **26**. The HockeyApp variant declares minSdk 23 and Java 8 despite depending on the main library; this needs variant-level build/manifest validation, not an assumption that it has a lower effective runtime floor.

The main dependency block is [TMessagesProj/build.gradle:73](../TMessagesProj/build.gradle). This table records the direct coordinates and selected release observations; BOM-managed values remain unresolved until a Gradle graph is captured. Short artifact names retain their group from the manifest. For release metadata, use [Google Maven](https://dl.google.com/dl/android/maven2/master-index.xml), [Maven Central](https://repo.maven.apache.org/maven2/), or [Mozilla's exact metadata](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview-omni/maven-metadata.xml); each artifact's canonical XML is `<repository>/<group path>/<artifact>/maven-metadata.xml`.

| Dependency/family | Declared | Stable release observation and decision |
| --- | --- | --- |
| Rhino | `1.7.15` | `1.9.3`; security patch candidate above. |
| Core KTX; palette KTX; EXIF | `1.18.0`; `1.1.0`; `1.4.2` | `1.19.1`; `1.1.0`; `1.4.2`. EXIF/CameraX alignment comment must be preserved through any camera change. |
| DynamicAnimation; interpolator; sharetarget | `1.0.0`; `1.0.0`; `1.2.0` | `1.1.0`; `1.0.0`; `1.2.0`. Manifest explicitly says DynamicAnimation updates break animation: retain until a demonstrated fix and visual regression evidence exist. |
| Biometric; WebKit | `1.4.0`; `1.17.0` | `1.4.0`; `1.18.0`. AndroidX WebKit is the integration library; it does not pin or update the system WebView engine. |
| Cast framework; MediaRouter | `22.3.1`; `1.8.1` | `23.0.0`; `1.9.0`. Keep an integrated cast migration behind a device playback/range-request regression gate. |
| ZXing core; nv-websocket-client | `3.5.4`; `2.14` | Both current in queried metadata. |
| Car app and app-projected | Both `1.7.0` | Stable `1.7.0`; newer metadata also advertises prereleases. |
| NanoHTTPD | `2.3.1` | Same release, published in 2016. Live `ChromecastFileServer.java`; age alone does not make it removable or establish a vulnerability. |
| Checker annotations, compile-only | `checker-qual 2.5.2`, `checker-compat-qual 2.5.0` | `4.5.0`, `2.5.6`; compile-only, not two Android HTTP/runtime implementations. |
| Play Services maps; auth; vision; wearable | `18.1.0`; `20.4.0`; `20.1.3`; `20.0.1` | `20.1.0`; `22.0.0`; `20.1.3`; `20.0.1`. Assess API deprecations and app feature use before major updates. |
| Play Services location; wallet | `21.4.0`; `19.1.0` | `21.4.0`; `20.0.0`. Payment/location flows need variant-specific validation. |
| Legacy mp4parser `com.googlecode.mp4parser:isoparser` | `1.0.6` | Same coordinate ends at `1.1.22`; maintained-family coordinate `org.mp4parser:isoparser` reports `1.9.56`. Imports are live in `MP4Builder`, `Track`, `Mp4Movie`, and AVC/HEVC parsing. Coordinate/API migration is substantial, not a drop-in version bump. |
| Stripe | `2.0.2` | `24.1.0`. `PaymentFormActivity.java` imports `Stripe`, `TokenCallback`, and the old tokenization API. Old support dependencies may be selected or transformed by Gradle; no full resolved graph was captured. Do not replace Telegram payment behavior with a new checkout flow solely because the SDK is old. |
| ML Kit language-id; Billing; Gson | `17.0.6`; `8.3.0`; `2.15.0` | `17.0.6`; `9.2.1`; `2.15.0`. Billing needs an explicit Play policy/API migration task if an upgrade is required. |
| OkHttp; coroutines core/android | `5.4.0`; both `1.11.0` | `5.5.1`; both `1.11.0`. OkHttp's safeguard is pending: its Android AAR requires compile SDK 37 while both consumers use 36. Retain `5.4.0`. |
| Jackson databind | `2.22.4` | `2.23.0` in the `com.fasterxml.jackson` coordinate. Live `ObjectMapper` use in `JsonBottomSheet.java`; no security match for the declared coordinate in this query. Do not replace it with another JSON library without output/size evidence. |
| Play review; reCAPTCHA; desugaring | `2.0.2`; `18.9.4`; `2.1.5` | All current in queried metadata. |
| Firebase BOM | `35.1.0` | `35.3.0`; manages analytics, Crashlytics, messaging, and PNV without explicit versions. Record selected versions before advisory conclusions or a BOM migration. |
| Firebase App Indexing | `20.0.0` | Same latest coordinate. No automatic removal based on unchanged metadata. |
| Gemini `generativeai` | `0.9.0` | Latest artifact is still `0.9.0`, but the [official SDK README declares it deprecated](https://github.com/google-gemini/generative-ai-android). Live `GeminiSDKImplementation.java` uses `GenerativeModelFutures`. Maintenance migration candidate below. |
| CameraX camera2/core/extensions/lifecycle/view/video | All `1.6.2` | All `1.7.0`; update as one cohort only for a relevant fix or measured benefit. |
| Subject segmentation; image labeling | `16.0.0-beta1`; `16.0.8` | Subject segmentation still has only the checked beta coordinate; image labeling current. Do not invent a stable segmentation upgrade. |
| Credentials and Play Services bridge | Both `1.6.0` | Current stable. The explicit pin prevents PNV from selecting older credentials; preserve the constraint. |
| Markwon core/strikethrough/tables/html/inline-parser/latex | All `4.6.2` | Current published coordinates. `ext-latex` excludes the external JLaTeXMath artifact in favor of the local fork. |
| JNA AAR | `5.19.1` | Current. Live generated `rustgram_core.kt` and explicit callback-thread initialization in `RustEventDispatcher.kt`; cannot remove while those consumers remain. |
| Project dependencies | `miniapp_contract`, `bot_contract`, Media3 modules, `jlatexmath` | Source projects, not versioned Maven selections. Media3 excludes `media3-container`/`media3-common` binaries globally; the fork and generated module graph must be inspected before changing these exclusions. |

Other manifest coverage:

| Configuration | Declared dependencies and implications |
| --- | --- |
| Root buildscript | AGP `8.13.2`, Google Services `4.5.0`, Huawei AGCP `1.9.1.301`, Crashlytics plugin `3.0.8`, Kotlin `2.3.21`, Chaquopy `17.2.0`, ProGuard dictionary generator marker `1.0.1`. Metadata reports AGP stable `9.5.3` alongside `9.6.0` alphas, Google Services `4.6.0`, AGCP `1.9.6.301`, Kotlin `2.5.0`; Crashlytics/Chaquopy are current. No evidence justifies a broad AGP 9 migration. The dictionary marker lookup on Maven Central returned 404; latest status remains unverified. |
| `buildSrc` | AGP `8.13.2`; Moshi/Moshi Kotlin `1.15.0` (current `1.15.2`); JavaParser `3.25.4` (current `3.28.2`); KotlinPoet `1.15.0` (current `2.4.0`); Gson `2.11.0` (current `2.15.0`). Imports in schema parsers/code generators and the Lottie metadata task confirm use. These execute on the build host. BuildSrc Gson versus app Gson is not proof of two packaged copies. |
| Main app / standalone / Huawei | Fragment KTX `1.9.0` (current `1.9.1`), Core KTX `1.18.0`, project dependency, and local `libs/libgsaverification-client.aar`. Main app also uses Play app-update `2.1.0` (current). Local AAR version, provenance, nested dependencies, and native contents were not established. |
| Huawei | Adds BOM-managed Firebase messaging and HMS push `6.5.0.300`, maps `6.6.0.300`, location `6.4.0.300`. Huawei metadata lists push `6.13.0.302`, maps `6.15.1.325`; the location endpoint returned only `6.0.0.302`, older than the pin, so it is insufficient to establish a latest upgrade target. |
| HockeyApp | Fragment `1.8.9`, Core `1.16.0`, local AAR, and BOM-managed Crashlytics. Gradle conflict selection must be inspected per variant; different declarations do not imply simultaneous duplicate classes. |
| AppTests | Kotlin plugin `2.1.0`; JUnit `4.13.2`; AndroidX JUnit `1.1.5`/runner `1.5.2` (current stable `1.3.0`/`1.7.0`); Kotlin test/test-junit `1.9.20`; fixture `1.2.0` (current). Tests/build classpaths are separate from production runtime. |
| Contracts / downloadable modules | Contract modules use Java 17 and add no external dependency block. Gecko adds its engine; Python uses Chaquopy plus the pip baseline below. Both are live optional runtimes. |

AGP 8.13's [documented requirements](https://developer.android.com/build/releases/past-releases/agp-8-13-0-release-notes) include Gradle 8.13 and JDK 17. The [Kotlin compatibility matrix](https://kotlinlang.org/docs/gradle-configure-project.html) supports KGP 2.4.20–2.4.21 with the current AGP/Gradle pair. The wrapper lacks `distributionSha256Sum`; adding Gradle's [published 8.13 checksum](https://services.gradle.org/distributions/gradle-8.13-bin.zip.sha256), `20f1b1176237254a6fc204d8434196fa11a4cfb387567519c61556e8710aed78`, is a small reproducibility patch independent of major tooling upgrades.

## Native pins, archives, and Android Bionic

Exact source identity comes from `git ls-tree -r HEAD` and [.gitmodules](../.gitmodules). Paths below are relative to `TMessagesProj/` unless shown otherwise. “Unknown” means no trustworthy release mapping was established, not that the dependency is obsolete or unused.

| Component/path | Gitlink commit | Release/provenance observation |
| --- | --- | --- |
| `jni/third_party/ffmpeg` | `8dca1586f468bfcbb78ae3ed618af1361d9f140a` | Pinned `RELEASE` says `8.1.3`; ARM64 generated header says `n8.1.3-27-g8dca1586f4-tg2`. There are two local FFmpeg patches. Stable 8.1 branch is now `8.1.4`; overall stable `9.1` is not a justified ABI migration. |
| `jni/third_party/libvpx` | `6df3ec34557879fff673706f4a1d9fbd0f3a6f0e` | Exact upstream `v1.17.0` tag; current stable tag observed. |
| `jni/third_party/dav1d` | `54706fc6bc0cdecab7e9593974a4039cc038fca7` | `1.5.4`; upstream `1.5.5` has AArch64 optimizations and allocation-error fixes. Its AVX-512 out-of-bounds-read fix is not an ARM64 finding. |
| `jni/third_party/openh264` | `652bdb7719f30b52b08e506645a7322ff1b2cc6f` | Header reports `2.6.0.2502`; stable `v2.7.0` includes parser/buffer fixes and AArch64 work. Rebuild the project's archive; upstream's 16 KB shared-binary change does not itself align this app's final `.so`. |
| `jni/third_party/xiph/opus` | `22244de5a79bd1d6d623c32e72bf1954b56235be` | Exact upstream `v1.6.1` tag. GitHub's latest *release object* still reports `v1.5.2`; the tag mapping prevents a false downgrade recommendation. |
| `jni/third_party/xiph/ogg` | `be05b13e98b048f0b5a0f5fa8ce514d56db5f822` | Pinned configure file reports `1.3.6`; compiled sources are listed directly in root JNI CMake. |
| `jni/third_party/xiph/opusfile` | `a55c164e9891a9326188b7d4d216ec9a88373739` | Version derived by upstream from Git/package metadata; exact release not established. Compiled sources are listed directly in JNI CMake. |
| `jni/third_party/boringssl` | `2b44a3701a4788e1ef866ddc7f143060a3d196c9` | Upstream commit dated 2025-04-16. Imported `libssl.a`/`libcrypto.a` are live. [Upstream incorporation guidance](https://github.com/google/boringssl/blob/2b44a3701a4788e1ef866ddc7f143060a3d196c9/INCORPORATING.md) calls for regular revision updates; snapshot tags are not supported maintenance branches. No complete commit-to-advisory analysis was performed. |
| `jni/third_party/wamr` | `25bd7eb63e828e4bd242cc9b38d260b4b31c6605` | `2.4.5`; concrete `2.4.6` security candidate above. |
| `jni/third_party/libyuv` | `28ce69c2744a6aafdb58564e7b884aec3f66be5f` | Chromium commit dated 2026-08-20; compiled from source. JNI CMake explicitly disables SME. No evidence warrants enabling newer ISA requirements. |
| `jni/third_party/absl` | `54fac219c4ef0bc379dfffb0b8098725d77ac81b` | Built from source as the WebRTC Abseil interface; release mapping unknown. |
| `jni/third_party/boost-regex` | `4cbcd3078e6ae10d05124379623a1bf03fcb9350` | Standalone Boost.Regex path used by Prisma build integration; release mapping unknown. |
| `jni/third_party/libprisma` | `94640c63c20eacdf70e37e23198d9ab53c802ebd` | Fork/revision dependency linked through Prisma; release mapping unknown. |
| `jni/td` | `022d60202e446ad1287b9fb68e687c8a0760788b` | Imported `libtde2e.a`/`libtdutils.a`; `build_tdlib.sh` builds those targets, not the complete TDLib database/browser-example graph. |
| `jni/tgcalls` | `545f5ae599f8282e1ae3f38aaff166d179d75703` | Linked calling stack; nested source/dependency review incomplete. |
| `jni/tlottie` | `685f17e348c613d4d62896f49fc01f6ec4e8f028` | Remote manifest version `0.1.0`. Project build uses `cpu,no-std,c-api`, defaults off, and `--locked`; no complete local lock was available for this audit. |
| `jni/wallet-engine` | `5c65e47cb8d68727c20d89382d0bc51292486b9a` | Engine `0.0.7` plus checked local patch; separate adapter lock audited. |
| `jni/twidget/twidget` | `4769d72c5c5a9bace3c7bd8b6308cb79bc150bab` | Widget source engine; linked as a separate isolated-process `.so` with selected client sources also compiled into the main library. |
| `jni/twidget/widget-sandbox` | `c498cefddefaba765282c9f3ab0b330f4bc990f6` | Sandbox revision; nested dependency/security review incomplete. |
| `lib/jlatexmath` | `919e50b2f6f64b04b712cdb13d558ff9ecf9c8ed` | Local fork supplies the excluded Markwon LaTeX dependency; nested graph unavailable. |
| Root `TMessagesProj_Modules/media` | `09b6c97c0d691c50cd4541e1573995d4066d6f5c` | Media3 source fork imported by `core_settings.gradle`; unavailable locally. Its FFmpeg extension and selected common/container modules need separate graph/provenance review. |

The prebuild directories contain 16 archives per ABI: FFmpeg's five libraries, BoringSSL's two, dav1d, iwasm, OpenH264, Opus, tde2e, tdutils, tlottie, libvpx, and wallet-engine. Root [JNI CMake](../TMessagesProj/jni/CMakeLists.txt) and [VoIP CMake](../TMessagesProj/jni/voip/CMakeLists.txt) import/link them; FFmpeg functions are consumed by `audio.c`, `gifvideo.cpp`, `ffmpeg_jni.cc`, and `webm_encoder.c`. Presence of a source revision or archive does not establish which object files survive section garbage collection or which features an app can reach.

Other native copies require care:

- `jni/sqlite/sqlite3.h` reports **3.39.3** and TDLib's SQLite header **3.31.0**. Core instead uses bundled `libsqlite3-sys 0.41.0`; its [upstream bundled header](https://github.com/rusqlite/rusqlite/blob/v0.44.0/libsqlite3-sys/sqlite3/sqlite3.h) reports SQLite **3.55.0**. The inspected root build does not compile the old `jni/sqlite/sqlite3.c`, and TD's script builds tde2e/tdutils rather than tddb. Do not label those old headers as the active database engine or delete them without a complete reference/build check. `jni_sqlite.rs` provides the live Telegram SQLite JNI symbols through rusqlite's FFI.
- Local libsrtp carries `LIBSRTP_VERSION` **2.2.0-pre**, while VoIP CMake compiles its sources. WebRTC and Breakpad are also source trees. A legacy version string does not account for forked changes; these need source-revision/SBOM review before assigning CVEs or replacing them.
- Rustls/ring for ureq, BoringSSL for the native stack, Android TLS for OkHttp, and Python's SSL runtime have different consumers and certificate behavior. Their coexistence is not sufficient evidence for consolidating TLS libraries.

Android's [Rust targets](https://doc.rust-lang.org/rustc/platform-support/android.html) include `aarch64-linux-android`; Android uses Bionic, so an `aarch64-unknown-linux-gnu` or Linux/glibc binary is not a substitute. Bundled SQLite, pure Rust compression, JNI, and the existing NDK native paths avoid a requirement to link desktop system libraries, but the audit did not compile them.

Core Gradle/CI invoke `cargo ndk ... build --release --locked` without an explicit Android platform in the inspected command; host minSdk is 24. Prebuild `common.sh` intentionally defaults to API 21, and wallet maps each ABI to the matching NDK compiler/API. Lower prebuild API is compatible with a higher app floor in principle. Make the core's target API explicit and record it, rather than inferring it from Gradle or assuming all tool defaults agree.

The final main native library already requests `max-page-size=16384` and `common-page-size=16384`; twidget requests 16 KB maximum page size. Those flags do not prove the alignment of separately produced `librustgram_core.so`, JNA's dispatch library, or downloaded Gecko/Python modules. Apply Android's [16 KB guidance](https://developer.android.com/guide/practices/page-sizes) to every packaged ELF and APK/AAB entry, including RELRO/runtime behavior, and exercise both 4 KB and 16 KB ARM64 devices. AGP version alone is insufficient.

## Duplicate dependencies and feature scope

| Observation | Proven path / interpretation | Recommended boundary |
| --- | --- | --- |
| Core `getrandom 0.2.17` and `0.4.3` | `rand_core`/ring versus UUID and other users. Wallet additionally has `0.3.4` through engine/TON Connect. | Different APIs and target backends; do not force one major version or infer identical RNG semantics. Inspect target trees before size claims. |
| Core `thiserror 1.0.69` and `2.0.21` | JNI, `cargo_metadata`, and `rsqlite-vfs` keep version 1; application directly uses version 2. | Proc-macro and host/runtime boundaries matter. Remove only through compatible parent changes. |
| Core `syn 2.0.119` / `3.0.10`, wallet `syn 2.0.119` / `3.0.3` | Proc-macro toolchain dependencies. | Mostly build-time work; lock duplication is not equal to APK duplication. |
| Core `hashbrown 0.14.5` / `0.17.2` | DashMap versus hashlink/rusqlite. | Both serve live containers. A map-library rewrite needs contention/allocation/device evidence. |
| `jni-sys 0.3.1` / `0.4.1` | `jni 0.21.1 -> jni-sys 0.3.1 -> jni-sys 0.4.1`. | Compatibility forwarding path, not proof of two JNI engines. |
| `webpki-roots 0.26.11` / `1.0.12` | ureq 2 depends on 0.26, which itself reaches 1.x. | Check the compatibility wrapper/data path before asserting duplicated certificate stores. |
| Windows-target packages and other foreign targets | Locks record packages beyond ARM64 Android; core has multiple Windows sys/target/link versions. | Filter by `aarch64-linux-android`, and separate build/proc-macro dependencies from runtime dependencies. |
| Both flate2 backends appear | Core explicitly selects `zlib-rs`; ureq 2's [Cargo manifest](https://github.com/algesten/ureq/blob/2.12.1/Cargo.toml) enables its flate2 dependency's defaults, adding miniz/crc32. [flate2 documents backend priority](https://docs.rs/flate2/1.1.11/flate2/): zlib-rs takes priority over miniz when both are enabled. | This is feature unification, not evidence that application calls decompress twice or use the slower backend. Avoid a private ureq fork solely to remove a lock entry; prove retained-code/build savings first. |
| UniFFI `cli` on normal core dependency | Brings generator/Clap/Askama graph into ordinary target compilation. The Android cargo command does not specify `--lib`, and a bin is declared in the same package. | Gate the binary and CLI dependencies behind a nondefault feature, explicitly build the Android library, and enable the feature only for host generation. |
| UniFFI `tokio` feature | Upstream 0.28.3 requires explicit `#[uniffi::export(async_runtime = "tokio")]` opt-in. No such use was found; inspected exports are synchronous and internal async work uses the app runtime. | Candidate to remove from UniFFI after generation/ABI checks; keep the direct Tokio dependency. |
| Tokio `full` | Live code needs runtime, TCP, async I/O helpers, channels/tasks, time, and macros (`select!`, tests). No direct `tokio::fs`, process, signal, or stdio use was found. | Trial `rt-multi-thread,net,io-util,sync,time,macros`; retain anything required by a verified transitive feature path. Standard-library filesystem/process calls do not require Tokio's corresponding features. |
| rusqlite `blob,backup` | No `blob_open`, high-level `rusqlite::blob`, or backup API use found. JNI raw BLOB binding/column access does not require the high-level incremental-BLOB feature. | Remove just these two features in a bounded patch. Keep `bundled` and the existing cache/default behavior unless separately investigated. |

A practical UniFFI split is a `bindgen-cli` feature enabling `uniffi/cli` and `uniffi/cargo-metadata`, `required-features = ["bindgen-cli"]` on the binary, and a runtime UniFFI dependency with defaults/CLI disabled. Adjust the Android command to `build --release --locked --lib` and the host generator command to pass `--features bindgen-cli`. Feature unification within one Cargo invocation still applies. The lock may retain generator packages; success is their absence from the normal Android compilation path, unchanged bindings/ABI, and measured build/artifact effects. Bincode/paste remain through core macros/runtime until their parent changes.

## Worker and Python dependency boundaries

### Cloudflare Worker

Evidence: [package manifest](../cloudflare-worker/package.json), [lock](../cloudflare-worker/package-lock.json), [TypeScript configuration](../cloudflare-worker/tsconfig.json), and [runtime source](../cloudflare-worker/src/index.ts).

| Dependency | Locked | Current npm `latest` | Assessment |
| --- | --- | --- | --- |
| Direct `@cloudflare/workers-types` | `4.20260702.1` | `5.20261210.1` | tsconfig explicitly loads the root package. Wrangler/Miniflare each have nested `5.20261208.1` entries; they are not all ambient packages loaded into this project's compilation. |
| Direct TypeScript | `5.9.3` | `7.0.2` | Major/compiler migration is optional. Registry metadata alone does not establish compatibility, correctness, or Android tool support. |
| Direct Wrangler | `4.173.1` | `4.173.1` | Current; Node requirement `>=22.19.0` is already declared by the project. |
| Transitive Miniflare / workerd | `5.20261208.1` / `1.20261208.1` | `5.20261208.1` / `1.20261210.1` | Tooling runtime; use parent-supported updates, not independent forced overrides. |
| Transitive esbuild / sharp / undici | `0.28.2` / `0.35.5` / `8.13.1` | `0.28.2` / `0.35.6` / `8.14.1` | No advisory match returned for locked coordinates. Patch availability is not evidence that a manual override benefits the Worker. |

The only external module import observed in Worker source is `DurableObject` from `cloudflare:workers`. The npm graph is development/deployment tooling; it is not automatically shipped inside the Worker bundle or Android APK. Optional binary entries for multiple OS/CPU combinations are not multiple runtime copies.

Wrangler [officially supports](https://developers.cloudflare.com/workers/wrangler/install-and-update/) macOS, Windows, and specified Linux/glibc environments. workerd's npm binaries cover those platforms, including Linux ARM64, but not Android/Bionic. esbuild has an Android ARM64 optional package; that does not make the complete Wrangler/workerd/sharp stack supported in Termux. Run install/type-generation/bundle validation on supported CI; do not install a glibc binary on Bionic to satisfy a nominal ARM64 match.

Cloudflare [recommends `wrangler types`](https://developers.cloudflare.com/workers/languages/typescript/) to match compatibility date, flags, and bindings. Generate and consume those types for the existing **2025-03-01** compatibility date, then remove the redundant direct workers-types dependency if no consumers remain. Version 5 exposes the latest types, so merely upgrading the ambient package can describe APIs unavailable under the deployed compatibility date. Do not change that date or deploy during a types cleanup. Validate both Durable Object classes and the existing SQLite migrations in local supported workerd before accepting runtime changes.

### Python runtime and build scripts

`feature_bot_python/build.gradle:85–91` chooses Python 3.11 and unversioned `certifi`, `requests`, `httpx`, `pyTelegramBotAPI`, and `python-telegram-bot`. `PythonBotRuntimeProviderImpl.kt` and `_rustgram_runner.py` load this runtime; certifi has an explicit import, and Telegram/HTTP package aliases support bot scripts. Static absence of one user's bot imports would not justify removing the bundled APIs.

| Unpinned bundled package | PyPI current release | Declared Python support / wheel observation |
| --- | --- | --- |
| certifi | `2026.11.20` | `>=3.7`; universal wheel |
| requests | `2.34.2` | `>=3.10`; universal wheel |
| httpx | `0.29.0` | `>=3.10`; universal wheel |
| pyTelegramBotAPI | `4.38.0` | `>=3.11`; universal wheel |
| python-telegram-bot | `22.8` | `>=3.10`; universal wheel |

These are [PyPI JSON](https://pypi.org/pypi/requests/json) observations, not installed versions or a solved compatible environment. No installed dependency inventory was available, so no complete Python advisory conclusion is possible. The installer already returns selected names/versions, and `pip_list_packages()` lists installed `.dist-info` entries; those provide useful inventory but do not establish a compatible resolution or verified artifact provenance. A universal top-level wheel does not prove every transitive dependency is universal or available from Chaquopy for Android. Produce a Python-3.11/ABI-compatible lock with artifact hashes, record Chaquopy/Python patch versions and resolved transitive packages in the module, and audit that graph. Keep a separate, reproducible record for user-installed bot packages.

The Huawei and standalone release scripts also have unpinned `kurigram` and `tgcrypto`; these run on the release host. Emoji tooling pins NumPy `2.3.5`, SciPy `1.17.0`, and Pillow `12.3.0`, but no complete transitive lock was found there. Keep host scientific/native wheels separate from the on-device pure-Python installer; do not assume manylinux/tgcrypto wheels can run on Bionic.

## Concrete patch queue and acceptance gates

This queue originated with the initial audit. The amendment below records the bounded follow-up; the remaining items are proposals. Security fixes are accepted on correctness and remediation evidence; optimization-only migrations additionally need a measured benefit. Use the same pinned compiler/NDK, device, datasets, release flags, warmup, and sample protocol for before/after comparisons. Record confidence/variance and raw results; proposed thresholds are review gates, not measured outcomes from this audit.

| Patch | Scope and concrete tasks | Acceptance criteria |
| --- | --- | --- |
| 1. Rhino security update, blocked at API 24 | Resolve the upstream API-26 requirement before promoting `org.mozilla:rhino:1.9.3`. Retain interpreted mode and the current production declaration meanwhile. Review trust assumptions separately. | CI host fixtures cover benign ES6, CommonJS scope, Java bridge, callbacks, and ordinary exception recovery on baseline/candidate jars. Promotion additionally requires a reviewed API-24 compatibility solution or an explicit platform decision, then actual release D8/R8/ART validation and bot lifecycle/HTTP checks. A host pass does not establish Android compatibility or script isolation. |
| 2. WAMR security update plus provenance | Move gitlink to `WAMR-2.4.6`; regenerate all four ABI archives from the current interpreter/AOT/WASI configuration; record source SHA, flags, compiler/API, and archive hashes. Trace the actual module loader and allowed imports. | Link and exercise the calling/Wasm consumer on ARM64 with valid control guests and normal error propagation. Validate interpreter/AOT when actually shipped. Keep disabled-thread advisories classified separately. Verify that the packaged binary uses the rebuilt artifact. This bounded follow-up adds no vulnerability payload or offensive reproduction fixture. |
| 3. OkHttp security maintenance, deferred at compile SDK 36 | Retain `5.4.0`; `5.5.1` requires compile SDK 37. Add checksum-pinned Android AAR metadata gates alongside JVM `5.4.0` / Okio `3.17.0` fixtures. The eMudhra safeguard remains pending a compatible remediation or separately authorized SDK/toolchain work. | Production AAR `minCompileSdk <= compileSdk` for both consumers; negative candidate explicitly records `37 > 36` and stays unpromoted. CI still needs to execute ordinary HTTPS/trust/hostname/redirect/cancel fixtures and the release build. Any later security update also needs resolved per-variant graphs and Google/non-Google Android validation. |
| 4. Build plugin/advisory hygiene | Unify root/test Kotlin on `2.4.21`; align test libraries if required; keep AGP/Gradle compatible. Add wrapper distribution checksum. Inventory KAPT/cache consumers and trust boundaries. | Root/buildSrc and all included variant/plugin configurations succeed on JDK 17/Gradle 8.13; generated scheme/Lottie assets are equivalent; clean and incremental builds agree. Re-query selected plugin coordinates. If KAPT is used, the upstream poisoned-cache regression rejects objects without deserializing them. |
| 5. GeckoView release cadence | Select/test current stable `162.0.20261204170453` or a later verified stable at implementation time; review relevant security fixes/API changes; rebuild downloadable modules and their signed/hash metadata. | Install/update per ABI; verify loader/provider linkage, Mini App navigation, JS bridge, media/file permissions, keyboard/back handling, and session persistence on API 26/current Android. Failed integrity checks fail closed. Inspect 16 KB ELF/ZIP alignment; publish only matching artifacts after normal release approval. |
| 6. Python resolution/provenance | Lock the bundled Python-3.11 graph; make runtime installation preserve specifiers, extras, markers, `Requires-Python`, and wheel compatibility; verify hashes before extraction and persist resolved records. | A `<next-major` spec never installs that major; incompatible Python releases/unsupported native wheels are rejected; conflicting transitive requirements fail clearly; supported requests/httpx/Telegram smoke bots import and run. A hash mismatch extracts nothing. Repeating the same lock produces the same installed versions on supported Android ABIs. |
| 7. Small Rust maintenance | Update Tokio alone to `1.54.2`; remove adapter's unused direct `url` declaration as a separate bounded change. | Minimal reviewed lock diff; core TCP/reconnect/cancel/channel tests and wallet TON Connect serialization/signing vectors pass under their respective toolchains. `url` remains locked through engine. No claim of APK savings from that declaration removal. |
| 8. Core feature isolation | Gate UniFFI CLI/host metadata; use `--lib` for Android; remove unused UniFFI Tokio integration, narrow Tokio features, then remove rusqlite blob/backup in separate diffs. | Generate identical ABI/binding contracts for the same UniFFI version; core and host generator compile independently; run existing buffer/PCM/SQLite JNI checks and network/file-loader regressions. Target-specific dependency/feature output shows the intended removed paths. Record clean build time, stripped `.so`, and APK sizes; accept cleanup if behavior is unchanged and build/artifact results do not regress. |
| 9. Worker type scope | Generate compatibility-date/binding-specific types using pinned Wrangler on supported CI; replace tsconfig's root ambient type selection; remove direct workers-types if unused. Keep TypeScript major/deployed date separate. | `npm ci`, typecheck, and a Wrangler dry-run bundle succeed on supported CI. Generated binding types include `PET_ROOM`/`USER_STATE`; both Durable Object classes and existing SQLite migrations work locally. No deployment or remote Durable Object migration is part of the cleanup. |
| 10. Native patch cohorts | Review FFmpeg `8.1.4`, dav1d `1.5.5`, OpenH264 `2.7.0`, and a reviewed BoringSSL revision separately. Verify whether current source pin/local patches already contain each relevant fix. Rebuild matching headers/archives. | Media corpus covers H.264/H.265/AV1/VP8/VP9, GIF, Opus/AAC, truncated/malformed inputs, odd dimensions/strides, seek, and calling. Preserve both local FFmpeg fixes or prove upstream equivalents; patch conflicts fail closed. Sanitized host checks support correctness; ARM64 device decode/call tests establish platform behavior. No new ISA requirement; final packaged library alignment passes. |
| 11. Binding/JNI migration experiment | Prototype core UniFFI `0.33.0` with matching generated Kotlin/config; separately prototype JNI `0.22.4` where a specific exception/thread-safety improvement applies. Leave wallet's custom C++ generator cohort separate. | Benchmark a no-op/primitive call, record/list conversion, callback delivery, and an existing hot direct-buffer JNI path. Record allocations, p50/p95, attach/detach behavior, exception semantics, cancellation, and native size. An optimization claim needs a repeatable improvement beyond noise (proposed gate: at least 10% lower boundary cost/allocations for the targeted path), no functional regression, and no material p95 device regression. |

Useful existing validation entry points include `Tools/tests/buffer_jni.ps1`, `pcm_direct_jni.ps1`, `sqlite_jni.ps1`, `android_smoke.ps1`, and the Rust networking/crypto tests. Their presence is not evidence that they were executed or that their current coverage satisfies every gate above. In particular, host microbenchmarks do not establish device latency, frame time, battery cost, or UI responsiveness.

### Migrations with a specific benefit hypothesis

**UniFFI 0.33.0** has stronger evidence than a generic version gap: its [changelog](https://github.com/mozilla/uniffi-rs/blob/v0.33.0/CHANGELOG.md) removes per-call JNA `Structure` allocation on successful Kotlin calls and adds synchronous mutable-buffer borrowing. Those can benefit existing frequent bindings, but the direct JNI buffer paths already avoid some copy costs. The new JNI Kotlin generator is explicitly experimental. First compare the stable generator, then evaluate that backend independently. Review the renamed `java_8_compatible` setting for API 24–27, global config changes since 0.32, and binding/contract checks. JNA also has an explicit callback-thread consumer; do not remove it merely because an experimental generator avoids JNA.

**JNI 0.22.4** includes new thread/reference APIs, SIMD modified-UTF8 handling, and exception-preservation changes, documented in its [changelog](https://github.com/jni-rs/jni-rs/blob/v0.22.4/CHANGELOG.md). These justify a focused prototype around an affected JNI path. They do not prove that 0.21.1 is vulnerable to every 0.22.x bug fixed during the new API's rollout, or that rewriting all JNI entry points improves frame time.

**ureq 3.6.0** documents connection reuse, connection/TLS timeout budgets, and decoded-response limits in its [changelog](https://github.com/algesten/ureq/blob/3.6.0/CHANGELOG.md). `presence_sync.rs` already shares an agent, caps reads, and retries selected errors. Port those semantics explicitly and test slow connect/TLS/read, gzip expansion, redirects, partial bodies, and retry status behavior. Version 3.6 defaults to aws-lc-rs instead of the current ring provider, which changes native build inputs and size; measure/select the provider deliberately. The cookie security note in ureq's changelog does not establish exposure in the current lock, which has no cookie feature path. Replacing ureq with reqwest or replacing both HTTP stacks has no demonstrated benefit here.

**Gemini SDK replacement** has a maintenance justification because upstream has stopped changes. RustGram currently obtains a user-configured API key/model in `GeminiSDKImplementation.java`; Firebase AI Logic's [setup](https://firebase.google.com/docs/ai-logic/get-started) requires a Firebase project and service configuration. Compare a supported provider SDK with a small adapter using the existing OkHttp client and documented Gemini REST contract. Preserve user keys/model choices, generation/safety options, error mapping, response text, and cancellation; do not silently substitute Firebase credentials or product behavior. Accept only after parity checks and a complete transitive graph/size comparison.

**Media patches** have concrete correctness/performance reasons to investigate. [FFmpeg 8.1.4](https://github.com/FFmpeg/FFmpeg/blob/n8.1.4/Changelog) includes EXIF bounds, H.264, MOV, and scaling fixes; the build enables relevant media paths but many upstream codecs/filters are disabled. [dav1d 1.5.5](https://code.videolan.org/videolan/dav1d/-/raw/1.5.5/NEWS) includes AArch64 CDEF/edge work; [OpenH264 2.7.0](https://github.com/cisco/openh264/releases/tag/v2.7.0) includes buffer/parser hardening and AArch64 NEON work. Prove retained-fix differences and device benefits for enabled paths. Proposed performance gate: no more than 5% p95 decode/call latency regression outside measurement noise; any claimed gain must exceed run-to-run variance. Security/correctness improvements may justify a measured cost with explicit review.

**Crypto, map/cache, Stripe, mp4parser, NanoHTTPD, and general JSON-library replacements** remain conditional. Newer versions or fewer lock entries are insufficient evidence. Crypto requires byte-for-byte protocol/known-answer vectors and entropy/backend review; cache/map replacements require contention/memory measurements; payment changes require tokenization and Telegram server-contract parity in a test environment; MP4 changes require mux/demux corpus parity; cast-server replacement requires range/seek/disconnect parity. No whole-library replacement in these groups is justified by this audit alone.

## Coverage still required for a release-level dependency attestation

Capture resolved Gradle runtime/build/test graphs per shipped variant, including Firebase BOM selections and local AAR contents; enumerate downloaded module Python/native artifacts; initialize or otherwise read all nested source/locks at the pinned gitlinks; and match each packaged native archive/ELF to reviewed provenance. Extend the existing wallet provenance pattern to the other archives rather than treating source pin updates as shipped fixes.

TDLib's `example/web/tdweb/package-lock.json` contains **833 entries including its root**. It is an example browser/npm project, not referenced by the inspected Android native build script, and was excluded from the 525-coordinate runtime/tooling query. It needs its own audit if maintained, built, or published. The same boundary applies to missing wallet custom bindgen locks, tlottie/media/jlatexmath nested graphs, release-host Python environments, vendored WebRTC/libsrtp/Breakpad changes, and dynamically installed bot packages.

After a proposed patch is implemented on its supported build host, refresh advisory queries against the **selected** graphs and archive revisions, run the relevant functional/security checks, and record device results. This report establishes candidates and their evidence; it does not attest that an existing APK contains the intended patched sources or has passed those checks.

## Bounded maintenance amendment — 2026-12-13

The edits below are prepared for CI review. **No JVM fixture, app/Rust/native compilation, release shrinking, APK build, or device check has been executed locally.** Local validation is limited to Python AST parsing, Bash syntax, scoped diff/whitespace checks, and read-only release/source/JAR/AAR metadata inspection. The OkHttp correction owns only its dependency declaration, compatibility fixture, and this report; workflow/WAMR integration remains parent-owned as recorded in the handoff below.

| Item | Implemented in this checkout | Verification and remaining gate |
| --- | --- | --- |
| OkHttp | [Main declaration](../TMessagesProj/build.gradle) retains `5.4.0`; the earlier `5.5.1` bump is withdrawn. The fixture uses JVM `5.4.0` / Okio `3.17.0` and verifies checksum-pinned Android AAR metadata against `TMessagesProj` and `TMessagesProj_App`. | Independent downloads confirm production `minCompileSdk=36` and negative-candidate `5.5.1` `minCompileSdk=37`, above both consumers' 36. The 5.5.1 certificate safeguard is **not implemented**. CI fixture execution, resolved Android graphs, release shrinking, and Android trust-provider checks remain outstanding. |
| Rhino | Production stays at `1.7.15`; [new fixture](../Tools/tests/android_dependency_compat.py) includes both that baseline and checksum-pinned `1.9.3` as a **host-only candidate**. | The requested production upgrade is **not implemented** because the application supports API 24 while upstream requires API 26. Existing advisory exposure is not claimed to be remediated. |
| WAMR source | The actual gitlink is `TMessagesProj/jni/third_party/wamr`, as configured in [.gitmodules](../.gitmodules). Its index entry advances from `25bd7eb63e828e4bd242cc9b38d260b4b31c6605` to `0fa421193212b3fb45c7f59ec53662cc2851fcc7` (`WAMR-2.4.6`). | The local source directory is empty. This is an authorized index-only gitlink update, without fetching a source checkout or modifying an archive. The old/new identities were recorded before updating the index. |
| WAMR recipe | [Build script](../TMessagesProj/jni/prebuild/build_wamr.sh) requires the exact clean source revision, isolates CMake trees by source/recipe/ABI, passes the shared reproducibility flags explicitly, and writes per-ABI finalized-archive provenance. | Bash syntax was checked. CI must initialize the new source pin, rebuild before linking, and verify/cache/package the evidence on both hits and misses. The checked-in archives remain unverified and unchanged. |

### Compatibility evidence and fixture boundary

Rhino's [1.9.3 Android integration README](https://github.com/mozilla/rhino/blob/Rhino1_9_3_Release/it-android/README.md) states **minSdk 26** and interpreted mode only; its [Android build file](https://github.com/mozilla/rhino/blob/Rhino1_9_3_Release/it-android/build.gradle) sets 26. [SlotMapOwner.java](https://github.com/mozilla/rhino/blob/Rhino1_9_3_Release/rhino/src/main/java/org/mozilla/javascript/SlotMapOwner.java) uses `VarHandle.compareAndExchange` and documents the restriction on dexing below API 26. The inspected R8 8.13.19 VarHandle desugaring code does not establish support for that operation under the current configuration. Java 17 compilation and `desugar_jdk_libs:2.1.5` alone are insufficient evidence to override upstream's floor. The actual 1.9.3 JAR has Java-11 base classes (major 55), and the interpreted-mode setter still exists; neither observation removes the Android blocker. No minSdk, Kotlin, Gecko, Cargo, or Python API2 retention change is part of this amendment.

Parent review identified the omitted OkHttp Android build constraint: `META-INF/com/android/build/gradle/aar-metadata.properties` inside the **5.5.1 Android AAR** declares `minCompileSdk=37`. Both [TMessagesProj](../TMessagesProj/build.gradle) and its [application consumer](../TMessagesProj_App/build.gradle) compile against 36. Independent Maven downloads reproduced those exact bytes and confirmed `5.4.0` declares `minCompileSdk=36`. Both AAR manifests declare runtime minSdk 21; that runtime floor and Java-8 class versions do not establish compile SDK compatibility. The earlier inference that 5.5.1 was a bounded compatible update was incomplete. The production declaration therefore returns to **5.4.0**, preserving API 24, compile SDK 36, and the existing toolchain. The eight-intermediate eMudhra distrust safeguard remains pending; the loopback trust fixture does not provide that missing safeguard.

The [5.4.0 JVM POM](https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp-jvm/5.4.0/okhttp-jvm-5.4.0.pom) selects Okio JVM `3.17.0` and Kotlin `2.1.21`. Its Android module metadata additionally requires Kotlin `2.2.21`, AndroidX annotation `1.10.0`, and startup-runtime `1.2.0`. The fixture keeps the project's existing Kotlin stdlib `2.3.21`; this is not a resolved Android graph. Independent read-only artifact downloads confirmed these fixture pins:

| Maven artifact | SHA-256 | Inspected role |
| --- | --- | --- |
| `com.squareup.okhttp3:okhttp-jvm:5.4.0` JAR | `b15e605ca0a4b12c62ea7f657dad413c236c947e875854767349cdbe20df473c` | Retained production JVM fixture |
| `com.squareup.okio:okio-jvm:3.17.0` JAR | `3b13dcc3e1573047c2d507fc4f7fcb0bb0cbcd9d395da21d20e09406e2cd6a73` | Matching 5.4.0 JVM POM dependency |
| `com.squareup.okhttp3:okhttp-android:5.4.0` AAR | `0e9cbf6c7c373a5f0b0cde7f773185eb69b485faa19f76bcfab3310badbda901` | Production `minCompileSdk=36` |
| `com.squareup.okhttp3:okhttp-android:5.5.1` AAR | `ce00fd7751cf7e4f28ba73a0287b3cc0c62b8b83f038e428592eeef189513ee1` | Metadata-only negative candidate, `37 > 36`; unpromoted |

`python3 Tools/tests/android_dependency_compat.py` requires `CI=true`, Python's standard library, and JDK 17 `java`, `javac`, and `keytool`. It downloads six SHA-256-pinned Maven JARs and two AARs into a temporary directory, checks JAR base class versions, and reads AAR metadata before compiling a small Java fixture. The production AAR must satisfy `minCompileSdk <= compileSdk` for **each** consumer. The negative candidate must explicitly establish `37 > 36` for both, and no 5.5.1 code enters the JVM classpath or production declaration. Declaration/configuration drift fails for review, and temporary files are cleaned up afterwards. The updated fixture has not been executed locally or in CI by this correction; only static syntax/diff review and read-only artifact inspection were performed. Its coverage is deliberately limited:

- Rhino: interpreted ES6, JSON/Unicode, in-memory CommonJS scope, `Context.javaToJS`, queued `Function.call`, ordinary Java/JavaScript exceptions, callback recovery, and balanced `Context.exit`. The same compiled benign boundary runs against retained `1.7.15` and candidate `1.9.3`; it does not compile the production Kotlin runtime.
- OkHttp **5.4.0 / Okio 3.17.0**: public synchronous/asynchronous request APIs, POST, redirect, cancellation, default-trust rejection, explicit fixture-certificate trust success, and hostname-mismatch rejection. A temporary JDK HTTPS server binds only to loopback, uses a disposable certificate with SAN `127.0.0.1`, and keeps standard certificate/hostname validation. The HTTP checks run on the retained production Rhino classpath. There are no public TLS targets, permissive trust/hostname overrides, live bots, messages, credentials, user scripts, or vulnerability payloads.

The loopback certificate test checks ordinary trust behavior; it does not reproduce the compromised eMudhra chain or establish Android provider behavior. All fixture subprocesses and HTTP calls have timeouts. Success in host CI must still be followed by the normal Android release build/shrinker and API-24/current-Android checks on Google and non-Google configurations. Production Rhino promotion remains blocked at API 24 even if its host candidate passes. OkHttp 5.5.1 promotion remains blocked at compile SDK 36; retaining 5.4.0 leaves its documented security safeguard pending.

### WAMR source and archive identity

The [official tag API](https://api.github.com/repos/wasm-micro-runtime/wasm-micro-runtime/git/ref/tags/WAMR-2.4.6) returns a lightweight commit tag pointing directly to `0fa421193212b3fb45c7f59ec53662cc2851fcc7`. The [release](https://github.com/wasm-micro-runtime/wasm-micro-runtime/releases/tag/WAMR-2.4.6) agrees, and [version.cmake at that commit](https://github.com/wasm-micro-runtime/wasm-micro-runtime/blob/0fa421193212b3fb45c7f59ec53662cc2851fcc7/build-scripts/version.cmake) reports 2.4.6. This replaces the baseline 2.4.5 source pin, not the contents of existing `libiwasm.a` files.

The recipe preserves interpreter, fast interpreter, AOT, built-in libc, and WASI; JIT, fast JIT, pthread, and WASI threads remain disabled. It rejects a parent-repository fallback, another HEAD, or dirty/untracked source files. Source overrides meet the same revision/cleanliness requirements. Build directories include the source SHA and a digest of the source tree, recipe/common scripts, NDK metadata, finalization tools, tool versions, API, flags, deterministic-build environment, and feature options. Existing build trees are retained. The shared path mappings cover the normal JNI source tree; an external `WAMR_SOURCE_DIR` needs suitable additional caller path mappings before claiming path-independent output.

After copying and finalizing the archive, the script writes `libiwasm.a.provenance.txt` with source/recipe/script identities, ABI/WAMR target, API, NDK/tool details, build options, flags, and the **finalized archive's SHA-256**. It removes an older sidecar before replacing an archive and publishes the new sidecar only after finalization succeeds. Provenance records build inputs and outputs; neither it nor the gitlink proves runtime behavior in a packaged APK.

### Maintenance-owner workflow handoff

The parent has integrated the following handoff into
[the workflow](../.github/workflows/build_rustgram.yml), with provenance parsing
in [verify_wamr.py](../Tools/ci/verify_wamr.py). The workflow also rebuilds and
checks x86/x86_64 archives in separate jobs, so all four supported archive ABIs
have a CI gate. Only the ARM outputs enter the current release APKs. These are
configured checks; passing execution and artifact identities must be recorded
before describing the maintenance as verified. The original owner handoff
below documents the intended contracts and was source-only when returned.

1. In `verify`, after `actions/setup-java@v5` selects Java 17, add:

   ```yaml
       - name: Verify Rhino and OkHttp host compatibility boundaries
         run: python3 Tools/tests/android_dependency_compat.py
   ```

2. In `warm-ndk`, change only the native-output cache generation from `ndk-so-v2` to `ndk-so-v3`, retaining its existing NDK/CMake/ABI/file hashes and `steps.native-tree.outputs.digest` suffix. That existing tree digest includes native gitlinks; the generation bump prevents reuse of caches produced before WAMR rebuilding/provenance existed. Keep the cache path `prebuilt-ndk/${{ matrix.abi }}` and do not add a fallback to v2.

3. After `Install Android NDK, CMake and ccache`, and before `Compile native C/C++ for ABI`, add this **cache-miss-only** step. The existing cache-miss submodule initialization must check out the new committed gitlink first. Explicit SDK tool paths keep this recipe aligned with the native cache's CMake version; API 21 preserves `common.sh`'s native baseline.

   ```yaml
       - name: Rebuild pinned WAMR before native linking
         if: steps.ndk-so-cache.outputs.cache-hit != 'true'
         env:
           ABIS: ${{ matrix.abi }}
           API: '21'
           JOBS: '4'
         run: |
           CMAKE_BIN="${ANDROID_HOME}/cmake/3.22.1/bin/cmake" \
           NINJA_BIN="${ANDROID_HOME}/cmake/3.22.1/bin/ninja" \
             bash TMessagesProj/jni/prebuild/build_wamr.sh
   ```

4. After `Compile native C/C++ for ABI` has copied and stripped its final `.so` files, add this step. Caching the small WAMR archive as evidence lets a cache hit verify its sidecar's archive hash without relying on an absent source checkout or NDK.

   ```yaml
       - name: Record WAMR inputs and native output hashes
         if: steps.ndk-so-cache.outputs.cache-hit != 'true'
         env:
           ABI: ${{ matrix.abi }}
         run: |
           out="prebuilt-ndk/$ABI"
           mkdir -p "$out/wamr"
           cp "TMessagesProj/jni/prebuild/lib/$ABI/libiwasm.a" "$out/wamr/"
           cp "TMessagesProj/jni/prebuild/lib/$ABI/libiwasm.a.provenance.txt" "$out/wamr/"
           git rev-parse HEAD:TMessagesProj/jni/third_party/wamr > "$out/wamr/SOURCE_REVISION"
           git ls-tree -r HEAD TMessagesProj/jni | sha256sum | cut -d ' ' -f1 > "$out/wamr/NATIVE_TREE_SHA256"
           sha256sum TMessagesProj/jni/prebuild/build_wamr.sh TMessagesProj/jni/prebuild/common.sh > "$out/wamr/SOURCE_SHA256SUMS"
           (cd "$out" && sha256sum ./*.so wamr/libiwasm.a wamr/libiwasm.a.provenance.txt wamr/SOURCE_REVISION wamr/NATIVE_TREE_SHA256 wamr/SOURCE_SHA256SUMS > SHA256SUMS)
   ```

5. Replace the existing `Verify prebuilt NDK outputs` step with the following **unconditional** verification, before uploading artifacts. It verifies both fresh and cached output bytes, the committed source pin/native tree, the recipe scripts, and the sidecar fields. It parses the sidecar as data rather than sourcing it. CI cache/artifact trust still applies; these checks provide consistency/provenance evidence, not a signature from an independent builder.

   ```yaml
       - name: Verify prebuilt NDK outputs and WAMR provenance
         env:
           ABI: ${{ matrix.abi }}
         run: |
           out="prebuilt-ndk/$ABI"
           test -s "$out/libtmessages.49.so"
           test -s "$out/libtwidget.so"
           (cd "$out" && sha256sum --check --strict SHA256SUMS)
           sha256sum --check --strict "$out/wamr/SOURCE_SHA256SUMS"
           test "$(cat "$out/wamr/SOURCE_REVISION")" = "$(git rev-parse HEAD:TMessagesProj/jni/third_party/wamr)"
           test "$(cat "$out/wamr/NATIVE_TREE_SHA256")" = "$(git ls-tree -r HEAD TMessagesProj/jni | sha256sum | cut -d ' ' -f1)"
           python3 - "$ABI" <<'PY'
           import hashlib
           from pathlib import Path
           import re
           import subprocess
           import sys

           abi = sys.argv[1]
           evidence = Path('prebuilt-ndk') / abi / 'wamr'
           revision = subprocess.check_output(
               ['git', 'rev-parse', 'HEAD:TMessagesProj/jni/third_party/wamr'], text=True,
           ).strip()
           if revision != '0fa421193212b3fb45c7f59ec53662cc2851fcc7':
               raise SystemExit('Review WAMR recipe/evidence after changing the source pin')
           values = {}
           options = []
           for line in (evidence / 'libiwasm.a.provenance.txt').read_text().splitlines():
               key, separator, value = line.partition('=')
               if not separator or not key:
                   raise SystemExit('Malformed WAMR provenance')
               if key == 'cmake_option':
                   options.append(value)
               elif key in values:
                   raise SystemExit('Duplicate WAMR provenance field: ' + key)
               else:
                   values[key] = value

           def sha256(path):
               return hashlib.sha256(Path(path).read_bytes()).hexdigest()

           expected = {
               'format': 'rustgram-wamr-prebuild-v1',
               'wamr_release': 'WAMR-2.4.6', 'wamr_revision': revision,
               'source_clean_before_build': 'true', 'abi': abi, 'api': '21',
               'wamr_target': {'arm64-v8a': 'AARCH64', 'armeabi-v7a': 'ARM'}[abi],
               'cmake_generator': 'Ninja', 'build_type': 'Release', 'android_stl': 'c++_static',
               'ndk_version': '27.2.12479018', 'cmake_version': 'cmake version 3.22.1',
               'build_script_sha256': sha256('TMessagesProj/jni/prebuild/build_wamr.sh'),
               'common_script_sha256': sha256('TMessagesProj/jni/prebuild/common.sh'),
               'archive_sha256': sha256(evidence / 'libiwasm.a'),
           }
           for key, expected_value in expected.items():
               if values.get(key) != expected_value:
                   raise SystemExit('WAMR provenance mismatch: ' + key)
           for key in ('build_recipe_sha256', 'ndk_source_properties_sha256', 'strip_tool_sha256', 'objcopy_tool_sha256'):
               if re.fullmatch(r'[0-9a-f]{64}', values.get(key, '')) is None:
                   raise SystemExit('Invalid WAMR digest: ' + key)
           if re.fullmatch(r'[0-9a-f]{40}', values.get('source_tree', '')) is None:
               raise SystemExit('Invalid WAMR source tree')
           required_options = {
               '-DBUILD_SHARED_LIBS=OFF', '-DWAMR_BUILD_PLATFORM=android',
               '-DWAMR_BUILD_INTERP=1', '-DWAMR_BUILD_FAST_INTERP=1', '-DWAMR_BUILD_AOT=1',
               '-DWAMR_BUILD_JIT=0', '-DWAMR_BUILD_FAST_JIT=0',
               '-DWAMR_BUILD_LIBC_BUILTIN=1', '-DWAMR_BUILD_LIBC_WASI=1',
               '-DWAMR_BUILD_LIB_PTHREAD=0', '-DWAMR_BUILD_LIB_WASI_THREADS=0',
           }
           if set(options) != required_options or len(options) != len(required_options):
               raise SystemExit('WAMR feature configuration drift')
           print('Verified WAMR archive/source/recipe and matching native output manifest for ' + abi)
           PY
   ```

6. Set the existing `Upload NDK libraries artifact` path to `prebuilt-ndk/${{ matrix.abi }}/*.so` and `if-no-files-found: error`, preserving its `ndk-${{ matrix.abi }}` name. Upload evidence separately so archive/metadata files do not enter the consumer's `jniLibs` directory. Add this unconditional step after provenance validation:

   ```yaml
       - name: Upload WAMR archive and native dependency evidence
         uses: actions/upload-artifact@v4
         with:
           name: ndk-wamr-evidence-${{ matrix.abi }}
           path: |
             prebuilt-ndk/${{ matrix.abi }}/SHA256SUMS
             prebuilt-ndk/${{ matrix.abi }}/wamr/
           if-no-files-found: error
           retention-days: 1
   ```

The present native matrix covers `arm64-v8a` and `armeabi-v7a`. The script also supports `x86_64` and `x86`; their checked-in archives have **not** been regenerated. To satisfy the all-four-ABI archive gate, a supported CI runner must initialize the same WAMR gitlink, install the pinned NDK/CMake, run the command below, and retain every resulting archive/sidecar. This command is a CI handoff, not a local execution or a claim that the workflow already has an all-four-ABI job:

```bash
ABIS='arm64-v8a armeabi-v7a x86_64 x86' API=21 JOBS=4 \
CMAKE_BIN="${ANDROID_HOME}/cmake/3.22.1/bin/cmake" \
NINJA_BIN="${ANDROID_HOME}/cmake/3.22.1/bin/ninja" \
  bash TMessagesProj/jni/prebuild/build_wamr.sh
```

WAMR maintenance still requires CI to rebuild/link the intended archives, produce evidence, and pass the ordinary Android acceptance gates before release verification. OkHttp remains at 5.4.0: its 5.5.1 compile SDK blocker and pending eMudhra safeguard are unresolved by the host fixtures. Rhino remediation also remains blocked. This OkHttp correction ran no local fixture, compilation, test, CI dispatch, or device action and made no workflow/WAMR edit, commit, or push. Coverage is not measured.
