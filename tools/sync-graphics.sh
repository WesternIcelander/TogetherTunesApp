#!/usr/bin/env bash
# Copies Siggi's icons and missing-cover pictures from the web (../web/static/img/icons/*.svg and
# ../web/static/img/cover/*.png) into the apps and converts them (tools/sync-graphics.py):
#
#   - Compose (ui-compose/src/commonMain/composeResources/drawable/): ic_<name>.xml vector drawables,
#     flattened from the SVGs' <defs>/<use> and tinted by the content colour; cover_<kind>_light.png and
#     cover_<kind>_dark.png, picked by the theme.
#   - Apple (apple/App/Assets.xcassets/): Icons/ic_<name> as SVGs (Preserve Vector Data, template
#     rendering), Covers/cover_<kind> with Any and Dark appearances.
#   - The logo (../web/static/img/logo128.png and logo-flat.svg): Compose logo_colour.png and
#     logo_flat.xml, Apple Logo/logo_colour (original) and Logo/logo_flat (template).
#
# Rerun it after the web's graphics change and commit what it writes. It never edits ../.
#
# Usage: tools/sync-graphics.sh
set -eu
APP_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
case "${1:-}" in -h|--help) sed -n '2,15p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;; esac
# The server repository: TT_SERVER_ROOT, else ../, else from a git worktree the main checkout's parent.
. "$APP_ROOT/tools/lib/server-root.sh"
tt_server_root "$APP_ROOT" || exit 1
WEB_IMG="$SERVER_ROOT/web/static/img"
[ -d "$WEB_IMG/icons" ] && [ -d "$WEB_IMG/cover" ] || { echo "sync-graphics: no graphics in $WEB_IMG" >&2; exit 1; }
PY=/usr/bin/python3; [ -x "$PY" ] || PY=python3
exec "$PY" -I "$APP_ROOT/tools/sync-graphics.py" "$WEB_IMG" "$APP_ROOT"
