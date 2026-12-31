#!/usr/bin/env bash
# Builds `ReportFFI.xcframework` with both the device and simulator slices.
#
# The app target links the static library through build phases (fast, Xcode
# picks the SDK from `SDK_NAME`), but an archive or a distributed build needs a
# single artifact that carries both slices. This script produces that:
#
#   tools/ios-build/build-report-ffi-xcframework.sh
#   # -> iosApp/build/ReportFFI/ReportFFI.xcframework
#
# The Swift bindings stay in iosApp/Generated/ReportFFI; only the C header and
# the module map travel inside the xcframework, so the module name is the same
# as the one the app imports.
set -euo pipefail

export PATH="$HOME/.cargo/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ios_app_dir="$repo_root/iosApp"
work_dir="$ios_app_dir/build/ReportFFI/xcframework-work"
output_dir="$ios_app_dir/build/ReportFFI"
output="$output_dir/ReportFFI.xcframework"
bindings_dir="$ios_app_dir/Generated/ReportFFI"

for target in aarch64-apple-ios aarch64-apple-ios-sim; do
    cargo build \
        --manifest-path "$repo_root/rust-core/Cargo.toml" \
        -p report-ffi \
        --target "$target" \
        --release
done

rm -rf "$work_dir"
mkdir -p "$work_dir/device" "$work_dir/simulator"

stage() {
    local target="$1" dest="$2"
    mkdir -p "$dest/lib" "$dest/include"
    cp "$repo_root/rust-core/target/$target/release/libreport_ffi.a" "$dest/lib/"
    cp "$bindings_dir/report_ffiFFI.h" "$dest/include/"
    cp "$bindings_dir/report_ffiFFI.modulemap" "$dest/include/module.modulemap"
}

stage aarch64-apple-ios "$work_dir/device"
stage aarch64-apple-ios-sim "$work_dir/simulator"

rm -rf "$output"
mkdir -p "$output_dir"
xcodebuild -create-xcframework \
    -library "$work_dir/device/lib/libreport_ffi.a" \
    -headers "$work_dir/device/include" \
    -library "$work_dir/simulator/lib/libreport_ffi.a" \
    -headers "$work_dir/simulator/include" \
    -output "$output"

echo "ReportFFI.xcframework:"
find "$output" -maxdepth 1 -mindepth 1 -type d -print | sed 's|^|  |'
