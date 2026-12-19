#!/usr/bin/env bash
# The Rust half of libtwidget.so (jni/twidget/twidget.cmake): the crate jni/twidget/rust, which links the widget's
# engine end in safe Rust (widget-sandbox's packages/rust from the submodule jni/twidget/widget-sandbox, twidget's
# rust/ workspace from the submodule jni/twidget/twidget, the Nova JavaScript engine from the submodule
# jni/twidget/nova-safe, where the sandbox crates look for it), as ONE static library per ABI,
# libtwidget_rust.a, with the header of its C interface (twidget_rust.h). One library, so the engine process has one
# Rust standard library.
#
#   ./build_twidget_rust.sh        (ABIS="arm64-v8a" for one ABI)
#
# Only packaged ARM ABIs. The 32-bit ABI is built with integer overflow checks: there a size computed
# from a widget's number can pass 2^32, and a wrapped size must stop the engine or the renderer (a panic their C
# interfaces catch), not go on as a small one.
#
# jni/twidget/rust/rust-toolchain.toml picks the Rust toolchain (rustup); its Android targets must be installed.

set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ABIS="${ABIS:-arm64-v8a armeabi-v7a}"
source "$SCRIPT_DIR/common.sh"
ABIS="${ABIS_WIDGETS:-${ABIS}}"
require_ndk
twidget_dir=$(CDPATH= cd -- "$SCRIPT_DIR/../twidget" && pwd)
crate_dir="$twidget_dir/rust"
for required in "$crate_dir/Cargo.toml" "$twidget_dir/twidget/rust/crates/renderer/Cargo.toml" \
                "$twidget_dir/widget-sandbox/packages/rust/crates/host/Cargo.toml" "$twidget_dir/nova-safe/nova_meter/Cargo.toml"; do
  if [ ! -f "$required" ]; then
    echo "error: $required not found (git submodule update --init jni/twidget)" >&2
    exit 1
  fi
done
profile=release

if ! command -v cargo >/dev/null 2>&1 || ! command -v rustup >/dev/null 2>&1; then
  echo "error: cargo and rustup are needed (rust-toolchain.toml picks the toolchain)" >&2
  exit 1
fi

# Everything below runs in the crate, where rustup resolves its pinned toolchain.
cd "$crate_dir"
RUSTC=$(rustup which rustc)
export RUSTC

rust_target_of() {
  case "$1" in
    arm64-v8a) echo aarch64-linux-android ;;
    armeabi-v7a) echo armv7-linux-androideabi ;;
    x86) echo i686-linux-android ;;
    x86_64) echo x86_64-linux-android ;;
    *) echo "error: unsupported ABI: $1" >&2; return 1 ;;
  esac
}

missing_targets=
installed_targets=$(rustup target list --installed)
for abi in $ABIS; do
  target=$(rust_target_of "$abi")
  if ! printf '%s\n' "$installed_targets" | grep -qx "$target"; then
    missing_targets="$missing_targets $target"
  fi
done
if [ -n "$missing_targets" ]; then
  echo "error: Rust Android targets are not installed:$missing_targets" >&2
  echo "install them with: (cd $crate_dir && rustup target add$missing_targets)" >&2
  exit 1
fi

target_dir=${CARGO_TARGET_DIR:-"$crate_dir/target/android"}
mkdir -p "$target_dir"
target_dir=$(CDPATH= cd -- "$target_dir" && pwd)
export CARGO_TARGET_DIR="$target_dir"

# rustc records source, dependency and sysroot paths in object files. Give every machine the same virtual paths
# so the archives do not depend on the checkout location or the user account (as build_rust_bundle.sh does).
rust_sysroot=$("$RUSTC" --print sysroot)
unset RUSTFLAGS
CARGO_ENCODED_RUSTFLAGS=
append_rustflag() {
  if [ -n "$CARGO_ENCODED_RUSTFLAGS" ]; then
    CARGO_ENCODED_RUSTFLAGS="$CARGO_ENCODED_RUSTFLAGS$(printf '\037')"
  fi
  CARGO_ENCODED_RUSTFLAGS="$CARGO_ENCODED_RUSTFLAGS$1"
}
append_rustflag "--remap-path-prefix=$twidget_dir=/twidget"
append_rustflag "--remap-path-prefix=$target_dir=/twidget-target"
append_rustflag "--remap-path-prefix=$rust_sysroot=/rust-sysroot"
append_rustflag "-Cdebuginfo=0"
export CARGO_ENCODED_RUSTFLAGS
export CARGO_INCREMENTAL=0
export SOURCE_DATE_EPOCH=1
export TZ=UTC
export LC_ALL=C

# The commits the archives are built from (COMMITS); nova's is also what a widget's engine names itself with.
commit_of() {
  local dir=$1; shift
  local commit
  [ -d "$dir" ] || { echo "error: missing source directory: $dir" >&2; return 1; }
  commit=$(git -C "$dir" rev-parse --verify HEAD) || return 1
  if [ -n "$(git -C "$dir" status --porcelain -- "$@" 2>/dev/null)" ]; then
    commit="$commit-dirty"
  fi
  echo "$commit"
}
nova_commit=$(commit_of "$twidget_dir/nova-safe" nova_vm nova_embed nova_embed_ffi nova_meter small_string wtf8 regress nova_vm_derive Cargo.toml)
twidget_commit=$(commit_of "$twidget_dir/twidget" rust litehtml/include/litehtml/master_css.h)
sandbox_commit=$(commit_of "$twidget_dir/widget-sandbox" packages/rust packages/core/profile.json)
client_commit=$(commit_of "$twidget_dir" rust)
for pin in "nova-safe:a0d05eaabffd719627c9e7304604d60af04acb32" \
           "twidget:fc24c4ebaf8cbdf4ffb4efa9b5ef2fbe504c11f4" \
           "widget-sandbox:e4601ae1873e5421d46eb4020124241531460adf"; do
  source_dir="$twidget_dir/${pin%%:*}"
  actual=$(commit_of "$source_dir")
  if [ "$actual" != "${pin#*:}" ]; then
    echo "error: $source_dir must be clean at ${pin#*:}, got $actual" >&2
    exit 1
  fi
done
[[ "$("$RUSTC" --version)" == 'rustc 1.99.1 '* ]] || { echo 'error: Rust 1.99.1 required' >&2; exit 1; }
export NOVA_EMBED_COMMIT="$nova_commit"

echo "Building the twidget Rust archives"
echo "  crate:      $crate_dir ($client_commit)"
echo "  twidget:    $twidget_commit, widget-sandbox: $sandbox_commit, nova: $nova_commit"
echo "  rustc:      $("$RUSTC" --version)"
echo "  profile:    $profile"
echo "  target dir: $target_dir"

temporary_archive=
cleanup() {
  if [ -n "$temporary_archive" ] && [ -f "$temporary_archive" ]; then
    unlink "$temporary_archive"
  fi
}
trap cleanup EXIT HUP INT TERM

for abi in $ABIS; do
  rust_target=$(rust_target_of "$abi")
  case "$abi" in
    arm64-v8a) clang_target=aarch64-linux-android ;;
    armeabi-v7a) clang_target=armv7a-linux-androideabi ;;
    *) echo "error: widgets package only arm64-v8a and armeabi-v7a" >&2; exit 1 ;;
  esac
  linker="$NDK_TOOLCHAIN/bin/${clang_target}${API}-clang"
  [ -x "$linker" ] || { echo "error: missing NDK linker: $linker" >&2; exit 1; }
  target_key=$(printf '%s' "$rust_target" | tr '[:lower:]-' '[:upper:]_')
  export "CARGO_TARGET_${target_key}_LINKER=$linker"
  case "$abi" in
    armeabi-v7a|x86) overflow_checks=true ;;
    *) overflow_checks=false ;;
  esac

  destination="$(abi_output_dir "$abi")/libtwidget_rust.a"

  echo "Building $abi ($rust_target)"
  # `cargo rustc --crate-type staticlib`, not `cargo build`: the crate is an rlib too (its tests), and cargo applies
  # the profile's fat LTO only when the static library is the one output.
  CARGO_PROFILE_RELEASE_PANIC=unwind CARGO_PROFILE_RELEASE_OVERFLOW_CHECKS=$overflow_checks \
    cargo rustc --lib --locked --profile "$profile" --target "$rust_target" --crate-type staticlib

  artifact="$target_dir/$rust_target/$profile/libtwidget_rust.a"
  if [ ! -f "$artifact" ]; then
    echo "error: Cargo did not emit $artifact" >&2
    exit 1
  fi

  mkdir -p "$(dirname "$destination")"
  temporary_archive=$(mktemp "$(dirname "$destination")/.libtwidget_rust.a.XXXXXX")
  cp "$artifact" "$temporary_archive"
  chmod 0644 "$temporary_archive"
  mv -f "$temporary_archive" "$destination"
  temporary_archive=
  # Rust's standard library comes with its debug info: without it the archive is a quarter of the size.
  finalize_archive "$destination"

  bytes=$(wc -c < "$destination" | tr -d ' ')
  echo "Wrote $destination ($bytes bytes)"

  # Keep the upstream client crate unchanged: select staticlib and panic=abort at build time.
  CARGO_PROFILE_RELEASE_PANIC=abort CARGO_PROFILE_RELEASE_LTO=fat \
    CARGO_PROFILE_RELEASE_CODEGEN_UNITS=1 CARGO_PROFILE_RELEASE_OVERFLOW_CHECKS=$overflow_checks \
    cargo rustc --manifest-path "$twidget_dir/client/Cargo.toml" --lib --locked \
      --profile "$profile" --target "$rust_target" --crate-type staticlib
  client_destination="$(abi_output_dir "$abi")/libtwidget_client.a"
  # Resolve references across every member first, then make std/allocator/compiler-builtins local.
  # A final DSO version script cannot prevent collisions during the static link. Keep only our C ABI global.
  prelinked="$target_dir/$rust_target/$profile/twidget_client.o"
  "$NDK_TOOLCHAIN/bin/ld.lld" -r --whole-archive \
    "$target_dir/$rust_target/$profile/libtwidget_client.a" --no-whole-archive -o "$prelinked"
  require_llvm_objcopy
  "$LLVM_OBJCOPY_BIN" --wildcard --keep-global-symbol='twc_*' "$prelinked"
  temporary_archive=$(mktemp "$(dirname "$client_destination")/.libtwidget_client.a.XXXXXX")
  unlink "$temporary_archive"
  "$NDK_TOOLCHAIN/bin/llvm-ar" rcsD "$temporary_archive" "$prelinked"
  chmod 0644 "$temporary_archive"
  mv -f "$temporary_archive" "$client_destination"
  temporary_archive=
  finalize_archive "$client_destination"
  python3 "$JNI_DIR/../../Tools/ci/verify_widget_client_symbols.py" \
    "$client_destination" --nm "$NDK_TOOLCHAIN/bin/llvm-nm" \
    --header "$twidget_dir/client/include/twidget_client.h" \
    --output "$client_destination.symbols.json"
  for archive in "$destination" "$client_destination"; do
    {
      printf 'rustc=%s\nabi=%s\nengine-panic=unwind\nclient-panic=abort\noverflow-checks=%s\n' "$("$RUSTC" --version)" "$abi" "$overflow_checks"
      printf 'twidget=%s\nwidget-sandbox=%s\nnova-safe=%s\n' "$twidget_commit" "$sandbox_commit" "$nova_commit"
      sha256sum "$crate_dir/Cargo.lock" "$twidget_dir/client/Cargo.lock" "$SCRIPT_DIR/build_twidget_rust.sh" "$archive"
    } > "$archive.provenance.txt"
  done
done

headers="$INCLUDE_DIR/twidget_rust"
mkdir -p "$headers"
cp "$crate_dir/include/twidget_rust.h" "$headers/twidget_rust.h"
# Nova's own C interface is no longer linked: the sandbox crates call nova_embed.
rm -f "$headers/nova_engine.h"
# COMMITS has one line per ABI, "<abi> client=<c> twidget=<t> widget-sandbox=<w> nova=<n>": a run may build some of
# the ABIs, and the others keep theirs.
record="$headers/COMMITS"
touch "$record"
for abi in $ABIS; do
  { grep -v "^$abi " "$record" || true
    printf '%s client=%s twidget=%s widget-sandbox=%s nova=%s\n' "$abi" "$client_commit" "$twidget_commit" "$sandbox_commit" "$nova_commit"
  } | sort > "$record.tmp"
  mv -f "$record.tmp" "$record"
done
echo "Wrote $headers (twidget_rust.h, COMMITS)"

echo "All twidget Rust archives are ready."
