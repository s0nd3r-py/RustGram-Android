#!/usr/bin/env bash
# Prelink before localization: references between Rust archive members must resolve
# inside this object, never against wallet, tlottie or the widgets' Rust runtime.
set -Eeuo pipefail
input=$1
output=$2
prefix=$3
tools_dir=$4
case "$prefix" in tinyasr_|tinylid_) ;; *) exit 1 ;; esac
for tool in ld.lld llvm-objcopy llvm-ar llvm-nm; do
    test -x "$tools_dir/$tool"
done
mkdir -p "$(dirname "$output")"
workspace=$(mktemp -d "${output}.isolation.XXXXXX")
trap 'rm -rf -- "$workspace"' EXIT
"$tools_dir/ld.lld" -r --whole-archive "$input" --no-whole-archive -o "$workspace/complete.o"
"$tools_dir/llvm-nm" --defined-only --extern-only --format=posix "$workspace/complete.o" > "$workspace/definitions"
awk -v prefix="$prefix" 'index($1, prefix) != 1 { print $1 }' "$workspace/definitions" > "$workspace/localize"
# Localization changes symbol identities; discard address-significance metadata
# so downstream --icf=safe treats this object's addresses conservatively.
"$tools_dir/llvm-objcopy" --localize-symbols="$workspace/localize" --remove-section=.llvm_addrsig \
    --strip-debug --remove-section=.comment "$workspace/complete.o" "$workspace/isolated.o"
"$tools_dir/llvm-ar" rcsD "$workspace/library.a" "$workspace/isolated.o"
"$tools_dir/llvm-nm" --defined-only --extern-only --just-symbol-name "$workspace/library.a" | \
    awk 'NF && $0 !~ /:$/ {print}' > "$workspace/exports"
awk -v prefix="$prefix" 'index($1, prefix) != 1 { bad=1 } END { exit bad || NR == 0 }' "$workspace/exports"
"$tools_dir/llvm-nm" --undefined-only --just-symbol-name "$workspace/library.a" | \
    awk 'NF && $0 !~ /:$/ {print}' > "$workspace/undefined"
if awk '{print $1}' "$workspace/undefined" | grep -Eq '^(_R|_ZN|__rust|rust_|__rg_|__rdl_)'; then
    echo "ERROR: unresolved Rust runtime symbols in $output" >&2
    exit 1
fi
cp "$workspace/exports" "$output.exports.txt"
cp "$workspace/undefined" "$output.undefined.txt"
chmod 0644 "$workspace/library.a"
mv -f "$workspace/library.a" "$output"
