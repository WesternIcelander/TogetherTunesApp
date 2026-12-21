#!/usr/bin/env bash
# Runs the web trace recorder (tools/webtraces/record.mjs) with the server's downloaded Node
# (../web/node/node). When that Node isn't there yet (the server was never built), it builds the
# server once (mvn -q package -DskipTests in ../, which downloads it); record.mjs itself rebuilds
# when the compiled web modules are older than ../web/src. Arguments go to record.mjs (module names).
# Used by ./gradlew :shared:recordWebTraces. Never edits anything in ../.
# "../" is the server repository: TT_SERVER_ROOT, else ../, else from a git worktree the main checkout's
# parent (tools/lib/server-root.sh); it is passed on to record.mjs as TT_SERVER_ROOT.
set -eu

APP_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
. "$APP_ROOT/tools/lib/server-root.sh"
tt_server_root "$APP_ROOT" || exit 1
export TT_SERVER_ROOT="$SERVER_ROOT"
NODE="$SERVER_ROOT/web/node/node"

if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
  JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
  [ -n "$JAVA_HOME" ] && export JAVA_HOME
fi

if [ ! -x "$NODE" ]; then
  echo "webtraces: no Node in $SERVER_ROOT/web/node yet: building the server (mvn -q package -DskipTests)…" >&2
  (cd "$SERVER_ROOT" && mvn -q package -DskipTests) >&2
fi

cd "$APP_ROOT"
exec "$NODE" tools/webtraces/record.mjs "$@"
