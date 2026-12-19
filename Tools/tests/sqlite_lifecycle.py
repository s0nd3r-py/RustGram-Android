"""CI-only production SQLite transaction, lifecycle and persisted text regression.

Run: python3 Tools/tests/sqlite_lifecycle.py
Uses native_buffer_ownership's host helpers and service/model stubs, bundled
SQLite, production Java wrappers, and isolated child JVMs. A separate host-only
module injects transaction faults into that SQLite instance. It does not load
Android services or real user databases; host-vs-ART limits are described in README.
"""

from pathlib import Path
import os
import sys
import tempfile

from native_buffer_ownership import JAVA, RUST, STUBS, child, run, section, write


def build_native(root, test_dir):
    # Keep test-only authorizer faults and diagnostics in this cdylib, linked to
    # the same bundled SQLite as the unmodified production JNI module.
    write(root, "Cargo.toml", """
        [package]
        name = "rustgram-sqlite-lifecycle-test"
        version = "0.1.0"
        edition = "2021"
        [lib]
        crate-type = ["cdylib"]
        [dependencies]
        jni = { version = "=0.21.1", default-features = false }
        rusqlite = { version = "=0.44.0", features = ["bundled", "blob", "backup"] }
    """)
    for name in ("jni_sqlite.rs", "tgnet/buffers.rs"):
        write(root, "src/" + name, (RUST / name).read_text(encoding="utf-8"))
    tgnet = (RUST / "tgnet/mod.rs").read_text(encoding="utf-8")
    write(root, "src/tgnet/mod.rs", "pub mod buffers;\n" + section(
        tgnet, "#[derive(Debug, Clone, PartialEq, Eq)]", "#[cfg(test)]"))
    write(root, "src/transaction_faults.rs", (test_dir / "transaction_faults.rs").read_text(encoding="utf-8"))
    bridge = (RUST / "tgnet/jni_bridge.rs").read_text(encoding="utf-8")
    buffer_functions = section(bridge, 'extern "system" fn nb_get_free_buffer(',
                               '// ConnectionsManager JNI natives')
    registrations = section(bridge, "let nb_methods = [", "    if env")
    write(root, "src/lib.rs", r'''
        #![allow(dead_code)]
        mod tgnet;
        mod jni_sqlite;
        mod transaction_faults;
        use std::{os::raw::c_void, ptr};
        use jni::{JNIEnv, NativeMethod, objects::JClass, sys::{jboolean, jint, jlong, jobject}};
        use tgnet::buffers::{BuffersStorage, NativeByteBuffer};
        #[no_mangle]
        pub extern "system" fn Java_org_telegram_SQLite_SQLiteLifecycleTest_registerBuffersNative(
            mut env: JNIEnv<'_>, _cls: JClass<'_>) -> jboolean {
    ''' + registrations + r'''
            env.register_native_methods("org/telegram/tgnet/NativeByteBuffer", &nb_methods)
                .is_ok() as jboolean
        }
    ''' + buffer_functions)
    env = os.environ.copy()
    env["CARGO_TARGET_DIR"] = str(root / "target")
    run(["cargo", "build", "--offline", "--manifest-path", root / "Cargo.toml"], env=env)
    name = ("rustgram_sqlite_lifecycle_test.dll" if sys.platform == "win32" else
            "librustgram_sqlite_lifecycle_test.dylib" if sys.platform == "darwin" else
            "librustgram_sqlite_lifecycle_test.so")
    return root / "target/debug" / name


def build_java(root, test_dir, debug_private):
    variant = "private" if debug_private else "public"
    java_root = root / variant
    for name, source in STUBS.items():
        if not debug_private and name.endswith("/BuildVars.java"):
            source = source.replace("DEBUG_PRIVATE_VERSION = true", "DEBUG_PRIVATE_VERSION = false")
        write(java_root, name, source)
    sources = list(java_root.rglob("*.java"))
    sources += [JAVA / "org/telegram/tgnet" / name for name in (
        "InputSerializedData.java", "OutputSerializedData.java", "AbstractSerializedData.java",
        "TLDataSourceType.java", "NativeByteBuffer.java")]
    sources += list((JAVA / "org/telegram/SQLite").glob("*.java"))
    sources += [test_dir / "SQLiteLifecycleTest.java"]
    classes = root / ("classes-" + variant)
    classes.mkdir()
    run(["javac", "-encoding", "UTF-8", "-d", classes, *sources])
    return classes


def main():
    with tempfile.TemporaryDirectory(prefix="rustgram-sqlite-lifecycle-") as temp:
        root = Path(temp)
        test_dir = Path(__file__).with_suffix("")
        library = build_native(root, test_dir)
        classes = build_java(root, test_dir, True)
        cases = ["statement:" + op for op in (
            "step", "stepThis", "query", "requery", "integer", "double", "long", "string",
            "null", "direct", "native", "tl")]
        cases += ["cursor:" + op for op in (
            "next", "count", "type", "null", "integer", "long", "double", "string",
            "array", "buffer", "tl", "external")]
        cases += ["database:" + op for op in (
            "fast", "statement", "query", "integer", "table", "explain", "begin", "commit", "rollback", "state")]
        cases += ["busy-close", "row-state", "valid", "blob-copy", "text"]
        for case in cases:
            child(root, classes, library, "org.telegram.SQLite.SQLiteLifecycleTest", case)
        transaction_cases = ["transaction:" + case for case in (
            "begin-denied", "busy-retry", "busy-rollback", "busy-close", "rollback-denied",
            "successful-close", "partial-prepare", "partial-bind", "partial-step", "implicit-rollback")]
        for case in transaction_cases:
            child(root, classes, library, "org.telegram.SQLite.SQLiteLifecycleTest", case)
        public_classes = build_java(root, test_dir, False)
        for case in transaction_cases:
            child(root, public_classes, library, "org.telegram.SQLite.SQLiteLifecycleTest", case)
    print("Production SQLite lifecycle, transaction faults and mixed UTF-8 compatibility regressions passed.")


if __name__ == "__main__":
    main()
