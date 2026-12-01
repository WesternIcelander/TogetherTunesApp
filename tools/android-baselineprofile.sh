#!/usr/bin/env bash
# Regenerates the Android app's baseline profile on a running emulator (or a device on API 33+).
#
# Usage: tools/android-baselineprofile.sh [-h|--help]
#
#   Starts a test server (tools/testserver.sh), makes its long lists (tools/android-scrollperf.py
#   --lists-only: "Long Playlist" and many public rooms), forwards the server's port to the device
#   (adb reverse) and runs ./gradlew :androidApp:generateBaselineProfile, whose generator
#   (baselineprofile/, BaselineProfileGenerator) signs in as fixture user A with a code and records
#   startup, flinging the main lists and opening Now Playing. The profile lands in
#   androidApp/src/main/generated/baselineProfiles/ (commit it); the release and profile builds ship it.
#   Exactly one device must be in `adb devices` (ANDROID_SERIAL picks one of several).
set -u

APP_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
case "${1:-}" in
  -h|--help) sed -n '/^# Usage:/,/^#   Exactly/s/^# \{0,1\}//p' "${BASH_SOURCE[0]}"; exit 0 ;;
  "") ;;
  *) echo "usage: tools/android-baselineprofile.sh" >&2; exit 2 ;;
esac

if [ -z "${TOGETHERTUNES_TEST_BASE_URL:-}" ]; then
  exec "$APP_ROOT/tools/testserver.sh" -- "${BASH_SOURCE[0]}"
fi

command -v adb >/dev/null 2>&1 || PATH="$PATH:${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools"
set -e
cd "$APP_ROOT"
/usr/bin/python3 -I tools/android-scrollperf.py --lists-only

port="$(/usr/bin/python3 -I -c 'import sys, urllib.parse; print(urllib.parse.urlparse(sys.argv[1]).port)' "$TOGETHERTUNES_TEST_BASE_URL")"
read -r user password < <(/usr/bin/python3 -I -c 'import json, sys; u = json.load(open(sys.argv[1]))["users"]["A"]; print(u["username"], u["password"])' "$TOGETHERTUNES_TEST_MANIFEST")
adb reverse "tcp:$port" "tcp:$port"
trap 'adb reverse --remove "tcp:$port" >/dev/null 2>&1 || true' EXIT

./gradlew :androidApp:generateBaselineProfile --console=plain \
  -Pandroid.testInstrumentationRunnerArguments.ttBaseUrl="http://127.0.0.1:$port" \
  -Pandroid.testInstrumentationRunnerArguments.ttUser="$user" \
  -Pandroid.testInstrumentationRunnerArguments.ttPassword="$password"
