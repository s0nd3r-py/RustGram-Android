"""CI-only JVM/JNI ownership regression using production Java and Rust sources.

Run: python3 Tools/tests/native_buffer_ownership.py
Requires the Cargo cache from the locked core checks, JDK 17 and a host Rust toolchain.
Only Android services/unused TL model dependencies and the asynchronous request sink
are stubbed. The native buffer functions, consuming request function, pool, and Java
buffer/SQLite wrappers are compiled from production sources. Each case is a separate
JVM so a native abort is a failing child exit, never the expected result.
"""

from pathlib import Path
import os
import re
import subprocess
import sys
import tempfile
import textwrap


REPO = Path(__file__).resolve().parents[2]
JAVA = REPO / "TMessagesProj/src/main/java"
RUST = REPO / "rustgram-core/src"


def section(source, first, last):
    start = source.index(first)
    return source[start:source.index(last, start + len(first))]


def write(root, name, source):
    path = root / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(textwrap.dedent(source), encoding="utf-8")


def run(args, *, env=None, timeout=180):
    print("+", " ".join(map(str, args)), flush=True)
    subprocess.run(list(map(str, args)), check=True, env=env, timeout=timeout)


STUBS = {
    "android/os/SystemClock.java": """
        package android.os;
        public final class SystemClock {
            public static long elapsedRealtime() { return System.nanoTime() / 1000000; }
        }
    """,
    "org/telegram/messenger/BuildVars.java": """
        package org.telegram.messenger;
        public final class BuildVars {
            public static final boolean LOGS_ENABLED = false;
            public static final boolean DEBUG_PRIVATE_VERSION = true;
        }
    """,
    "org/telegram/messenger/FileLog.java": """
        package org.telegram.messenger;
        public final class FileLog {
            public static void e(String text) { System.err.println(text); }
            public static void e(Throwable error) { error.printStackTrace(); }
            public static void e(String text, Throwable error) { error.printStackTrace(); }
            public static void d(String text) { System.err.println(text); }
        }
    """,
    "org/telegram/messenger/ApplicationLoader.java": """
        package org.telegram.messenger;
        public final class ApplicationLoader {
            public static java.io.File getFilesDirFixed() {
                return new java.io.File(System.getProperty("java.io.tmpdir"));
            }
        }
    """,
    "org/telegram/messenger/Utilities.java": """
        package org.telegram.messenger;
        public final class Utilities {
            public static String bytesToHex(byte[] bytes) {
                return java.util.HexFormat.of().formatHex(bytes);
            }
        }
    """,
    # The real serialized-data interfaces and buffer implementation are compiled.
    # These two model shells only satisfy SQLite's generic TL convenience methods.
    "org/telegram/tgnet/TLObject.java": """
        package org.telegram.tgnet;
        public abstract class TLObject {
            public abstract int getObjectSize();
            public abstract void serializeToStream(OutputSerializedData stream);
        }
    """,
    "org/telegram/tgnet/Vector.java": """
        package org.telegram.tgnet;
        public final class Vector {
            public interface TLDeserializer<T extends TLObject> {
                T deserialize(InputSerializedData stream, int constructor, boolean exception);
            }
        }
    """,
}


def guarded_buffer_functions(bridge):
    core = (RUST / "net_core.rs").read_text(encoding="utf-8")
    guard = section(core, "pub fn ffi_guard", "#[cfg(test)]")
    functions = section(bridge, 'extern "system" fn nb_get_free_buffer(',
                        '// ConnectionsManager JNI natives')
    return "use std::panic::{catch_unwind, AssertUnwindSafe};\n" + guard + functions


def build(root, test_java):
    """Compile unchanged production modules and small JNI registration adapters."""
    root.mkdir(parents=True, exist_ok=True)
    write(root, "Cargo.toml", """
        [package]
        name = "rustgram-lifecycle-jni-test"
        version = "0.1.0"
        edition = "2021"
        [lib]
        crate-type = ["cdylib"]
        [dependencies]
        jni = { version = "=0.21.1", default-features = false }
        log = "0.4"
        rusqlite = { version = "=0.44.0", features = ["bundled", "blob", "backup"] }
    """)
    for name in ("jni_sqlite.rs", "tgnet/buffers.rs"):
        write(root, "src/" + name, (RUST / name).read_text(encoding="utf-8"))
    tgnet = (RUST / "tgnet/mod.rs").read_text(encoding="utf-8")
    error_type = section(tgnet, "#[derive(Debug, Clone, PartialEq, Eq)]", "#[cfg(test)]")
    write(root, "src/tgnet/mod.rs", "pub mod buffers;\n" + error_type)

    bridge = (RUST / "tgnet/jni_bridge.rs").read_text(encoding="utf-8")
    buffer_functions = guarded_buffer_functions(bridge)
    defines = (RUST / "tgnet/defines.rs").read_text(encoding="utf-8")
    buffer_functions += section(defines, "pub const MAX_ACCOUNT_COUNT:", ";") + ";\n"
    buffer_functions += section(bridge, "fn valid_account(", "fn account_ffi_guard")
    consume = section(bridge, 'extern "system" fn cm_send_request(',
                      'extern "system" fn cm_cancel_request(')
    consume += section(bridge, 'extern "system" fn cm_apply_dns_config(',
                       'extern "system" fn cm_check_proxy(')
    consume += section(bridge, 'fn read_jstring(', '// ====')
    registrations = section(bridge, "let nb_methods = [", "    if env")
    # Count Java releases outside the production function, without altering its body.
    registrations = registrations.replace("fn_ptr: nb_reuse as", "fn_ptr: counted_reuse as")
    write(root, "src/lib.rs", r'''
        #![allow(dead_code)]
        mod tgnet;
        mod jni_sqlite;
        use std::{os::raw::c_void, ptr::{self, NonNull}, sync::{Mutex, atomic::{AtomicI32, Ordering}}};
        use jni::{JNIEnv, NativeMethod, objects::{JClass, JString}, sys::{jboolean, jbyteArray, jint, jlong, jobject}};
        use tgnet::buffers::{BuffersStorage, NativeByteBuffer, PooledBuffer};
        static RELEASES: AtomicI32 = AtomicI32::new(0);
        static REQUESTS: Mutex<Vec<Vec<u8>>> = Mutex::new(Vec::new());
        struct RequestSink;
        fn get_instance(account: jint) -> RequestSink {
            if account == 1 { panic!("injected actor failure"); }
            RequestSink
        }
        impl RequestSink {
            fn apply_dns_config(&self, bytes: Vec<u8>, _phone: String, _date: i32) {
                REQUESTS.lock().unwrap().push(bytes);
            }
            fn send_java_request(&self, bytes: Vec<u8>, _flags: u32, _dc: u32,
                _connection: u32, _immediate: bool, _token: jint, _size: u32) -> i32 {
                REQUESTS.lock().unwrap().push(bytes);
                1
            }
        }
        extern "system" fn counted_reuse(env: JNIEnv<'_>, cls: JClass<'_>, address: jlong) {
            RELEASES.fetch_add(1, Ordering::SeqCst);
            nb_reuse(env, cls, address);
        }
        #[no_mangle]
        pub extern "system" fn Java_org_telegram_tgnet_NativeBufferOwnershipTest_register(
            mut env: JNIEnv<'_>, _cls: JClass<'_>) -> jboolean {
    ''' + registrations + r'''
            env.register_native_methods("org/telegram/tgnet/NativeByteBuffer", &nb_methods)
                .is_ok() as jboolean
        }
        #[no_mangle]
        pub extern "system" fn Java_org_telegram_tgnet_NativeBufferOwnershipTest_releases(
            _env: JNIEnv<'_>, _cls: JClass<'_>) -> jint { RELEASES.load(Ordering::SeqCst) }
        #[no_mangle]
        pub extern "system" fn Java_org_telegram_tgnet_NativeBufferOwnershipTest_send(
            env: JNIEnv<'_>, cls: JClass<'_>, account: jint, address: jlong) {
            cm_send_request(env, cls, account, address, 0, 0, 1, 0, 1, 0);
        }
        #[no_mangle]
        pub extern "system" fn Java_org_telegram_tgnet_NativeBufferOwnershipTest_applyDns(
            env: JNIEnv<'_>, cls: JClass<'_>, address: jlong) {
            cm_apply_dns_config(env, cls, 0, address, JString::default(), 0);
        }
        #[no_mangle]
        pub extern "system" fn Java_org_telegram_tgnet_NativeBufferOwnershipTest_request(
            env: JNIEnv<'_>, _cls: JClass<'_>) -> jbyteArray {
            let requests = REQUESTS.lock().unwrap();
            assert_eq!(requests.len(), 1);
            env.byte_array_from_slice(&requests[0]).unwrap().into_raw()
        }
    ''' + buffer_functions + consume)
    env = os.environ.copy()
    env["CARGO_TARGET_DIR"] = str(root / "target")
    run(["cargo", "build", "--offline", "--manifest-path", root / "Cargo.toml"], env=env)
    library = ("rustgram_lifecycle_jni_test.dll" if sys.platform == "win32" else
               "librustgram_lifecycle_jni_test.dylib" if sys.platform == "darwin" else
               "librustgram_lifecycle_jni_test.so")
    for name, source in STUBS.items():
        write(root, "java/" + name, source)
    sources = list((root / "java").rglob("*.java"))
    sources += [JAVA / "org/telegram/tgnet" / name for name in (
        "InputSerializedData.java", "OutputSerializedData.java", "AbstractSerializedData.java",
        "TLDataSourceType.java", "NativeByteBuffer.java")]
    sources += list((JAVA / "org/telegram/SQLite").glob("*.java"))
    sources += list(test_java)
    classes = root / "classes"
    classes.mkdir()
    run(["javac", "-encoding", "UTF-8", "-d", classes, *sources])
    return classes, root / "target/debug" / library


def child(root, classes, library, main_class, case):
    run(["java", "-Xcheck:jni", f"-XX:ErrorFile={root}/hs_err_pid%p.log",
         "-cp", classes, main_class, library, case, root], timeout=45)


def main():
    # Inspect the actual consuming callsite as well as executing the native consumer.
    cm = (JAVA / "org/telegram/tgnet/ConnectionsManager.java").read_text(encoding="utf-8")
    handoff = (r"long address = buffer\.detach\(\);\s*"
               r"buffer = null; // JNI consumes the detached buffer\.\s*"
               r"native_sendRequest\(currentAccount, address, flags, datacenterId, "
               r"connectionType, immediate, requestToken, downloadSize\);")
    if len(re.findall(handoff, cm)) != 1:
        raise AssertionError("production sendRequest must detach, relinquish its wrapper and consume that address exactly once")
    with tempfile.TemporaryDirectory(prefix="rustgram-buffer-ownership-") as temp:
        root = Path(temp)
        classes, library = build(root, [Path(__file__).with_suffix("") / "NativeBufferOwnershipTest.java"])
        for case in ("pooled", "unpooled", "concurrent-release", "consume", "upload", "dns", "rejected", "panic", "finalizer", "borrowed", "calculator"):
            child(root, classes, library, "org.telegram.tgnet.NativeBufferOwnershipTest", case)
    print("Production NativeByteBuffer and native ownership regressions passed.")


if __name__ == "__main__":
    main()
