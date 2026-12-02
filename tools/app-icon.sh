#!/usr/bin/env bash
# Builds the app icons (Apple, Android, desktop) from the web's logo (../web/static/img/logo-flat.svg) with
# tools/app-icon.py: see its header for what it writes. Rerun it after the logo changes and commit what it writes.
# It never edits ../. Needs rsvg-convert and ImageMagick (brew install librsvg imagemagick) and iconutil (macOS).
#
# Usage: tools/app-icon.sh
set -eu
APP_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
WEB_IMG="$APP_ROOT/../web/static/img"
case "${1:-}" in -h|--help) sed -n '2,6p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;; esac
[ -f "$WEB_IMG/logo-flat.svg" ] || { echo "app-icon: no logo in $WEB_IMG" >&2; exit 1; }
PY=/usr/bin/python3; [ -x "$PY" ] || PY=python3
exec "$PY" -I "$APP_ROOT/tools/app-icon.py" "$WEB_IMG" "$APP_ROOT"
