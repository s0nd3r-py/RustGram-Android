#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/common.sh"

WAMR_SRC="${WAMR_SOURCE_DIR:-$SCRIPT_DIR/../third_party/wamr}"
BUILD_ROOT="${WAMR_BUILD_ROOT:-$SCRIPT_DIR/build/wamr}"
WAMR_RELEASE="WAMR-2.4.6"
# https://github.com/wasm-micro-runtime/wasm-micro-runtime/releases/tag/WAMR-2.4.6
WAMR_EXPECTED_REVISION="0fa421193212b3fb45c7f59ec53662cc2851fcc7"

require_ndk
require_cmake_ninja

if [[ ! -f "$WAMR_SRC/CMakeLists.txt" ]]; then
    echo "ERROR: WAMR source tree not found: $WAMR_SRC" >&2
    exit 1
fi

require_command git
if ! command -v sha256sum >/dev/null 2>&1; then
    require_command shasum
fi

sha256_stream() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum | cut -d ' ' -f1
    else
        shasum -a 256 | cut -d ' ' -f1
    fi
}

sha256_file() {
    sha256_stream < "$1"
}

# Reject parent-repository fallthrough, other revisions, and local source edits.
# WAMR_SOURCE_DIR overrides must meet the same provenance requirements.
source_root="$(cd "$WAMR_SRC" && pwd -P)"
git_root="$(git -C "$WAMR_SRC" rev-parse --show-toplevel)"
if [[ "$(cd "$git_root" && pwd -P)" != "$source_root" ]]; then
    echo "ERROR: initialize the WAMR source submodule before building" >&2
    exit 1
fi
source_revision="$(git -C "$WAMR_SRC" rev-parse HEAD)"
if [[ "$source_revision" != "$WAMR_EXPECTED_REVISION" ]]; then
    echo "ERROR: $WAMR_RELEASE requires $WAMR_EXPECTED_REVISION; found $source_revision" >&2
    exit 1
fi
source_status="$(git -C "$WAMR_SRC" status --porcelain --untracked-files=all)"
if [[ -n "$source_status" ]]; then
    echo "ERROR: WAMR sources must be clean before building provenance" >&2
    exit 1
fi
source_tree="$(git -C "$WAMR_SRC" rev-parse 'HEAD^{tree}')"
build_script_sha256="$(sha256_file "$SCRIPT_DIR/build_wamr.sh")"
common_script_sha256="$(sha256_file "$SCRIPT_DIR/common.sh")"
ndk_properties_sha256="$(sha256_file "$ANDROID_NDK_HOME/source.properties")"
ndk_version="$(sed -n 's/^Pkg.Revision[[:space:]]*=[[:space:]]*//p' "$ANDROID_NDK_HOME/source.properties" | tr -d '\r')"
[[ -n "$ndk_version" ]] || { echo "ERROR: NDK revision is missing" >&2; exit 1; }
require_llvm_strip
require_llvm_objcopy
strip_tool_sha256="$(sha256_file "$LLVM_STRIP_BIN")"
objcopy_tool_sha256="$(sha256_file "$LLVM_OBJCOPY_BIN")"
cmake_version="$("$CMAKE_BIN" --version)"
cmake_version="${cmake_version%%$'\n'*}"
ninja_version="$("$NINJA_BIN" --version)"
clang_version="$("$NDK_TOOLCHAIN/bin/clang" --version)"
clang_version="$(normalize_host_paths_in_string "${clang_version%%$'\n'*}")"
normalized_c_flags="$(normalize_host_paths_in_string "$CMAKE_REPRO_C_FLAGS")"
normalized_cxx_flags="$(normalize_host_paths_in_string "$CMAKE_REPRO_CXX_FLAGS")"

WAMR_CMAKE_OPTIONS=(
    -DBUILD_SHARED_LIBS=OFF
    -DWAMR_BUILD_PLATFORM=android
    -DWAMR_BUILD_INTERP=1
    -DWAMR_BUILD_FAST_INTERP=1
    -DWAMR_BUILD_AOT=1
    -DWAMR_BUILD_JIT=0
    -DWAMR_BUILD_FAST_JIT=0
    -DWAMR_BUILD_LIBC_BUILTIN=1
    -DWAMR_BUILD_LIBC_WASI=1
    -DWAMR_BUILD_LIB_PTHREAD=0
    -DWAMR_BUILD_LIB_WASI_THREADS=0
)

# Source/recipe/toolchain changes cannot reuse another CMake build tree. Keep
# existing trees instead of deleting caller-selected build paths. Absolute
# paths also matter to CMake's cache even though object paths are remapped.
recipe_sha256="$(printf '%s\n' "$source_revision" "$source_tree" \
    "$build_script_sha256" "$common_script_sha256" "$ndk_properties_sha256" \
    "$source_root" "$ANDROID_NDK_HOME" "$NDK_HOST_TAG" \
    "$strip_tool_sha256" "$objcopy_tool_sha256" \
    "$cmake_version" "$ninja_version" "$SOURCE_DATE_EPOCH" "$TZ" "$LC_ALL" \
    "$clang_version" "$API" "$CMAKE_REPRO_C_FLAGS" "$CMAKE_REPRO_CXX_FLAGS" \
    "${WAMR_CMAKE_OPTIONS[@]}" | sha256_stream)"

android_target_for_abi() {
    case "$1" in
        arm64-v8a)
            printf '%s\n' "AARCH64"
            ;;
        armeabi-v7a)
            printf '%s\n' "ARM"
            ;;
        x86_64)
            printf '%s\n' "X86_64"
            ;;
        x86)
            printf '%s\n' "X86_32"
            ;;
        *)
            echo "Unsupported ABI: $1" >&2
            return 1
            ;;
    esac
}

mkdir -p "$BUILD_ROOT"

for abi in $ABIS; do
    echo
    echo "==> Building WAMR for $abi"

    build_dir="$BUILD_ROOT/$source_revision/$recipe_sha256/$abi"
    out_dir="$(abi_output_dir "$abi")"
    target="$(android_target_for_abi "$abi")"

    mkdir -p "$build_dir" "$out_dir"

    "$CMAKE_BIN" \
        -S "$WAMR_SRC" \
        -B "$build_dir" \
        -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" \
        -DANDROID_PLATFORM="android-$API" \
        -DANDROID_STL=c++_static \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_MAKE_PROGRAM="$NINJA_BIN" \
        -DCMAKE_C_FLAGS="$CMAKE_REPRO_C_FLAGS" \
        -DCMAKE_CXX_FLAGS="$CMAKE_REPRO_CXX_FLAGS" \
        -DWAMR_BUILD_TARGET="$target" \
        "${WAMR_CMAKE_OPTIONS[@]}"

    "$CMAKE_BIN" --build "$build_dir" --target vmlib --parallel "$JOBS"

    archive="$build_dir/libiwasm.a"
    if [[ ! -f "$archive" ]]; then
        archive="$(find "$build_dir" -type f -name 'libiwasm.a' -print -quit)"
    fi

    if [[ -z "${archive:-}" || ! -f "$archive" ]]; then
        echo "ERROR: libiwasm.a was not produced for $abi" >&2
        exit 1
    fi

    destination="$out_dir/libiwasm.a"
    # A failed replacement cannot retain a sidecar claiming an older archive.
    rm -f "${destination}.provenance.txt"
    copy_archive "$archive" "$destination"
    finalize_archive "$destination"
    archive_sha256="$(sha256_file "$destination")"

    provenance="$(mktemp "${destination}.provenance.txt.XXXXXX")"
    {
        echo "format=rustgram-wamr-prebuild-v1"
        echo "wamr_release=$WAMR_RELEASE"
        echo "wamr_revision=$source_revision"
        echo "source_tree=$source_tree"
        echo "source_clean_before_build=true"
        echo "build_recipe_sha256=$recipe_sha256"
        echo "build_script_sha256=$build_script_sha256"
        echo "common_script_sha256=$common_script_sha256"
        echo "abi=$abi"
        echo "wamr_target=$target"
        echo "api=$API"
        echo "cmake_generator=Ninja"
        echo "build_type=Release"
        echo "android_stl=c++_static"
        echo "ndk_version=$ndk_version"
        echo "ndk_host_tag=$NDK_HOST_TAG"
        echo "ndk_source_properties_sha256=$ndk_properties_sha256"
        echo "strip_tool_sha256=$strip_tool_sha256"
        echo "objcopy_tool_sha256=$objcopy_tool_sha256"
        echo "cmake_version=$cmake_version"
        echo "ninja_version=$ninja_version"
        echo "clang_version=$clang_version"
        echo "c_flags=$normalized_c_flags"
        echo "cxx_flags=$normalized_cxx_flags"
        echo "source_date_epoch=$SOURCE_DATE_EPOCH"
        echo "timezone=$TZ"
        echo "locale=$LC_ALL"
        printf 'cmake_option=%s\n' "${WAMR_CMAKE_OPTIONS[@]}"
        echo "archive_sha256=$archive_sha256"
    } > "$provenance"
    chmod 0644 "$provenance"
    mv -f "$provenance" "${destination}.provenance.txt"

    echo "    -> $destination"
    echo "    -> ${destination}.provenance.txt"
done

echo
echo "WAMR build completed."

