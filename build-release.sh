#!/usr/bin/env bash
#
# Builds the signed release AAB (Google Play) and APK (phone), and runs the unit tests.
#
#   bash build-release.sh          # with the current version
#   bash build-release.sh --bump   # first versionCode + 1 and versionName 1.6 -> 1.7
#
set -euo pipefail
cd "$(dirname "$0")"
gradle=app/build.gradle.kts

case "${1:-}" in
	"") ;;
	--bump) perl -pi -e 's/^(\s*versionCode = )(\d+)/$1.($2+1)/e; s/^(\s*versionName = "\d+\.)(\d+)"/$1.($2+1).q(")/e' "$gradle" ;;
	*) echo "Usage: bash build-release.sh [--bump]" >&2; exit 1 ;;
esac
code=$(sed -nE 's/^ *versionCode = ([0-9]+).*/\1/p' "$gradle")
name=$(sed -nE 's/^ *versionName = "([^"]+)".*/\1/p' "$gradle")
echo "==> Building $name ($code)"

if ! sh ./gradlew :app:bundleRelease :app:assembleRelease :app:testDebugUnitTest --parallel --console=plain; then
	echo "BUILD FAILED. The files in app/build/outputs may be OLD: do not upload them." >&2
	exit 1
fi

aab=app/build/outputs/bundle/release/app-release.aab
apk=app/build/outputs/apk/release/app-release.apk
grep -q "\"versionCode\": $code," app/build/outputs/apk/release/output-metadata.json || { echo "The APK is not version $code" >&2; exit 1; }
jarsigner -verify "$aab" | grep -q "jar verified" || { echo "The AAB is not signed" >&2; exit 1; }
echo
echo "==> READY: $name ($code)"
ls -lh "$aab" "$apk"
