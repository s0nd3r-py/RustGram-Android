#!/usr/bin/env bash
# Standalone, isolated std+c-api archives; never aggregate RustGram's runtimes.
set -Eeuo pipefail
SPEECH_SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SPEECH_SCRIPT_DIR/common.sh"
crate=$1
case "$crate" in
    tinyasr) revision=70dc7786290e6481693242ab9f296b6e446576e1; source_dir=${TINYASR_SOURCE_DIR:-$JNI_DIR/tinyasr} ;;
    tinylid) revision=5fea3f090665ecec763589a5b1c5af43595e3e6d; source_dir=${TINYLID_SOURCE_DIR:-$JNI_DIR/tinylid} ;;
    *) echo 'ERROR: expected tinyasr or tinylid' >&2; exit 1 ;;
esac
require_ndk
require_command cargo
source_dir=$(cd "$source_dir" && pwd)
test -f "$source_dir/Cargo.toml"
test "$(git -C "$source_dir" rev-parse HEAD)" = "$revision"
toolchain=1.96.1
if command -v rustup >/dev/null 2>&1; then
    export RUSTC="$(rustup which --toolchain "$toolchain" rustc)"
    cargo_command=(rustup run "$toolchain" cargo)
else
    export RUSTC="$(command -v rustc)"
    cargo_command=(cargo)
fi
"$RUSTC" --version | grep -q "^rustc $toolchain "
target_dir="$SCRIPT_DIR/build/$crate"
mkdir -p "$target_dir" "$INCLUDE_DIR/$crate"
cp "$source_dir/include/$crate.h" "$INCLUDE_DIR/$crate/$crate.h"
sysroot=$("$RUSTC" --print sysroot)
unset RUSTFLAGS
export CARGO_INCREMENTAL=0
for abi in $ABIS; do
    target_flags=()
    case "$abi" in
        arm64-v8a) target=aarch64-linux-android ;;
        armeabi-v7a)
            target=armv7-linux-androideabi
            # The pinned speech kernels use ARMv7 NEON inline assembly. Rust's
            # generic ARMv7 target does not enable NEON, unlike our NDK baseline.
            target_flags+=('-Ctarget-feature=+neon')
            ;;
        x86_64) target=x86_64-linux-android ;;
        x86) target=i686-linux-android ;;
        *) echo "ERROR: unsupported ABI $abi" >&2; exit 1 ;;
    esac
    # Avoid bitcode in ld.lld -r: isolate complete machine-code objects, including std.
    export CARGO_ENCODED_RUSTFLAGS
    CARGO_ENCODED_RUSTFLAGS=$(printf '%s\037' \
        "--remap-path-prefix=$JNI_DIR=/jni" \
        "--remap-path-prefix=$target_dir=/speech-target" \
        "--remap-path-prefix=$sysroot=/rust-sysroot" \
        '-Cpanic=abort' '-Cdebuginfo=0' '-Clto=off' '-Cembed-bitcode=no' \
        "${target_flags[@]}")
    CARGO_ENCODED_RUSTFLAGS=${CARGO_ENCODED_RUSTFLAGS%$'\037'}
    "${cargo_command[@]}" rustc --manifest-path "$source_dir/Cargo.toml" \
        --offline --release --lib --no-default-features --features std,c-api \
        --target "$target" --target-dir "$target_dir" --crate-type staticlib
    archive="$(abi_output_dir "$abi")/lib$crate.a"
    bash "$SPEECH_SCRIPT_DIR/isolate_speech_archive.sh" \
        "$target_dir/$target/release/lib$crate.a" "$archive" "${crate}_" "$NDK_TOOLCHAIN/bin"
    {
        echo "crate=$crate"
        echo "revision=$revision"
        echo "abi=$abi"
        echo "target=$target"
        printf 'target_flags=%s\n' "${target_flags[*]}"
        echo "features=std,c-api"
        echo "panic=abort"
        echo "isolation=whole-archive-relocatable-localize-${crate}_"
        echo "api=$API"
        echo "ndk=$NDK_VERSION"
        "$RUSTC" --version
        "$NDK_TOOLCHAIN/bin/ld.lld" --version
        sha256sum "$archive" "$INCLUDE_DIR/$crate/$crate.h" "$source_dir/Cargo.toml" \
            "$SPEECH_SCRIPT_DIR/build_speech.sh" "$SPEECH_SCRIPT_DIR/build_$crate.sh" \
            "$SPEECH_SCRIPT_DIR/isolate_speech_archive.sh" "$SPEECH_SCRIPT_DIR/common.sh"
    } > "$archive.provenance.txt"
done
