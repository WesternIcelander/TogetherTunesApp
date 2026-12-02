#!/usr/bin/env bash
# Measures the iOS app's scrolling in a Release build, on a connected iPhone or iPad or on a simulator.
#
# It builds the TogetherTunes-iOS-ScrollPerf scheme for testing in the Release configuration (the shared framework
# in release too), with three additions for the measurement only: TT_TEST_HOOKS (the debug builds' -tokenSignIn /
# -openLink, so the UI test signs in without the browser), the bundle id io.siggi.togethertunes.scrollperf (a
# separate app beside the installed TogetherTunes, whose servers, accounts and media it never touches) and an ATS
# exception for plain http:// (TT_ALLOW_HTTP, apple/scripts/set-version.sh; the test server has no HTTPS, and a
# device refuses http:// to the Mac's address without it). Then it runs a test server (tools/testserver.sh; for a
# device on this Mac's network address, --lan), makes the 300-entry "Long Playlist" and 40 public rooms
# there (tools/android-scrollperf.py --lists-only), and runs ScrollPerfUITests:
# flings over the long playlist, the Rooms list and the queue, without and with something playing, measured by
# XCTest (hitch time ratio, hitches, frame rate; the app's CPU time). The numbers are printed per test (averages of
# the iterations) and written as JSON next to the result bundle.
#
# Usage: tools/ios-scrollperf.sh [options]
#
#   --device NAME        a connected iPhone or iPad (name, UDID or identifier as `xcrun devicectl list devices`
#                        shows it). Signed with the team from apple/Local.xcconfig. The device must be on the same
#                        network as this Mac, unlocked, with Developer Mode and Settings > Developer > Enable UI
#                        Automation on. The first run asks on the device for local network access (the test taps
#                        Allow).
#   --simulator NAME     a simulator instead (default "iPad Pro 13-inch (M5)" when no --device is given); it shows
#                        CPU-side causes, not the GPU's, and XCTest records only the CPU metrics there (no hitches)
#   --lan ADDR           this Mac's address the device reaches (default: the address of the interface of the
#                        default route; when the Mac has two addresses on one subnet, e.g. Ethernet and Wi-Fi, only
#                        one may be reachable: on Siggi's Mac 172.23.54.2 (en6), not 172.23.54.119 (en0))
#   --only NAME          run only this test of ScrollPerfUITests (repeatable), e.g. test3PlaylistPlaying
#   --no-build           reuse the last build
#   --keep-app           leave the measurement app installed afterwards (default: it is removed with its runner)
#   --out DIR            where the logs, the result bundle and the JSON go (default: build/ios-scrollperf/<time>)
#   -h, --help           this text
set -u

APP_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
SELF="$APP_ROOT/tools/ios-scrollperf.sh"
APP_ID="io.siggi.togethertunes.scrollperf"
RUNNER_ID="io.siggi.togethertunes.uitests.xctrunner"

usage() { sed -n '/^# Usage:/,/^#   -h, --help/s/^# \{0,1\}//p' "$SELF"; }
log() { echo "ios-scrollperf: $*" >&2; }
die() { log "$*"; exit 1; }

# --- the run under the test server (called by the script itself) -------------------------------
if [ "${1:-}" = "--run" ]; then
  shift
  dest="$1"; xctestrun="$2"; out="$3"; shift 3
  /usr/bin/python3 -I "$APP_ROOT/tools/android-scrollperf.py" --lists-only || exit 1
  m="$TOGETHERTUNES_TEST_MANIFEST"
  body="$(/usr/bin/python3 -I -c 'import json,sys;u=json.load(open(sys.argv[1]))["users"]["A"];print(json.dumps({"username":u["username"],"password":u["password"]}))' "$m")"
  token="$(curl -s -X POST -H 'Content-Type: application/json' --data "$body" "$TOGETHERTUNES_TEST_BASE_URL/api/auth/token" \
    | /usr/bin/python3 -I -c 'import json,sys;print(json.load(sys.stdin)["token"])')" || { echo "no token" >&2; exit 1; }
  playlist="$(curl -s -H "Authorization: Bearer $token" "$TOGETHERTUNES_TEST_BASE_URL/api/playlists" \
    | /usr/bin/python3 -I -c 'import json,sys;print([p["id"] for p in json.load(sys.stdin)["items"] if p["name"]=="Long Playlist"][0])')" \
    || { echo "no Long Playlist" >&2; exit 1; }
  export TEST_RUNNER_TT_UITEST_BASE_URL="$TOGETHERTUNES_TEST_BASE_URL"
  export TEST_RUNNER_TT_UITEST_TOKEN="$token"
  export TEST_RUNNER_TT_UITEST_LONG_PLAYLIST="$playlist"
  rm -rf "$out/scrollperf.xcresult"
  xcodebuild test-without-building -xctestrun "$xctestrun" -destination "$dest" "$@" \
    -resultBundlePath "$out/scrollperf.xcresult" > "$out/test.log" 2>&1
  exit $?
fi

device=""
simulator=""
lan=""
only=()
build=1
keep_app=""
out=""
while [ $# -gt 0 ]; do
  case "$1" in
    --device) [ $# -ge 2 ] || { usage >&2; exit 2; }; device="$2"; shift ;;
    --simulator) [ $# -ge 2 ] || { usage >&2; exit 2; }; simulator="$2"; shift ;;
    --lan) [ $# -ge 2 ] || { usage >&2; exit 2; }; lan="$2"; shift ;;
    --only) [ $# -ge 2 ] || { usage >&2; exit 2; }; only+=("-only-testing:TogetherTunesUITests-iOS/ScrollPerfUITests/$2"); shift ;;
    --no-build) build= ;;
    --keep-app) keep_app=1 ;;
    --out) [ $# -ge 2 ] || { usage >&2; exit 2; }; out="$2"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
  esac
  shift
done
[ -n "$device" ] && [ -n "$simulator" ] && die "--device or --simulator, not both"
[ ${#only[@]} -gt 0 ] || only=("-only-testing:TogetherTunesUITests-iOS/ScrollPerfUITests")

if [ -z "$out" ]; then out="$APP_ROOT/build/ios-scrollperf/$(date +%Y%m%d-%H%M%S)"; fi
case "$out" in /*) ;; *) out="$PWD/$out" ;; esac
mkdir -p "$out" || die "can't make $out"
dd="$APP_ROOT/apple/build/scrollperf"

# --- the destination ----------------------------------------------------------------------------
booted=""
if [ -n "$device" ]; then
  json="$(mktemp -t ios-scrollperf)" || die "mktemp failed"
  xcrun devicectl list devices --quiet --json-output "$json" >/dev/null 2>&1 || die "xcrun devicectl list devices failed"
  read -r dev_id dev_udid <<<"$(/usr/bin/python3 -I - "$json" "$device" <<'EOF'
import json, sys
want = sys.argv[2]
for d in json.load(open(sys.argv[1])).get("result", {}).get("devices", []):
    hw = d.get("hardwareProperties", {})
    if hw.get("reality") != "physical":
        continue
    if want in (d.get("identifier"), hw.get("udid"), d.get("deviceProperties", {}).get("name")):
        print(d.get("identifier"), hw.get("udid")); break
EOF
)"
  rm -f "$json"
  [ -n "${dev_udid:-}" ] || die "no connected device \"$device\" (xcrun devicectl list devices)"
  dest="id=$dev_udid"
  platform="iphoneos"
  if [ -z "$lan" ]; then
    ifc="$(route -n get default 2>/dev/null | awk '/interface:/ { print $2 }')"
    [ -n "$ifc" ] && lan="$(ipconfig getifaddr "$ifc" 2>/dev/null)"
  fi
  [ -n "$lan" ] || die "no network address for the device to reach this Mac (--lan ADDR)"
  server_args=(--lan "$lan")
  build_dest='generic/platform=iOS'
else
  [ -n "$simulator" ] || simulator="iPad Pro 13-inch (M5)"
  info="$(xcrun simctl list devices available -j | /usr/bin/python3 -I -c '
import json, sys
name = sys.argv[1]
for runtime, devs in sorted(json.load(sys.stdin)["devices"].items(), reverse=True):
    if "iOS" not in runtime: continue
    for d in devs:
        if d["name"] == name or d["udid"] == name:
            print(d["udid"], d["state"]); sys.exit(0)
sys.exit(1)' "$simulator")" || die "no available iOS simulator named \"$simulator\""
  sim_udid="${info%% *}"
  if [ "${info#* }" = Shutdown ]; then booted="$sim_udid"; xcrun simctl boot "$sim_udid" >/dev/null 2>&1; fi
  dest="id=$sim_udid"
  platform="iphonesimulator"
  server_args=()
  build_dest='generic/platform=iOS Simulator'
fi

cleanup() {
  if [ -z "$keep_app" ]; then
    if [ -n "$device" ]; then
      xcrun devicectl device uninstall app --device "$dev_id" "$APP_ID" >/dev/null 2>&1
      xcrun devicectl device uninstall app --device "$dev_id" "$RUNNER_ID" >/dev/null 2>&1
    elif [ -n "${sim_udid:-}" ]; then
      xcrun simctl uninstall "$sim_udid" "$APP_ID" >/dev/null 2>&1
    fi
  fi
  [ -n "$booted" ] && xcrun simctl shutdown "$booted" >/dev/null 2>&1
}
trap cleanup EXIT
trap 'exit 130' INT TERM

# --- build --------------------------------------------------------------------------------------
if [ -n "$build" ]; then
  log "building for testing, Release (log: $out/build.log)…"
  ( cd "$APP_ROOT/apple" && xcodegen generate ) > "$out/build.log" 2>&1 || die "xcodegen failed, see $out/build.log"
  xcodebuild build-for-testing -project "$APP_ROOT/apple/TogetherTunes.xcodeproj" -scheme TogetherTunes-iOS-ScrollPerf \
    -configuration Release -destination "$build_dest" -derivedDataPath "$dd" -allowProvisioningUpdates \
    SWIFT_ACTIVE_COMPILATION_CONDITIONS=TT_TEST_HOOKS TT_APP_ID_SUFFIX=.scrollperf TT_ALLOW_HTTP=YES >> "$out/build.log" 2>&1 \
    || { grep -E "error:" "$out/build.log" | head -20 >&2; die "build-for-testing failed, see $out/build.log"; }
fi
xctestrun="$(ls -t "$dd"/Build/Products/TogetherTunes-iOS-ScrollPerf_*"$platform"*.xctestrun 2>/dev/null | head -1)"
[ -n "$xctestrun" ] || die "no .xctestrun for $platform in $dd/Build/Products (run without --no-build)"

# --- run ----------------------------------------------------------------------------------------
log "measuring on ${device:-$simulator} (log: $out/test.log)…"
"$APP_ROOT/tools/testserver.sh" ${server_args[@]+"${server_args[@]}"} -- "$SELF" --run "$dest" "$xctestrun" "$out" "${only[@]}" \
  > "$out/server.log" 2>&1
rc=$?

# --- the numbers --------------------------------------------------------------------------------
if [ -d "$out/scrollperf.xcresult" ]; then
  xcrun xcresulttool get test-results metrics --path "$out/scrollperf.xcresult" > "$out/metrics-raw.json" 2>/dev/null
  /usr/bin/python3 -I - "$out/metrics-raw.json" "$out/metrics.json" <<'EOF'
import json, sys
try:
    raw = json.load(open(sys.argv[1]))
except (OSError, ValueError):
    print("no metrics in the result bundle"); sys.exit(0)
rows = []
for test in raw if isinstance(raw, list) else [raw]:
    name = test.get("testIdentifier", "?").split("/")[-1].rstrip("()")
    for run in test.get("testRuns", []):
        metrics = {}
        for m in run.get("metrics", []):
            values = m.get("measurements") or []
            if values:
                metrics[m.get("displayName", m.get("identifier", "?"))] = {
                    "unit": m.get("unitOfMeasurement", ""), "mean": sum(values) / len(values), "values": values}
        rows.append({"test": name, "device": run.get("device", {}).get("deviceName", ""), "metrics": metrics})
json.dump(rows, open(sys.argv[2], "w"), indent=1)
for r in rows:
    print("== %s (%s)" % (r["test"], r["device"]))
    for k, v in sorted(r["metrics"].items()):
        print("   %-55s %10.3f %s   (%s)" % (k, v["mean"], v["unit"], ", ".join("%.3g" % x for x in v["values"])))
EOF
fi
grep -E "^Test Case '.*' (passed|failed|skipped)" "$out/test.log" 2>/dev/null | sed 's/^/   /'
[ "$rc" = 0 ] || { log "the run failed (exit $rc); the end of the logs:"; tail -15 "$out/test.log" "$out/server.log" >&2 2>/dev/null; }
log "output in $out"
exit $rc
