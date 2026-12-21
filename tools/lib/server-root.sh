# Sourced by the tools (not run on its own): finds the TogetherTunes server repository.
#
# tt_server_root APP_ROOT sets SERVER_ROOT (absolute, symlinks resolved) and returns 0, or prints why
# it can't and returns 1. In order:
#
#   1. TT_SERVER_ROOT, when set: the server repository wherever it is (it must be one).
#   2. APP_ROOT/.. : the app repository's main checkout lives in the server's root (TTApp/).
#   3. From a git worktree of the app repository (e.g. .worktrees/<name>/, where APP_ROOT/.. isn't the
#      server): the main checkout is the parent of the shared git dir (git rev-parse --git-common-dir),
#      and the server is the main checkout's parent.
#
# A directory counts as the server when it has pom.xml, web/src/ and tools/testenv/fixture.mjs.

tt_is_server_root() {
  [ -f "$1/pom.xml" ] && [ -d "$1/web/src" ] && [ -f "$1/tools/testenv/fixture.mjs" ]
}

tt_server_root() {
  local app="$1" dir common
  if [ -n "${TT_SERVER_ROOT:-}" ]; then
    dir="$(cd "$TT_SERVER_ROOT" 2>/dev/null && pwd -P)" \
      || { echo "TT_SERVER_ROOT=$TT_SERVER_ROOT isn't a directory" >&2; return 1; }
    tt_is_server_root "$dir" \
      || { echo "TT_SERVER_ROOT=$TT_SERVER_ROOT isn't the TogetherTunes server repository" >&2; return 1; }
    SERVER_ROOT="$dir"
    return 0
  fi
  dir="$(cd "$app/.." && pwd -P)"
  if tt_is_server_root "$dir"; then SERVER_ROOT="$dir"; return 0; fi
  common="$(git -C "$app" rev-parse --path-format=absolute --git-common-dir 2>/dev/null)" \
    && dir="$(cd "$common/../.." 2>/dev/null && pwd -P)" \
    && tt_is_server_root "$dir" \
    && { SERVER_ROOT="$dir"; return 0; }
  echo "the TogetherTunes server repository isn't next to $app (nor next to its main checkout); set TT_SERVER_ROOT" >&2
  return 1
}
