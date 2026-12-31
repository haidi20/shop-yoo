#!/usr/bin/env bash
# Runs the iOS gate that CI and a local machine can share: version parity first,
# then the Xcode unit tests on an available iPhone simulator.
#
#   tools/ios-build/ci-test.sh              # newest available iPhone simulator
#   IOS_SIMULATOR="iPhone 17 Pro" tools/ios-build/ci-test.sh
#
# The simulator is picked by UDID, not by name: hosted runners lag behind the
# newest Xcode, and a name that does not exist makes `xcodebuild` fail with a
# message that reads like a build error.
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

"$repo_root/tools/ios-build/sync-version.sh" --check

if [ -z "${IOS_SIMULATOR:-}" ]; then
    udid=$(xcrun simctl list devices available \
        | sed -n 's/^ *\(iPhone[^(]*[^ (]\) *(\([0-9A-F-]\{36\}\)) *(.*$/\2/p' \
        | head -n 1)
    if [ -z "$udid" ]; then
        echo "Tidak ada simulator iPhone yang tersedia" >&2
        xcrun simctl list devices available >&2
        exit 1
    fi
    destination="id=$udid"
    echo "Simulator: $(xcrun simctl list devices available | grep "$udid" | sed 's/^ *//')"
else
    destination="platform=iOS Simulator,name=$IOS_SIMULATOR"
    echo "Simulator: $IOS_SIMULATOR"
fi

# The KMP build phase inside Xcode needs a JDK on PATH.
if [ -z "${JAVA_HOME:-}" ]; then
    for candidate in /opt/homebrew/opt/openjdk@17 /usr/local/opt/openjdk@17 \
        /Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home; do
        if [ -d "$candidate" ]; then
            export JAVA_HOME="$candidate"
            break
        fi
    done
fi

cd "$repo_root/iosApp"
if [ ! -d ShopYoo.xcodeproj ]; then
    echo "ShopYoo.xcodeproj belum ada; jalankan: xcodegen generate --spec project.yml" >&2
    exit 1
fi

# A stale result bundle makes xcodebuild refuse to start.
rm -rf build/ShopYooTests.xcresult

xcodebuild test \
    -project ShopYoo.xcodeproj \
    -scheme ShopYoo \
    -configuration Debug \
    -sdk iphonesimulator \
    -destination "$destination" \
    -derivedDataPath build/DerivedData \
    -resultBundlePath build/ShopYooTests.xcresult
