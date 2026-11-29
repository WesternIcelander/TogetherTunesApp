#!/usr/bin/env bash
# Runs the web trace recorder (tools/webtraces/record.mjs) with the server's downloaded Node
# (../web/node/node). When that Node isn't there yet (the server was never built), it builds the
# server once (mvn -q package -DskipTests in ../, which downloads it); record.mjs itself rebuilds
# when the compiled web modules are older than ../web/src. Arguments go to record.mjs (module names).
# Used by ./gradlew :shared:recordWebTraces. Never edits anything in ../.
set -eu

APP_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
SERVER_ROOT="$(cd "$APP_ROOT/.." && pwd -P)"
NODE="$SERVER_ROOT/web/node/node"

[ -f "$SERVER_ROOT/pom.xml" ] || { echo "webtraces: the TogetherTunes server isn't in $SERVER_ROOT" >&2; exit 1; }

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
