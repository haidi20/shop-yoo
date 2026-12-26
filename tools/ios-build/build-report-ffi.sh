#!/usr/bin/env bash
set -euo pipefail

export PATH="$HOME/.cargo/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ios_app_dir="$repo_root/iosApp"
output_root="$ios_app_dir/build/ReportFFI"
bindings_dir="$ios_app_dir/Generated/ReportFFI"

case "${SDK_NAME:-iphonesimulator}" in
    iphonesimulator*) rust_target="aarch64-apple-ios-sim" ;;
    iphoneos*) rust_target="aarch64-apple-ios" ;;
    *)
        echo "SDK_NAME tidak didukung untuk report-ffi: ${SDK_NAME:-<kosong>}" >&2
        exit 1
        ;;
esac

cargo build \
    --manifest-path "$repo_root/rust-core/Cargo.toml" \
    -p report-ffi \
    --target "$rust_target" \
    --release

mkdir -p "$output_root/lib" "$output_root/include"
cp "$repo_root/rust-core/target/$rust_target/release/libreport_ffi.a" \
    "$output_root/lib/libreport_ffi.a"
cp "$bindings_dir/report_ffiFFI.h" "$output_root/include/report_ffiFFI.h"
cp "$bindings_dir/report_ffiFFI.modulemap" "$output_root/include/module.modulemap"
