#!/usr/bin/env bash
# Runs a throwaway TogetherTunes server for the apps' tests.
#
# It builds the server jar in the server repository (../, see TT_SERVER_ROOT below) when it is missing
# or older than the server's sources, builds the server's test fixture (tools/testenv/fixture.mjs there:
# users alice and bob, a room, playlists, likes, media of every type) when it is missing or out of date,
# copies the fixture's data dir and manifest into a fresh temp dir, and starts the server there on a free
# port. It never reads or writes the server's config.json or data/ (the server gets its own config file
# with --config), and it never runs the server on its .testenv/ itself.
#
# Usage: tools/testserver.sh [options] [-- command [args...]]
#
#   Without a command, it prints the base URL and the manifest path and runs until Ctrl-C (or
#   SIGTERM). With a command, it runs the command with TOGETHERTUNES_TEST_BASE_URL and
#   TOGETHERTUNES_TEST_MANIFEST set, stops the server afterwards and exits with the command's status.
#   Either way the server is stopped and the temp dir removed when the script ends, also when the
#   process that started the script goes away (e.g. a Gradle daemon that was killed).
#
#   --build            always rebuild the server jar (mvn package -DskipTests in the server repository)
#   --no-build         never build the jar (fails when it is missing)
#   --rebuild-fixture  rebuild the server's test fixture even when it is up to date
#   --port N           listen on port N instead of a free one
#   --lan ADDR         listen on this Mac's address ADDR (e.g. its Wi-Fi address) instead of 127.0.0.1 and use
#                      http://ADDR:port as the base URL, so a phone or tablet on the same network reaches it (a
#                      device measurement, tools/ios-scrollperf.sh). The fixture's users have known passwords:
#                      only on a network you trust, and only while the run lasts
#   --info-file FILE   once the server is up, write baseUrl=… and manifest=… (Java properties) to FILE
#   --keep             keep the temp dir (server.log, config.json, the data copy) afterwards
#   -h, --help         this text
#
# The server repository: TT_SERVER_ROOT when set, else ../ (this repository's parent), else, from a git
# worktree of this repository (e.g. .worktrees/<name>/), the parent of the main checkout (found with
# git rev-parse --git-common-dir). Worktrees of one main checkout share that server, its jar and its
# fixture (the fixture builder locks; jar builds are serialised with a lock in /tmp).
#
# Needs JDK 21 (JAVA_HOME, else /usr/libexec/java_home -v 21 on macOS, else java on the PATH), Maven
# for building the jar, ffmpeg for building the fixture, and curl. Node is the one the server's
# build downloads (web/node/node in the server repository), else node on the PATH.
set -u

APP_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
. "$APP_ROOT/tools/lib/server-root.sh"

log() { echo "testserver: $*" >&2; }
die() { log "$*"; exit 1; }
usage() { sed -n '/^# Usage:/,/^# build downloads/s/^# \{0,1\}//p' "${BASH_SOURCE[0]}"; }

build=auto
rebuild_fixture=
port=
info_file=
host=127.0.0.1
keep=
cmd=()
while [ $# -gt 0 ]; do
  case "$1" in
    --build) build=always ;;
    --no-build) build=never ;;
    --rebuild-fixture) rebuild_fixture=--rebuild ;;
    --port) [ $# -ge 2 ] || { usage >&2; exit 2; }; port="$2"; shift ;;
    --info-file) [ $# -ge 2 ] || { usage >&2; exit 2; }; info_file="$2"; shift ;;
    --lan) [ $# -ge 2 ] || { usage >&2; exit 2; }; host="$2"; shift ;;
    --keep) keep=1 ;;
    -h|--help) usage; exit 0 ;;
    --) shift; cmd=("$@"); break ;;
    *) usage >&2; exit 2 ;;
  esac
  shift
done

tt_server_root "$APP_ROOT" || exit 1
JAR="$SERVER_ROOT/target/TogetherTunes-1.0-SNAPSHOT.jar"
FIXTURE="$SERVER_ROOT/.testenv"
case "$info_file" in ''|/*) ;; *) info_file="$PWD/$info_file" ;; esac

# --- JDK 21 ------------------------------------------------------------------------------------
if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
  JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
  [ -n "$JAVA_HOME" ] && export JAVA_HOME
fi
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then JAVA="$JAVA_HOME/bin/java"; else JAVA=java; fi

# --- the server jar ----------------------------------------------------------------------------
jar_stale() {
  [ -f "$JAR" ] || return 0
  [ -n "$(find "$SERVER_ROOT/pom.xml" "$SERVER_ROOT/src/main" "$SERVER_ROOT/web/src" \
    -type f -newer "$JAR" -print -quit 2>/dev/null)" ]
}
# Runs from several checkouts (worktrees) of this repository share the server's target/: one build at a
# time, under a lock dir in /tmp (not $TMPDIR, which callers may set per run; named after the server's path).
# A lock whose owner is gone is stale.
JAR_LOCK="/tmp/tt-testserver-jar-$(printf '%s' "$SERVER_ROOT" | cksum | cut -d' ' -f1).lock"
jar_lock() {
  local waited=0 owner
  until mkdir "$JAR_LOCK" 2>/dev/null; do
    owner="$(cat "$JAR_LOCK/pid" 2>/dev/null)"
    if [ -n "$owner" ] && ! kill -0 "$owner" 2>/dev/null; then rm -rf "$JAR_LOCK"; continue; fi
    [ "$waited" = 0 ] && log "waiting for another run's server build (${owner:-?})…"
    waited=$((waited + 1))
    [ "$waited" -le 1800 ] || die "the server build lock $JAR_LOCK was held for 15 minutes"
    sleep 0.5
  done
  echo $$ > "$JAR_LOCK/pid"
}
jar_unlock() { rm -rf "$JAR_LOCK"; }
if [ "$build" = always ] || { [ "$build" = auto ] && jar_stale; }; then
  jar_lock
  # Another run may have built it while this one waited.
  if [ "$build" = always ] || jar_stale; then
    log "building the server jar (mvn package -DskipTests in $SERVER_ROOT)…"
    (cd "$SERVER_ROOT" && mvn -q package -DskipTests) >&2 || { jar_unlock; die "mvn package -DskipTests failed"; }
  fi
  jar_unlock
fi
[ -f "$JAR" ] || die "no server jar at $JAR (run without --no-build)"

# --- Node and the fixture ----------------------------------------------------------------------
if [ -x "$SERVER_ROOT/web/node/node" ]; then NODE="$SERVER_ROOT/web/node/node"; else NODE=node; fi
command -v "$NODE" >/dev/null 2>&1 || die "no Node: build the server once (mvn package) or put node on the PATH"
# The fixture builder only builds the jar itself when it is missing, which was handled above.
"$NODE" "$SERVER_ROOT/tools/testenv/fixture.mjs" $rebuild_fixture >&2 || die "building the server's test fixture failed"

# --- the copy, cleanup -------------------------------------------------------------------------
WORK="$(mktemp -d "${TMPDIR:-/tmp}/tt-testserver.XXXXXX")" || die "can't create a temp dir"
WORK="$(cd "$WORK" && pwd -P)"
server_pid=
cmd_pid=
cleanup() {
  trap - EXIT INT TERM HUP
  for pid in $cmd_pid $server_pid; do
    kill -TERM "$pid" 2>/dev/null || continue
    for _ in 1 2 3 4 5 6 7 8 9 10; do kill -0 "$pid" 2>/dev/null || break; sleep 0.5; done
    kill -KILL "$pid" 2>/dev/null
    wait "$pid" 2>/dev/null
  done
  if [ -n "$keep" ]; then log "kept $WORK"; else rm -rf "$WORK"; fi
  [ -n "$info_file" ] && rm -f "$info_file"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP
parent=$PPID

if [ "$(uname)" = Darwin ]; then
  cp -cR "$FIXTURE/data" "$WORK/data" 2>/dev/null || { rm -rf "$WORK/data"; cp -R "$FIXTURE/data" "$WORK/data"; }
else
  cp -R "$FIXTURE/data" "$WORK/data"
fi || die "copying the fixture's data dir failed"
cp "$FIXTURE/manifest.json" "$WORK/manifest.json" || die "copying the fixture's manifest failed"
MANIFEST="$WORK/manifest.json"

# --- the server --------------------------------------------------------------------------------
# A copy of the jar: the server's own session may rebuild ../target while this one runs (classes loaded
# later would then come from the new jar and fail, NoClassDefFoundError).
if [ "$(uname)" = Darwin ]; then cp -c "$JAR" "$WORK/server.jar" 2>/dev/null || cp "$JAR" "$WORK/server.jar"; else cp "$JAR" "$WORK/server.jar"; fi \
  || die "copying the server jar failed"
if [ -z "$port" ]; then
  port="$("$NODE" -e "const s=require('net').createServer();s.listen(0,'127.0.0.1',()=>{console.log(s.address().port);s.close()})")" \
    || die "can't find a free port"
fi
BASE="http://$host:$port"
cat > "$WORK/config.json" <<EOF
{
  "http": { "bind": "$host", "port": $port, "publicBaseUrl": "$BASE" },
  "data": { "dir": "$WORK/data" }
}
EOF
# Without TOGETHERTUNES_* from the caller's environment, so only this config applies.
unset_args=()
for v in $(env | sed -n 's/^\(TOGETHERTUNES_[A-Za-z0-9_]*\)=.*/\1/p'); do unset_args+=(-u "$v"); done
(cd "$WORK" && exec env ${unset_args[@]+"${unset_args[@]}"} "$JAVA" -jar "$WORK/server.jar" --config "$WORK/config.json") \
  > "$WORK/server.log" 2>&1 < /dev/null &
server_pid=$!

deadline=$(( $(date +%s) + 90 ))
until [ "$(curl -s -o /dev/null -w '%{http_code}' --max-time 2 "$BASE/api/server-info")" = 200 ]; do
  if ! kill -0 "$server_pid" 2>/dev/null; then
    tail -n 40 "$WORK/server.log" >&2
    die "the server exited during startup"
  fi
  if [ "$(date +%s)" -gt "$deadline" ]; then
    tail -n 40 "$WORK/server.log" >&2
    die "the server didn't answer on $BASE within 90 s"
  fi
  sleep 0.2
done

echo "testserver: base URL $BASE"
echo "testserver: manifest $MANIFEST"
echo "testserver: log $WORK/server.log"
if [ -n "$info_file" ]; then
  printf 'baseUrl=%s\nmanifest=%s\nlog=%s\n' "$BASE" "$MANIFEST" "$WORK/server.log" > "$info_file.tmp.$$" \
    && mv "$info_file.tmp.$$" "$info_file" || die "can't write $info_file"
fi

# --- run until done ----------------------------------------------------------------------------
# Polls (instead of a plain `wait`) so it also ends when the starting process is gone.
alive() { kill -0 "$1" 2>/dev/null; }
if [ ${#cmd[@]} -gt 0 ]; then
  TOGETHERTUNES_TEST_BASE_URL="$BASE" TOGETHERTUNES_TEST_MANIFEST="$MANIFEST" "${cmd[@]}" &
  cmd_pid=$!
  while alive "$cmd_pid" && alive "$server_pid" && alive "$parent"; do sleep 0.5; done
  if alive "$cmd_pid"; then
    alive "$server_pid" || { tail -n 40 "$WORK/server.log" >&2; log "the server exited"; }
    exit 1
  fi
  wait "$cmd_pid"
  status=$?
  cmd_pid=
  exit "$status"
fi
log "running; Ctrl-C stops the server"
while alive "$server_pid" && alive "$parent"; do sleep 0.5; done
if ! alive "$server_pid"; then
  tail -n 40 "$WORK/server.log" >&2
  die "the server exited"
fi
