#!/usr/bin/env bash
# Runs the iOS tests on the iPhone and the iPad simulators at the same time, each against its own
# test server.
#
# It builds once (xcodegen generate, then xcodebuild build-for-testing of the TogetherTunes-iOS
# scheme), then runs test-without-building on each device in parallel. Every device gets its own
# tools/testserver.sh server (its own fixture copy and port, so the devices never share alice's rooms
# or sound), with alice's token and the fixture's item ids in its TEST_RUNNER_TT_UITEST_* environment.
# At the end it prints one summary per device: passed, failed (with the failed tests), skipped, the
# idle stalls (XCUITest's "App animations complete notification not received"; the tests attach the
# app's animation dump for them), and the paths of the log, the result bundle and the attachments.
#
# Usage: tools/ios-uitests.sh [options]
#
#   --device iphone|ipad|both   which simulators (default both)
#   --iphone NAME               the iPhone simulator (default "iPhone 17")
#   --ipad NAME                 the iPad simulator (default "iPad Pro 13-inch (M5)")
#   --only-testing ID           passed on as -only-testing:ID (repeatable), e.g.
#                               TogetherTunesUITests-iOS/SidebarUITests/testHideAndShowInLandscape
#   --skip-testing ID           passed on as -skip-testing:ID (repeatable)
#   --store                     the store build (PLAN.md A12): the Debug build with APP_STORE and shared's store
#                               build (TT_STORE_BUILD=YES), in its own DerivedData; without --only-testing it runs
#                               StoreBuildUITests (the other tests expect the link features)
#   --serial                    run the devices one after the other instead of in parallel
#   --no-build                  reuse the last build-for-testing (in this checkout's DerivedData: under
#                               $TMPDIR/tt-ios-uitests/, or tt-ios-uitests-<worktree>-<hash>/ from a git worktree)
#   --out DIR                   where logs, result bundles and attachments go (default: a new dir
#                               under build/ios-uitests/ in the repository, git-ignored; inside the
#                               project so agents can read the results without a permission prompt)
#   -h, --help                  this text
#
# Without --only-testing the iPhone runs the whole scheme (the unit tests and the UI tests) and the
# iPad runs the UI tests (TogetherTunesUITests-iOS). Simulators the script boots are shut down at the
# end, and then their PosterBoard (wallpaper) store is deleted; the test servers are stopped on exit,
# also on failure or Ctrl-C. The exit status is 0 only when every device passed.
#
# Runs from two checkouts (git worktrees) at once are fine as long as they use different simulators
# (--iphone / --ipad): each checkout has its own DerivedData and output dir, each device its own test
# server on a free port. The server repository is found as tools/testserver.sh finds it (TT_SERVER_ROOT).
set -u

APP_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
SELF="$APP_ROOT/tools/ios-uitests.sh"

usage() { sed -n '/^# Usage:/,/^# server on a free port/s/^# \{0,1\}//p' "$SELF"; }
log() { echo "ios-uitests: $*" >&2; }
die() { log "$*"; exit 1; }

# --- one device's run (called by the script itself under tools/testserver.sh) --------------------
if [ "${1:-}" = "--run-device" ]; then
  shift
  name="$1"; udid="$2"; xctestrun="$3"; out="$4"; shift 4
  m="$TOGETHERTUNES_TEST_MANIFEST"
  read -r user pass <<<"$(/usr/bin/python3 -I -c 'import json,sys;u=json.load(open(sys.argv[1]))["users"]["A"];print(u["username"],u["password"])' "$m")"
  body="$(/usr/bin/python3 -I -c 'import json,sys;print(json.dumps({"username":sys.argv[1],"password":sys.argv[2]}))' "$user" "$pass")"
  token="$(curl -s -X POST -H 'Content-Type: application/json' --data "$body" "$TOGETHERTUNES_TEST_BASE_URL/api/auth/token" \
    | /usr/bin/python3 -I -c 'import json,sys;print(json.load(sys.stdin)["token"])')" || { echo "no token" >&2; exit 1; }
  # Bob's token too (ServersUITests signs in a second account with it).
  read -r user_b pass_b <<<"$(/usr/bin/python3 -I -c 'import json,sys;u=json.load(open(sys.argv[1]))["users"]["B"];print(u["username"],u["password"])' "$m")"
  body_b="$(/usr/bin/python3 -I -c 'import json,sys;print(json.dumps({"username":sys.argv[1],"password":sys.argv[2]}))' "$user_b" "$pass_b")"
  token_b="$(curl -s -X POST -H 'Content-Type: application/json' --data "$body_b" "$TOGETHERTUNES_TEST_BASE_URL/api/auth/token" \
    | /usr/bin/python3 -I -c 'import json,sys;print(json.load(sys.stdin)["token"])')" || { echo "no token" >&2; exit 1; }
  export TEST_RUNNER_TT_UITEST_TOKEN_B="$token_b"
  item() { /usr/bin/python3 -I -c 'import json,sys;print(json.load(open(sys.argv[1]))["items"][sys.argv[2]]["id"])' "$m" "$1"; }
  export TEST_RUNNER_TT_UITEST_BASE_URL="$TOGETHERTUNES_TEST_BASE_URL"
  export TEST_RUNNER_TT_UITEST_TOKEN="$token"
  TEST_RUNNER_TT_UITEST_SONG="$(item audioCover)"; export TEST_RUNNER_TT_UITEST_SONG
  TEST_RUNNER_TT_UITEST_SONG2="$(item audioNoCover)"; export TEST_RUNNER_TT_UITEST_SONG2
  TEST_RUNNER_TT_UITEST_MV="$(item mvLandscape)"; export TEST_RUNNER_TT_UITEST_MV
  TEST_RUNNER_TT_UITEST_MOVIE="$(item movie)"; export TEST_RUNNER_TT_UITEST_MOVIE
  TEST_RUNNER_TT_UITEST_CLIP="$(item uncategorized)"; export TEST_RUNNER_TT_UITEST_CLIP
  # Files for UploadsUITests to "pick" (the system's document picker can't be driven): a short song, a short video
  # and a 24 MB video (three 8 MiB chunks; uploaded with the app in the background). Made with ffmpeg; without it
  # those tests skip.
  media="$out/$name-upload-media"
  if command -v ffmpeg >/dev/null 2>&1 && mkdir -p "$media" \
    && ffmpeg -v error -y -f lavfi -i "sine=frequency=440:duration=3" "$media/upload song.wav" \
    && ffmpeg -v error -y -f lavfi -i "testsrc2=s=320x180:r=30:d=2" -f lavfi -i "sine=frequency=660:duration=2" \
         -c:v libx264 -pix_fmt yuv420p -c:a aac -shortest "$media/upload clip.mp4" \
    && ffmpeg -v error -y -f lavfi -i "nullsrc=s=640x360:r=30:d=5,geq=random(1)*255:128:128" -f lavfi -i "sine=frequency=550:duration=5" \
         -c:v libx264 -pix_fmt yuv420p -b:v 40M -maxrate 40M -bufsize 10M -c:a aac -shortest "$media/upload big.mp4"; then
    export TEST_RUNNER_TT_UITEST_UPLOAD_DIR="$media"
  fi
  xcrun simctl uninstall "$udid" io.siggi.togethertunes >/dev/null 2>&1
  rm -rf "$out/$name.xcresult"
  xcodebuild test-without-building -xctestrun "$xctestrun" -destination "id=$udid" "$@" \
    -resultBundlePath "$out/$name.xcresult" > "$out/$name.log" 2>&1
  exit $?
fi

device=both
iphone_name="iPhone 17"
ipad_name="iPad Pro 13-inch (M5)"
only=()
skip=()
serial=
store=
build=1
out=
while [ $# -gt 0 ]; do
  case "$1" in
    --device) [ $# -ge 2 ] || { usage >&2; exit 2; }; device="$2"; shift ;;
    --iphone) [ $# -ge 2 ] || { usage >&2; exit 2; }; iphone_name="$2"; shift ;;
    --ipad) [ $# -ge 2 ] || { usage >&2; exit 2; }; ipad_name="$2"; shift ;;
    --only-testing) [ $# -ge 2 ] || { usage >&2; exit 2; }; only+=("-only-testing:$2"); shift ;;
    --skip-testing) [ $# -ge 2 ] || { usage >&2; exit 2; }; skip+=("-skip-testing:$2"); shift ;;
    --serial) serial=1 ;;
    --store) store=1 ;;
    --no-build) build= ;;
    --out) [ $# -ge 2 ] || { usage >&2; exit 2; }; out="$2"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
  esac
  shift
done
case "$device" in iphone|ipad|both) ;; *) usage >&2; exit 2 ;; esac

base="${TMPDIR:-/tmp}"; base="${base%/}/tt-ios-uitests"
# A git worktree of this repository (e.g. .worktrees/<name>/) gets its own DerivedData, so runs from two
# checkouts at once don't build into (or test from) the same one; the main checkout keeps the plain name.
if [ "$(git -C "$APP_ROOT" rev-parse --path-format=absolute --git-dir 2>/dev/null)" \
    != "$(git -C "$APP_ROOT" rev-parse --path-format=absolute --git-common-dir 2>/dev/null)" ]; then
  base="$base-$(basename "$APP_ROOT" | tr -c 'A-Za-z0-9_.\n-' '_')-$(printf '%s' "$APP_ROOT" | cksum | cut -d' ' -f1)"
fi
dd="$base/DerivedData"
# The store build (--store): its own DerivedData, so the full build stays usable with --no-build.
store_settings=()
if [ -n "$store" ]; then
  dd="$base/DerivedData-store"
  store_settings=(TT_STORE_BUILD=YES "SWIFT_ACTIVE_COMPILATION_CONDITIONS=DEBUG APP_STORE")
  [ ${#only[@]} -gt 0 ] || only=("-only-testing:TogetherTunesUITests-iOS/StoreBuildUITests")
fi
if [ -z "$out" ]; then out="$APP_ROOT/build/ios-uitests/$(date +%Y%m%d-%H%M%S)"; fi
case "$out" in /*) ;; *) out="$PWD/$out" ;; esac
mkdir -p "$out" || die "can't make $out"

# --- the simulators -----------------------------------------------------------------------------
udid_of() {
  xcrun simctl list devices available -j | /usr/bin/python3 -I -c '
import json, sys
name = sys.argv[1]
for runtime, devs in sorted(json.load(sys.stdin)["devices"].items(), reverse=True):
    if "iOS" not in runtime: continue
    for d in devs:
        if d["name"] == name or d["udid"] == name:
            print(d["udid"], d["state"]); sys.exit(0)
sys.exit(1)' "$1"
}
names=(); udids=(); booted=()
add_device() { # label name default-args
  local info
  info="$(udid_of "$2")" || die "no available iOS simulator named \"$2\" (xcrun simctl list devices)"
  names+=("$1"); udids+=("${info%% *}")
  if [ "${info#* }" = Shutdown ]; then booted+=("${info%% *}"); fi
}
[ "$device" != ipad ] && add_device iphone "$iphone_name"
[ "$device" != iphone ] && add_device ipad "$ipad_name"

# PosterBoard (the wallpaper service) keeps snapshots of the wallpaper in
# data/Library/Application Support/PRBPosterExtensionDataStore and never prunes them: every round (boots,
# rotations, appearance changes) adds hundreds of MB, up to tens of GB per simulator, and a large store
# makes PosterBoard crash ("PosterBoard quit unexpectedly"). No setting or launch argument stops it from
# writing (none is documented, and the runtime's PosterBoard frameworks have no defaults key for it), so
# after shutting a simulator down the script deletes that store; PosterBoard makes a fresh one with the
# default wallpaper on the next boot. Only that folder, only for the devices this run booted and shut
# down, with the device's data path resolved by UDID from xcrun simctl list -j.
poster_store() { # udid -> the device's PRBPosterExtensionDataStore path (fails when it can't be resolved)
  local u="$1" data
  [[ "$u" =~ ^[0-9A-F]{8}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{12}$ ]] || return 1
  data="$(xcrun simctl list devices -j | /usr/bin/python3 -I -c '
import json, sys
for devs in json.load(sys.stdin)["devices"].values():
    for d in devs:
        if d["udid"] == sys.argv[1] and d.get("dataPath"):
            print(d["dataPath"]); sys.exit(0)
sys.exit(1)' "$u")" || return 1
  case "$data" in */Devices/"$u"/data) ;; *) return 1 ;; esac
  [ -d "$data" ] || return 1
  echo "$data/Library/Application Support/PRBPosterExtensionDataStore"
}
freed=()   # "udid kB" for each cleaned device
shutdown_devices() { # shuts the booted devices down, then deletes their PosterBoard store
  local u store state kb i
  for u in "${booted[@]:-}"; do
    [ -n "$u" ] || continue
    xcrun simctl shutdown "$u" >/dev/null 2>&1
    for i in $(seq 1 30); do
      state="$(udid_of "$u")"; state="${state#* }"
      [ "$state" = Shutdown ] && break
      sleep 1
    done
    if [ "$state" != Shutdown ]; then log "$u didn't shut down; its PosterBoard store is left alone"; continue; fi
    store="$(poster_store "$u")" || { log "no data path for $u; its PosterBoard store is left alone"; continue; }
    kb=0
    if [ -d "$store" ]; then
      kb="$(du -sk "$store" 2>/dev/null | cut -f1)"; kb="${kb:-0}"
      rm -rf "$store"
    fi
    freed+=("$u $kb")
  done
  booted=()
}
pids=()
cleanup() {
  for p in "${pids[@]:-}"; do [ -n "$p" ] && kill "$p" 2>/dev/null; done
  for p in "${pids[@]:-}"; do [ -n "$p" ] && wait "$p" 2>/dev/null; done
  shutdown_devices
}
trap cleanup EXIT
trap 'exit 130' INT TERM

# --- build once ---------------------------------------------------------------------------------
if [ -n "$build" ]; then
  log "building for testing (log: $out/build.log)…"
  ( cd "$APP_ROOT/apple" && xcodegen generate ) > "$out/build.log" 2>&1 || die "xcodegen failed, see $out/build.log"
  xcodebuild build-for-testing -project "$APP_ROOT/apple/TogetherTunes.xcodeproj" -scheme TogetherTunes-iOS \
    -destination 'generic/platform=iOS Simulator' -derivedDataPath "$dd" ${store_settings[@]+"${store_settings[@]}"} >> "$out/build.log" 2>&1 \
    || { grep -E "error:" "$out/build.log" | head -20 >&2; die "build-for-testing failed, see $out/build.log"; }
fi
xctestrun="$(ls -t "$dd"/Build/Products/TogetherTunes-iOS_*iphonesimulator*.xctestrun 2>/dev/null | head -1)"
[ -n "$xctestrun" ] || die "no .xctestrun in $dd/Build/Products (run without --no-build)"

# The server jar and the fixture are built (when stale) once here, so the parallel servers don't race.
log "preparing the test server…"
"$APP_ROOT/tools/testserver.sh" -- true > "$out/testserver-prepare.log" 2>&1 \
  || die "tools/testserver.sh failed, see $out/testserver-prepare.log"

for u in "${booted[@]:-}"; do [ -n "$u" ] && xcrun simctl boot "$u" >/dev/null 2>&1; done

# --- run ----------------------------------------------------------------------------------------
start=$(date +%s)
run_one() { # index
  local i="$1" args=()
  if [ ${#only[@]} -gt 0 ]; then args=("${only[@]}")
  elif [ "${names[$i]}" = ipad ]; then args=("-only-testing:TogetherTunesUITests-iOS"); fi
  [ ${#skip[@]} -gt 0 ] && args+=("${skip[@]}")
  "$APP_ROOT/tools/testserver.sh" --no-build -- "$SELF" --run-device "${names[$i]}" "${udids[$i]}" "$xctestrun" "$out" \
    ${args[@]+"${args[@]}"} > "$out/${names[$i]}-server.log" 2>&1
  echo $? > "$out/${names[$i]}.status"
}
for i in "${!names[@]}"; do
  log "testing on ${names[$i]} (${udids[$i]}), log $out/${names[$i]}.log"
  if [ -n "$serial" ]; then run_one "$i"; else run_one "$i" & pids+=($!); fi
done
for p in "${pids[@]:-}"; do [ -n "$p" ] && wait "$p"; done
pids=()
secs=$(( $(date +%s) - start ))
shutdown_devices

# --- summary ------------------------------------------------------------------------------------
status=0
for i in "${!names[@]}"; do
  n="${names[$i]}"; l="$out/$n.log"
  rc="$(cat "$out/$n.status" 2>/dev/null || echo 1)"
  [ "$rc" = 0 ] || status=1
  passed=$(grep -cE "^Test Case '.*' passed" "$l" 2>/dev/null); passed=${passed:-0}
  failed=$(grep -cE "^Test Case '.*' failed" "$l" 2>/dev/null); failed=${failed:-0}
  skipped=$(grep -cE "^Test Case '.*' skipped" "$l" 2>/dev/null); skipped=${skipped:-0}
  stalls=$(grep -c "animations complete notification not received" "$l" 2>/dev/null); stalls=${stalls:-0}
  att="$out/$n-uitest-attachments"
  rm -rf "$att"
  if [ -d "$out/$n.xcresult" ]; then
    xcrun xcresulttool export attachments --path "$out/$n.xcresult" --output-path "$att" >/dev/null 2>&1 || att="(none)"
  else att="(none)"; fi
  echo
  echo "== ${names[$i]} (${udids[$i]}): exit $rc, $passed passed, $failed failed, $skipped skipped, $stalls idle stall(s)"
  grep -E "^Test Case '.*' failed" "$l" 2>/dev/null | sed "s/^Test Case '\(.*\)' failed.*/   failed: \1/"
  grep -h "AnimationWatch: .* idle stall" "$l" 2>/dev/null | sed 's/.*AnimationWatch: /   stall: /'
  if [ "$rc" != 0 ] && [ "$passed$failed$skipped" = 000 ]; then
    echo "   no tests ran; the end of the logs:"; tail -5 "$l" "$out/$n-server.log" 2>/dev/null | sed 's/^/   /'
  fi
  echo "   log: $l"
  echo "   result bundle: $out/$n.xcresult"
  echo "   attachments: $att"
  cleaned=
  for f in "${freed[@]:-}"; do
    if [ "${f%% *}" = "${udids[$i]}" ]; then
      cleaned=1
      echo "   PosterBoard store: deleted after shutdown, freed $(( ${f#* } / 1024 )) MB"
    fi
  done
  [ -n "$cleaned" ] || echo "   PosterBoard store: not cleaned (the simulator was already running and is left running)"
done
echo
echo "ios-uitests: $(( secs / 60 )) min $(( secs % 60 )) s for the tests ($([ -n "$serial" ] && echo serial || echo parallel)); output in $out"
exit $status
