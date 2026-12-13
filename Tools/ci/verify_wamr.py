"""Check CI-built WAMR archive provenance as data, including on cache hits."""
import hashlib
from pathlib import Path
import re
import subprocess
import sys


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def main():
    abi, directory = sys.argv[1:]
    evidence = Path(directory)
    revision = subprocess.check_output(
        ["git", "rev-parse", "HEAD:TMessagesProj/jni/third_party/wamr"], text=True,
    ).strip()
    if revision != "0fa421193212b3fb45c7f59ec53662cc2851fcc7":
        raise SystemExit("Review WAMR recipe/evidence after changing the source pin")
    values = {}
    options = []
    for line in (evidence / "libiwasm.a.provenance.txt").read_text().splitlines():
        key, separator, value = line.partition("=")
        if not separator or not key:
            raise SystemExit("Malformed WAMR provenance")
        if key == "cmake_option":
            options.append(value)
        elif key in values:
            raise SystemExit("Duplicate WAMR provenance field: " + key)
        else:
            values[key] = value
    expected = {
        "format": "rustgram-wamr-prebuild-v1",
        "wamr_release": "WAMR-2.4.6", "wamr_revision": revision,
        "source_clean_before_build": "true", "abi": abi, "api": "21",
        "wamr_target": {"arm64-v8a": "AARCH64", "armeabi-v7a": "ARM",
                        "x86_64": "X86_64", "x86": "X86_32"}[abi],
        "cmake_generator": "Ninja", "build_type": "Release", "android_stl": "c++_static",
        # Android SDK cmake;3.22.1 includes this revision in its full banner.
        # Compare recorded data even when a cache-hit runner has no CMake.
        "ndk_version": "27.2.12479018",
        "cmake_version": "cmake version 3.22.1-g37088a8-dirty",
        "build_script_sha256": sha256("TMessagesProj/jni/prebuild/build_wamr.sh"),
        "common_script_sha256": sha256("TMessagesProj/jni/prebuild/common.sh"),
        "archive_sha256": sha256(evidence / "libiwasm.a"),
    }
    for key, value in expected.items():
        if values.get(key) != value:
            raise SystemExit(f"WAMR provenance mismatch: {key}: expected {value!r}, got {values.get(key)!r}")
    for key in ("build_recipe_sha256", "ndk_source_properties_sha256",
                "strip_tool_sha256", "objcopy_tool_sha256"):
        if re.fullmatch(r"[0-9a-f]{64}", values.get(key, "")) is None:
            raise SystemExit("Invalid WAMR digest: " + key)
    if re.fullmatch(r"[0-9a-f]{40}", values.get("source_tree", "")) is None:
        raise SystemExit("Invalid WAMR source tree")
    required = {
        "-DBUILD_SHARED_LIBS=OFF", "-DWAMR_BUILD_PLATFORM=android",
        "-DWAMR_BUILD_INTERP=1", "-DWAMR_BUILD_FAST_INTERP=1", "-DWAMR_BUILD_AOT=1",
        "-DWAMR_BUILD_JIT=0", "-DWAMR_BUILD_FAST_JIT=0",
        "-DWAMR_BUILD_LIBC_BUILTIN=1", "-DWAMR_BUILD_LIBC_WASI=1",
        "-DWAMR_BUILD_LIB_PTHREAD=0", "-DWAMR_BUILD_LIB_WASI_THREADS=0",
    }
    if set(options) != required or len(options) != len(required):
        raise SystemExit("WAMR feature configuration drift")
    print("Verified WAMR archive/source/recipe for " + abi + "; " + values["cmake_version"])


if __name__ == "__main__":
    main()
