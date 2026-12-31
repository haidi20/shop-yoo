#!/usr/bin/env bash
# Regenerates the Swift bindings checked in under iosApp/Generated/ReportFFI.
#
# `report_ffi.swift` is committed because Xcode compiles it as a source file;
# it must be regenerated whenever the Rust interface changes, and forgetting
# leaves the app calling a symbol the static library no longer exports.
#
#   tools/ios-build/generate-bindings.sh
set -euo pipefail

export PATH="$HOME/.cargo/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
lib="$repo_root/rust-core/target/aarch64-apple-ios-sim/release/libreport_ffi.a"
out="$repo_root/iosApp/Generated/ReportFFI"

if [ ! -f "$lib" ]; then
    echo "Belum ada $lib; jalankan tools/ios-build/build-report-ffi.sh lebih dulu" >&2
    exit 1
fi

before=$(shasum -a 256 "$out/report_ffi.swift" 2>/dev/null | cut -d' ' -f1 || true)

# `uniffi-bindgen` runs `cargo metadata` in the current directory, so the
# command has to start from the workspace root, not from the repo root.
cd "$repo_root/rust-core"
cargo run \
    -q -p report-ffi --features cli --bin uniffi-bindgen -- \
    generate --library "$lib" --language swift --out-dir "$out"

after=$(shasum -a 256 "$out/report_ffi.swift" | cut -d' ' -f1)
if [ "$before" = "$after" ]; then
    echo "Binding Swift tidak berubah"
else
    echo "Binding Swift diperbarui di $out"
fi
