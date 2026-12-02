#!/usr/bin/env bash
# Builds the app and installs it on a connected device of your own.
#
# Usage: tools/install-device.sh ios|android [--release|--profile] [--device NAME] [-h|--help]
#
#   ios       builds TogetherTunes-iOS for a device (xcodebuild, generic/platform=iOS,
#             -allowProvisioningUpdates; Debug) and installs it with `xcrun devicectl device install app`
#             on the connected iPhone or iPad. Needs apple/Local.xcconfig with your team (README.md,
#             "Signing for your own devices") and that team's Apple account signed in to Xcode
#             (Settings > Accounts). devicectl only reaches iOS 17 and newer; an older device (iOS 15/16)
#             connected by USB is installed with Apple Configurator's cfgutil when that is installed,
#             otherwise run the app from Xcode on it.
#   android   ./gradlew :androidApp:installDebug on the connected phone (USB debugging).
#
#   --release       (ios) the Release configuration instead of Debug, signed for development with the same
#                   team (the same app: it replaces a Debug build in place, data kept), for judging how smooth
#                   the app is (Debug builds of SwiftUI and the shared framework are much slower)
#   --profile       (android) the `profile` build instead of debug: release-like (not debuggable, R8),
#                   signed with the debug key, for judging how smooth the app is (debug builds of Compose
#                   are much slower). It replaces a debug build in place (same key, data kept).
#
#   --device NAME   the device to install on (a name, UDID or identifier as `xcrun devicectl list
#                   devices` / `adb devices` shows it); needed when more than one is connected
#   -h, --help      this text
set -u

APP_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"

log() { echo "install-device: $*" >&2; }
die() { log "$*"; exit 1; }
usage() { sed -n '/^# Usage:/,/^# *-h, --help/s/^# \{0,1\}//p' "${BASH_SOURCE[0]}"; }

PLATFORM=""
DEVICE=""
PROFILE=""
RELEASE=""
while [ $# -gt 0 ]; do
  case "$1" in
    ios|android) PLATFORM="$1" ;;
    --profile) PROFILE=1 ;;
    --release) RELEASE=1 ;;
    --device) [ $# -ge 2 ] || die "--device needs a name"; DEVICE="$2"; shift ;;
    --device=*) DEVICE="${1#--device=}" ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
  esac
  shift
done
[ -n "$PLATFORM" ] || { usage >&2; exit 2; }
[ -z "$RELEASE" ] || [ "$PLATFORM" = ios ] || die "--release is for ios (android: --profile)"
[ -z "$PROFILE" ] || [ "$PLATFORM" = android ] || die "--profile is for android (ios: --release)"

# --- iOS -------------------------------------------------------------------------------------------

ios_no_device() {
  log "no iPhone or iPad found${DEVICE:+ matching \"$DEVICE\"}. Check that:"
  log "  - it is connected by USB (or on the same network after pairing once by USB), unlocked, and"
  log "    trusts this Mac (tap Trust on the device);"
  log "  - Developer Mode is on: Settings > Privacy & Security > Developer Mode (iOS 16 and newer;"
  log "    it appears once the device has been connected to Xcode; the device restarts);"
  log "  - Xcode has prepared it: open Xcode > Window > Devices and Simulators once."
  exit 1
}

# Physical iOS devices that devicectl sees, one per line: identifier<TAB>udid<TAB>name<TAB>state.
ios_devicectl_devices() {
  local json
  json="$(mktemp -t install-device)" || return 1
  if ! xcrun devicectl list devices --quiet --json-output "$json" >/dev/null 2>&1; then
    rm -f "$json"; return 1
  fi
  /usr/bin/python3 -I - "$json" <<'EOF'
import json, sys
with open(sys.argv[1]) as f:
    devices = json.load(f).get("result", {}).get("devices", [])
for d in devices:
    hw = d.get("hardwareProperties", {})
    if hw.get("reality") != "physical" or hw.get("platform") not in ("iOS", "iPadOS"):
        continue
    conn = d.get("connectionProperties", {})
    if conn.get("pairingState") != "paired":
        continue
    state = d.get("deviceProperties", {}).get("developerModeStatus", "")
    print("\t".join([d.get("identifier", ""), hw.get("udid", ""),
                     d.get("deviceProperties", {}).get("name", ""), state or ""]))
EOF
  rm -f "$json"
}

# Devices connected to Apple Configurator's cfgutil (USB, any iOS version): ecid<TAB>udid<TAB>name.
CFGUTIL="/Applications/Apple Configurator.app/Contents/MacOS/cfgutil"
ios_cfgutil_devices() {
  [ -x "$CFGUTIL" ] || return 0
  "$CFGUTIL" --format JSON list 2>/dev/null | /usr/bin/python3 -I -c '
import json, sys
try:
    out = json.load(sys.stdin).get("Output", {})
except ValueError:
    sys.exit(0)
for ecid, d in out.items():
    print("\t".join([str(ecid), d.get("UDID", ""), d.get("name", d.get("deviceName", ""))]))
'
}

# Keeps the lines whose fields (but the last, for devicectl's state) match --device exactly.
filter_device() {
  if [ -z "$DEVICE" ]; then cat; return; fi
  awk -F '\t' -v want="$DEVICE" '{ for (i = 1; i <= 3; i++) if ($i == want) { print; next } }'
}

ios_build() {
  local dd="$APP_ROOT/apple/build/device"
  [ -f "$APP_ROOT/apple/Local.xcconfig" ] ||
    log "warning: apple/Local.xcconfig is missing, so no team is set and signing fails (README.md, \"Signing for your own devices\")."
  command -v xcodegen >/dev/null || die "xcodegen is missing (brew install xcodegen)"
  (cd "$APP_ROOT/apple" && xcodegen generate --quiet) || die "xcodegen generate failed"
  local config=Debug
  [ -n "$RELEASE" ] && config=Release
  log "building TogetherTunes-iOS for a device ($config)…"
  # Release here is still signed for development (the team's development certificate and profile, as Debug), so
  # it installs on your own registered devices; App Store / TestFlight signing is tools/release.sh's.
  xcodebuild -project "$APP_ROOT/apple/TogetherTunes.xcodeproj" -scheme TogetherTunes-iOS -configuration "$config" \
    -destination 'generic/platform=iOS' -derivedDataPath "$dd" -allowProvisioningUpdates build >&2 ||
    die "the device build failed (see above). \"No Account for Team\": sign in to Xcode > Settings > Accounts with the team's Apple account."
  APP_PATH="$dd/Build/Products/$config-iphoneos/TogetherTunes.app"
  [ -d "$APP_PATH" ] || die "the build made no $APP_PATH"
}

install_ios() {
  local found count line id name state
  found="$(ios_devicectl_devices | filter_device)"
  count="$(printf '%s' "$found" | grep -c . || true)"
  if [ "$count" -gt 1 ]; then
    log "more than one device is connected; pick one with --device NAME:"
    printf '%s\n' "$found" | awk -F '\t' '{ printf "  %s (%s)\n", $3, $2 }' >&2
    exit 2
  fi
  if [ "$count" -eq 1 ]; then
    line="$found"
    id="$(printf '%s' "$line" | cut -f1)"
    name="$(printf '%s' "$line" | cut -f3)"
    state="$(printf '%s' "$line" | cut -f4)"
    if [ "$state" = "disabled" ]; then
      die "Developer Mode is off on $name: turn it on in Settings > Privacy & Security > Developer Mode (the device restarts), then run this again."
    fi
    ios_build
    log "installing on $name…"
    xcrun devicectl device install app --device "$id" "$APP_PATH" >&2 || die "devicectl couldn't install the app on $name"
    log "installed on $name. Open TogetherTunes there (the first time: Settings > General > VPN & Device Management, trust the developer)."
    return
  fi

  # Older devices (iOS 15/16) aren't reachable through devicectl; cfgutil installs over USB.
  found="$(ios_cfgutil_devices | filter_device)"
  count="$(printf '%s' "$found" | grep -c . || true)"
  [ "$count" -ge 1 ] || ios_no_device
  if [ "$count" -gt 1 ]; then
    log "more than one device is connected; pick one with --device NAME:"
    printf '%s\n' "$found" | awk -F '\t' '{ printf "  %s (%s)\n", $3, $2 }' >&2
    exit 2
  fi
  local ecid ipa tmp
  ecid="$(printf '%s' "$found" | cut -f1)"
  name="$(printf '%s' "$found" | cut -f3)"
  ios_build
  tmp="$(mktemp -d -t install-device)" || die "mktemp failed"
  mkdir -p "$tmp/Payload" && cp -R "$APP_PATH" "$tmp/Payload/" || die "couldn't copy the app"
  ipa="$tmp/TogetherTunes.ipa"
  (cd "$tmp" && /usr/bin/zip -qry "$ipa" Payload) || die "couldn't pack the app"
  log "installing on $name with Apple Configurator…"
  "$CFGUTIL" --ecid "$ecid" install-app "$ipa" >&2 || { rm -rf "$tmp"; die "cfgutil couldn't install the app on $name"; }
  rm -rf "$tmp"
  log "installed on $name."
}

# --- Android ---------------------------------------------------------------------------------------

find_adb() {
  local sdk=""
  if [ -f "$APP_ROOT/local.properties" ]; then
    sdk="$(sed -n 's/^sdk\.dir=//p' "$APP_ROOT/local.properties" | tail -1)"
  fi
  for candidate in "${sdk:+$sdk/platform-tools/adb}" "${ANDROID_HOME:+$ANDROID_HOME/platform-tools/adb}" \
      "${ANDROID_SDK_ROOT:+$ANDROID_SDK_ROOT/platform-tools/adb}" "$HOME/Library/Android/sdk/platform-tools/adb" \
      "$(command -v adb 2>/dev/null)"; do
    [ -n "$candidate" ] && [ -x "$candidate" ] && { echo "$candidate"; return 0; }
  done
  return 1
}

install_android() {
  local adb devices count unauthorized
  adb="$(find_adb)" || die "adb not found (Android SDK platform-tools; sdk.dir in local.properties or ANDROID_HOME)"
  devices="$("$adb" devices | sed '1d' | awk -F '\t' 'NF >= 2')"
  unauthorized="$(printf '%s\n' "$devices" | awk -F '\t' '$2 == "unauthorized" { print $1 }')"
  devices="$(printf '%s\n' "$devices" | awk -F '\t' '$2 == "device" { print $1 }')"
  if [ -n "$DEVICE" ]; then
    devices="$(printf '%s\n' "$devices" | awk -v want="$DEVICE" '$1 == want')"
  fi
  count="$(printf '%s' "$devices" | grep -c . || true)"
  if [ "$count" -eq 0 ]; then
    if [ -n "$unauthorized" ]; then
      log "the phone ($unauthorized) hasn't allowed this computer yet: unlock it and accept \"Allow USB debugging?\"."
      exit 1
    fi
    log "no Android device found${DEVICE:+ matching \"$DEVICE\"}. Check that:"
    log "  - USB debugging is on: Settings > About phone, tap Build number seven times (Developer options),"
    log "    then Settings > System > Developer options > USB debugging;"
    log "  - the phone is connected by USB (a data cable), unlocked, and allowed this computer"
    log "    (\"Allow USB debugging?\"); \`adb devices\` lists it as \"device\"."
    exit 1
  fi
  if [ "$count" -gt 1 ]; then
    log "more than one device is connected; pick one with --device SERIAL:"
    printf '%s\n' "$devices" | sed 's/^/  /' >&2
    exit 2
  fi
  local variant=Debug
  [ -n "$PROFILE" ] && variant=Profile
  log "installing the $(echo "$variant" | tr 'A-Z' 'a-z') build on $devices…"
  (cd "$APP_ROOT" && ANDROID_SERIAL="$devices" ./gradlew ":androidApp:install$variant") || die "install$variant failed"
  log "installed on $devices."
}

case "$PLATFORM" in
  ios) install_ios ;;
  android) install_android ;;
esac
