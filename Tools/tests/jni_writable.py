"""CI-only JNI-08 regressions; run: python3 Tools/tests/jni_writable.py.

Requires Python 3.11+, JDK 17, and the Cargo cache from the locked core checks.
The fixture uses actual export bodies and production AES/dialog-sort compute.
Only Android cfg gates on the three selected Utilities exports are removed.
Production JNI_OnLoad, Android/ART, and Kotlin wrappers are outside this fixture.
"""

import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import tomllib


REPO = Path(__file__).resolve().parents[2]
FIXTURE = Path(__file__).with_suffix("")
JAVA = "TMessagesProj/src/main/java/"
RUST = "rustgram-core/src/"
EXPORT = '#[no_mangle]\npub extern "system" fn '
ANDROID = '#[cfg(target_os = "android")]\n'


def between(source, first, last):
    if source.count(first) != 1 or source.count(last) != 1:
        raise ValueError(f"Production extraction anchors changed: {first!r}, {last!r}")
    start = source.index(first)
    end = source.index(last)
    if end <= start:
        raise ValueError("Production extraction anchors are out of order")
    return source[start:end]


def export(source, name, following, *, android=False):
    prefix = (ANDROID if android else "") + EXPORT
    suffix = "<'local>(" if android else "("
    # The following bridge export may have a lifetime parameter. Its exact name
    # is unique, so the terminating anchor needs no signature suffix.
    return between(source, prefix + name + suffix, prefix + following).removeprefix(ANDROID)


def write(root, name, source):
    path = root / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(source, encoding="utf-8")


def prepare(root):
    identities = {}

    def read(name):
        data = (REPO / name).read_bytes()
        identities[name] = hashlib.sha256(data).hexdigest()
        return data.decode("utf-8")

    utilities = read(RUST + "jni_utilities.rs")
    bridge = read(RUST + "ndk_media.rs")
    storage = read(RUST + "jni_storage.rs")
    mtproto = read(RUST + "mtproto.rs")
    controller = read(RUST + "controller.rs")
    write(root, "src/jni_buffers.rs", read(RUST + "jni_buffers.rs"))

    imports = "use jni::{JNIEnv, objects::{JByteArray, JByteBuffer, JClass}, sys::{jboolean, jint, JNI_FALSE, JNI_TRUE}};\n"
    aes_imports = "use aes::{Aes256, cipher::{BlockDecrypt, BlockEncrypt, KeyInit}};\n"
    util_prefix = "Java_org_telegram_messenger_Utilities_"
    util_exports = "\n".join(export(utilities, util_prefix + name, util_prefix + following, android=True)
                             for name, following in (
                                 ("aesIgeEncryption", "aesIgeEncryptionByteArray"),
                                 ("aesCtrDecryption", "aesCtrDecryptionByteArray"),
                                 ("aesCbcEncryption", "getDirSize")))
    util_compute = between(utilities, "pub(crate) fn aes_ige_in_place(",
                           "#[inline(always)]\nfn hmac_sha512(")
    write(root, "src/jni_utilities.rs", imports + aes_imports + "use aes::Block;\n"
          + "use crate::jni_buffers::writable_direct_buffer;\n" + util_compute + util_exports)

    bridge_prefix = "Java_me_s0nd3r_rustgram_core_RustNativeBridge_"
    bridge_exports = between(bridge, EXPORT + bridge_prefix + "nativeAesIgeDirect(",
                             EXPORT + bridge_prefix + "nativeSha256Direct")
    array_reader = between(bridge, "fn read_byte_array(", EXPORT + bridge_prefix + "nativeStackBlurBitmap(")
    write(root, "src/ndk_media.rs", imports + "use crate::{jni_buffers::writable_direct_buffer, mtproto::MtprotoCrypto};\n"
          + array_reader + bridge_exports)

    methods = between(mtproto, "    pub fn aes_ige_encrypt(", "    pub fn compute_sha256(")
    write(root, "src/mtproto.rs", aes_imports + "use aes::cipher::generic_array::GenericArray;\n"
          + "use crate::error::{RustGramError, RustResult};\npub struct MtprotoCrypto;\nimpl MtprotoCrypto {\n"
          + methods + "}\n")
    sort_compute = between(controller, "const ENTRY_BYTES: usize = 24;",
                           "/// Fast per-account username/search index")
    write(root, "src/controller.rs", "use std::cmp::Ordering;\n" + sort_compute)
    sort_prefix = "Java_me_s0nd3r_rustgram_core_RustEventDispatcher_"
    sort_export = export(storage, sort_prefix + "nativeSortDialogsBuffer", sort_prefix + "nativeIndexPeerUsernames")
    write(root, "src/jni_storage.rs", imports + "use crate::controller::sort_dialogs_in_buffer;\n" + sort_export)

    for class_name, package, source_file, names in (
        ("Utilities", "org.telegram.messenger", "org/telegram/messenger/Utilities.java",
         ("aesIgeEncryption", "aesCbcEncryption", "aesCtrDecryption")),
        ("RustNativeBridge", "me.s0nd3r.rustgram.core", "me/s0nd3r/rustgram/core/RustNativeBridge.java",
         ("nativeAesIgeDirect", "nativeAesCbcDirect", "nativeAesCtrDirect")),
    ):
        source = read(JAVA + source_file)
        declarations = []
        for name in names:
            matches = re.findall(r"^\s*((?:public|private)\s+[^\n;]*\bnative\b[^\n;]*\b"
                                 + re.escape(name) + r"\([^\n;]*\);)\s*$", source, re.MULTILINE)
            if len(matches) != 1:
                raise ValueError(f"Expected one production native declaration: {name}")
            declarations.append(matches[0])
        write(root, "java/" + package.replace(".", "/") + "/" + class_name + ".java",
              f"package {package};\nimport java.nio.ByteBuffer;\npublic final class {class_name} {{\n"
              + "\n".join(declarations) + "\n}\n")

    dispatcher = read(JAVA + "me/s0nd3r/rustgram/core/RustEventDispatcher.kt")
    declaration = r"@JvmStatic\s+external fun nativeSortDialogsBuffer\(buffer: ByteBuffer, count: Int, mode: Int\): Boolean"
    if len(re.findall(declaration, dispatcher)) != 1:
        raise ValueError("Production static Kotlin dialog-sort declaration changed")
    write(root, "java/me/s0nd3r/rustgram/core/RustEventDispatcher.java", """package me.s0nd3r.rustgram.core;
import java.nio.ByteBuffer;
public final class RustEventDispatcher {
    public static native boolean nativeSortDialogsBuffer(ByteBuffer buffer, int count, int mode);
}
""")
    for source, target in (("Cargo.toml", "Cargo.toml"), ("lib.rs", "src/lib.rs"),
                           ("JniWritableTest.java", "java/JniWritableTest.java")):
        write(root, target, read(str((FIXTURE / source).relative_to(REPO))))
    packages = tomllib.loads(read("rustgram-core/Cargo.lock"))["package"]
    dependencies = tomllib.loads((root / "Cargo.toml").read_text())["dependencies"]
    for name, dependency in dependencies.items():
        version = dependency["version"] if isinstance(dependency, dict) else dependency
        if not version.startswith("=") or [p["version"] for p in packages if p["name"] == name] != [version[1:]]:
            raise ValueError(f"Fixture {name} must match the production locked version")
    write(root, "sources.json", json.dumps(identities, indent=2, sort_keys=True) + "\n")
    print("Fixture source SHA-256 identities:", json.dumps(identities, sort_keys=True), flush=True)


def run(args, *, env=None, timeout=180):
    print("+", " ".join(map(str, args)), flush=True)
    subprocess.run(list(map(str, args)), check=True, env=env, timeout=timeout)


def main():
    if os.environ.get("GITHUB_ACTIONS") != "true":
        raise SystemExit("Run JNI writable-buffer compilation and tests in GitHub Actions only.")
    root = Path(tempfile.mkdtemp(prefix="rustgram-jni-writable-"))
    print(f"Fixture and crash logs retained at {root}", flush=True)
    prepare(root)
    env = os.environ.copy()
    env["CARGO_TARGET_DIR"] = str(root / "target")
    manifest = root / "Cargo.toml"
    run(["cargo", "generate-lockfile", "--offline", "--manifest-path", manifest], env=env)
    run(["cargo", "build", "--locked", "--offline", "--release", "--manifest-path", manifest], env=env)
    library_name = ("rustgram_jni_writable_test.dll" if sys.platform == "win32" else
                    "librustgram_jni_writable_test.dylib" if sys.platform == "darwin" else
                    "librustgram_jni_writable_test.so")
    library = root / "target/release" / library_name
    print(f"Host fixture library SHA-256: {hashlib.sha256(library.read_bytes()).hexdigest()}", flush=True)
    classes = root / "classes"
    classes.mkdir()
    run(["javac", "-encoding", "UTF-8", "-d", classes, *sorted((root / "java").rglob("*.java"))])
    failures = []
    for case in ("UTIL_IGE", "UTIL_CBC", "UTIL_CTR", "BRIDGE_IGE", "BRIDGE_CBC", "BRIDGE_CTR", "sort"):
        # Each group has its own JVM. An abort is a failure, never an expected RED.
        try:
            run(["java", "-Xcheck:jni", f"-XX:ErrorFile={root}/hs_err_pid%p.log", "-cp", classes,
                 "JniWritableTest", library, case], timeout=45)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            failures.append(case)
    if failures:
        raise SystemExit("JNI writable-buffer groups failed: " + ", ".join(failures))
    print("JNI-08 actual-export writable-buffer regressions passed.", flush=True)


if __name__ == "__main__":
    main()
