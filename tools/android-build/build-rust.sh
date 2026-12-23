#!/usr/bin/env bash
# Build the Rust core for Android and stage everything Gradle needs.
# macOS/Linux port of build-rust.ps1.
#
# Usage (from the repo root):
#   tools/android-build/build-rust.sh                 # Release (default)
#   tools/android-build/build-rust.sh Debug
#
# Outputs (all gitignored):
#   android/app/src/main/jniLibs/<abi>/libcore_ffi.so
#   android/app/src/main/jniLibs/<abi>/libc++_shared.so
#   android/app/build/generated/uniffi/kotlin/id/warung/monitor/core/core_ffi.kt
#
# Requires: rustup with the 1.96.0 toolchain, the three Android targets,
# ANDROID_NDK_HOME (or the usual SDK layout), and cargo-ndk 4.1.2.

set -euo pipefail

CONFIGURATION="${1:-Release}"
API_LEVEL="${API_LEVEL:-26}"

case "$CONFIGURATION" in
    Release|release) PROFILE="release"; RELEASE_FLAG="--release" ;;
    Debug|debug)     PROFILE="debug";   RELEASE_FLAG="" ;;
    *) echo "Usage: $0 [Release|Debug]" >&2; exit 2 ;;
esac

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
RUST_ROOT="$REPO_ROOT/rust-core"
JNI_LIBS="$REPO_ROOT/android/app/src/main/jniLibs"
BINDINGS_DIR="$REPO_ROOT/android/app/build/generated/uniffi/kotlin"

: "${ANDROID_HOME:=/opt/homebrew/share/android-commandlinetools}"
export ANDROID_HOME
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"

NDK_ROOT="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$NDK_ROOT" ]]; then
    NDK_ROOT="$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
if [[ -z "$NDK_ROOT" || ! -d "$NDK_ROOT" ]]; then
    echo "Android NDK not found. Install ndk;28.2.13676358 or set ANDROID_NDK_HOME." >&2
    exit 1
fi
export ANDROID_NDK_HOME="$NDK_ROOT"

TARGETS=(
    "arm64-v8a:aarch64-linux-android:aarch64-linux-android"
    "armeabi-v7a:armv7-linux-androideabi:arm-linux-androideabi"
    "x86_64:x86_64-linux-android:x86_64-linux-android"
)

pushd "$RUST_ROOT" >/dev/null

for entry in "${TARGETS[@]}"; do
    IFS=: read -r abi triple sysroot_triple <<< "$entry"
    echo "==> core-ffi $abi ($PROFILE)"
    cargo ndk -t "$abi" -P "$API_LEVEL" build -p core-ffi $RELEASE_FLAG

    source_lib="$RUST_ROOT/target/$triple/$PROFILE/libcore_ffi.so"
    if [[ ! -f "$source_lib" ]]; then
        echo "missing native library: $source_lib" >&2
        exit 1
    fi

    destination="$JNI_LIBS/$abi"
    mkdir -p "$destination"
    cp -f "$source_lib" "$destination/libcore_ffi.so"

    cxx_shared="$NDK_ROOT/toolchains/llvm/prebuilt/$(ls "$NDK_ROOT/toolchains/llvm/prebuilt" | head -1)/sysroot/usr/lib/$sysroot_triple/libc++_shared.so"
    if [[ -f "$cxx_shared" ]]; then
        cp -f "$cxx_shared" "$destination/libc++_shared.so"
    else
        echo "warning: libc++_shared.so not found for $abi" >&2
    fi
done

# UniFFI reads metadata from .symtab, which the release profile strips.
# Always generate bindings from an unstripped debug library.
echo "==> building unstripped library for binding generation"
cargo ndk -t arm64-v8a -P "$API_LEVEL" build -p core-ffi

echo "==> generating Kotlin bindings"
mkdir -p "$BINDINGS_DIR"
cargo run -q -p core-ffi --features cli --bin uniffi-bindgen -- generate \
    --library "target/aarch64-linux-android/debug/libcore_ffi.so" \
    --language kotlin \
    --out-dir "$BINDINGS_DIR" \
    --no-format

popd >/dev/null

echo "Rust core staged for Android."
echo "  jniLibs : $JNI_LIBS"
echo "  bindings: $BINDINGS_DIR"
