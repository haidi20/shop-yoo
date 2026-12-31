#!/usr/bin/env bash
# Keeps the iOS bundle version equal to `android/version.properties`.
#
# `android/version.properties` is the single source of truth: Android bumps it
# on every packaged build. Apple rejects an upload whose build number was
# already used, so a stale `CURRENT_PROJECT_VERSION` blocks TestFlight while a
# stale `MARKETING_VERSION` makes the receipt meta line disagree with Android.
#
#   tools/ios-build/sync-version.sh           # write the values into the project
#   tools/ios-build/sync-version.sh --check   # exit 1 when they differ (CI)
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
properties="$repo_root/android/version.properties"
project_yml="$repo_root/iosApp/project.yml"
pbxproj="$repo_root/iosApp/ShopYoo.xcodeproj/project.pbxproj"

die() {
    echo "sync-version: $*" >&2
    exit 1
}

[[ -f "$properties" ]] || die "missing $properties"
[[ -f "$project_yml" ]] || die "missing $project_yml"
[[ -f "$pbxproj" ]] || die "missing $pbxproj"

version_code="$(sed -n 's/^versionCode=//p' "$properties" | tr -d '[:space:]')"
version_name="$(sed -n 's/^versionName=//p' "$properties" | tr -d '[:space:]')"
[[ "$version_code" =~ ^[0-9]+$ ]] || die "versionCode is not a number: '$version_code'"
[[ "$version_name" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "versionName is not x.y.z: '$version_name'"

check() {
    local failed=0
    local yml_name yml_code pbx_name pbx_code

    yml_name="$(sed -n 's/^[[:space:]]*MARKETING_VERSION: "\(.*\)"$/\1/p' "$project_yml" | head -1)"
    yml_code="$(sed -n 's/^[[:space:]]*CURRENT_PROJECT_VERSION: "\(.*\)"$/\1/p' "$project_yml" | head -1)"
    pbx_name="$(sed -n 's/^[[:space:]]*MARKETING_VERSION = \(.*\);$/\1/p' "$pbxproj" | head -1)"
    pbx_code="$(sed -n 's/^[[:space:]]*CURRENT_PROJECT_VERSION = \(.*\);$/\1/p' "$pbxproj" | head -1)"

    [[ "$yml_name" == "$version_name" ]] \
        || { echo "sync-version: project.yml MARKETING_VERSION=$yml_name, expected $version_name" >&2; failed=1; }
    [[ "$yml_code" == "$version_code" ]] \
        || { echo "sync-version: project.yml CURRENT_PROJECT_VERSION=$yml_code, expected $version_code" >&2; failed=1; }
    [[ "$pbx_name" == "$version_name" ]] \
        || { echo "sync-version: pbxproj MARKETING_VERSION=$pbx_name, expected $version_name" >&2; failed=1; }
    [[ "$pbx_code" == "$version_code" ]] \
        || { echo "sync-version: pbxproj CURRENT_PROJECT_VERSION=$pbx_code, expected $version_code" >&2; failed=1; }

    if [[ $failed -ne 0 ]]; then
        echo "sync-version: jalankan tools/ios-build/sync-version.sh" >&2
        exit 1
    fi
    echo "sync-version: iOS $version_name ($version_code) matches android/version.properties"
}

if [[ "${1:-}" == "--check" ]]; then
    check
    exit 0
fi
[[ $# -eq 0 ]] || die "usage: sync-version.sh [--check]"

# `project.yml` is the checked-in spec, so it is the line edited by hand.
# `xcodegen` (when installed) then regenerates the project from it, which keeps
# the two files from drifting; without it the matching `pbxproj` lines are
# rewritten directly so the script still works on a bare machine.
python3 - "$project_yml" "$version_name" "$version_code" <<'PY'
import re
import sys

path, name, code = sys.argv[1:]
with open(path, encoding="utf-8") as handle:
    text = handle.read()
for pattern, repl in (
    (r'(?m)^(\s*MARKETING_VERSION: ")[^"]*(")$', rf"\g<1>{name}\g<2>"),
    (r'(?m)^(\s*CURRENT_PROJECT_VERSION: ")[^"]*(")$', rf"\g<1>{code}\g<2>"),
):
    text, count = re.subn(pattern, repl, text)
    if count == 0:
        sys.exit(f"sync-version: no version line matched in {path}")
with open(path, "w", encoding="utf-8") as handle:
    handle.write(text)
PY

if command -v xcodegen >/dev/null 2>&1; then
    (cd "$repo_root/iosApp" && xcodegen generate --spec project.yml >/dev/null)
else
    python3 - "$pbxproj" "$version_name" "$version_code" <<'PY'
import re
import sys

path, name, code = sys.argv[1:]
with open(path, encoding="utf-8") as handle:
    text = handle.read()
for pattern, repl in (
    (r"(?m)^(\s*MARKETING_VERSION = )[^;]*(;)$", rf"\g<1>{name}\g<2>"),
    (r"(?m)^(\s*CURRENT_PROJECT_VERSION = )[^;]*(;)$", rf"\g<1>{code}\g<2>"),
):
    text, count = re.subn(pattern, repl, text)
    if count == 0:
        sys.exit(f"sync-version: no version line matched in {path}")
with open(path, "w", encoding="utf-8") as handle:
    handle.write(text)
PY
fi

check
