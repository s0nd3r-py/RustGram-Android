#!/usr/bin/env bash
# Compatible dependency patch for the pinned upstream Wallet Engine checkout.
# This file is sourced by build_wallet_engine.sh and can also run standalone.
set -Eeuo pipefail

wallet_file_sha256() {
    # Source checkouts can use CRLF; canonicalize text before comparing digests.
    if command -v sha256sum >/dev/null 2>&1; then
        tr -d '\r' < "$1" | sha256sum | cut -d ' ' -f1
    else
        tr -d '\r' < "$1" | shasum -a 256 | cut -d ' ' -f1
    fi
}

wallet_apply_security_patch() {
    local engine_dir="$1"
    local patches_dir
    patches_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
    local patch_file="$patches_dir/wallet-engine-5c65e47-compatible-security.patch"
    local expected_revision=5c65e47cb8d68727c20d89382d0bc51292486b9a
    local expected_patch=3added1c86d14a71dd83a880aac2574d78b47bf2c3a9878206c53d1d04b82466
    local revision
    revision="$(git -c core.commitGraph=false -C "$engine_dir" rev-parse HEAD)"
    if [[ "$revision" != "$expected_revision" || "$(wallet_file_sha256 "$patch_file")" != "$expected_patch" ]]; then
        echo "ERROR: Wallet Engine revision or security patch does not match the reviewed source." >&2
        return 1
    fi
    # Do not silently build other local changes under the same provenance.
    if [[ -n "$(git -c core.commitGraph=false -C "$engine_dir" ls-files --others --exclude-standard)" ]] ||
       ! git -c core.commitGraph=false -C "$engine_dir" diff --cached --quiet ||
       ! git -c core.commitGraph=false -C "$engine_dir" diff --quiet -- . \
           ':(exclude)Cargo.toml' ':(exclude)Cargo.lock' ':(exclude)bindgen/cpp/Cargo.lock'; then
        echo "ERROR: Wallet Engine has unrelated local changes." >&2
        return 1
    fi
    local before="$(wallet_file_sha256 "$engine_dir/Cargo.toml") $(wallet_file_sha256 "$engine_dir/Cargo.lock") $(wallet_file_sha256 "$engine_dir/bindgen/cpp/Cargo.lock")"
    local original='eaf075d533abaf2b870838832cc252fabb6f5e8bff5421ff6246bead949efdd6 14a71ed8a3057cfb5acc3b59c04e11350bbe2eb4308028f280e057c3c924e8e4 1aa2fea787d489f5bc9a005d797627c81720ebc4714e0db2887b96a2a4435ac5'
    local patched='7984ed3f87d042bfd1563215502323959a02499726a703dce0aeea2b8d7bff0a 98dd64bb1a5d338ef5ae9cc075c8e5366e17097fceeaa74e6591c3ec74b32ad0 daf983a08dbb868e17ed9ccf26c8f4fb44d1518fe22ab89f7fa4bfcd5324c8ab'
    if [[ "$before" == "$original" ]]; then
        git -c core.commitGraph=false -C "$engine_dir" apply --check "$patch_file"
        git -c core.commitGraph=false -C "$engine_dir" apply "$patch_file"
    elif [[ "$before" != "$patched" ]]; then
        echo "ERROR: Wallet Engine manifests or lockfiles differ from the reviewed patch." >&2
        return 1
    fi
    local after="$(wallet_file_sha256 "$engine_dir/Cargo.toml") $(wallet_file_sha256 "$engine_dir/Cargo.lock") $(wallet_file_sha256 "$engine_dir/bindgen/cpp/Cargo.lock")"
    if [[ "$after" != "$patched" ]]; then
        echo "ERROR: Wallet Engine security patch verification failed." >&2
        return 1
    fi
    echo "Verified Wallet Engine $revision with security patch $expected_patch"
}

wallet_apply_security_patch "${1:?Wallet Engine checkout path required}"
