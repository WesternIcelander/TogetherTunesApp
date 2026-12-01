#!/bin/bash
# Runs the desktop app's MPRIS test (MprisDbusTest) on Linux, from any machine with Docker: it compiles the tests here
# (./gradlew :desktopApp:linuxMprisCheckClasspath), then starts a Linux container (JDK 21) with its own session bus
# (dbus-daemon at a unix:path= address) and playerctl as a real MPRIS client, and runs the test there against the
# compiled classes and the Gradle cache, mounted read-only at the same paths.
#   tools/linux-mpris-check.sh [--no-build]
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$(pwd)
IMAGE=${MPRIS_CHECK_IMAGE:-eclipse-temurin:21-jdk}
if [ "${1:-}" = "--help" ]; then sed -n '2,6p' "$0"; exit 0; fi
if [ "${1:-}" != "--no-build" ]; then ./gradlew -q :desktopApp:linuxMprisCheckClasspath; fi
CP_FILE=desktopApp/build/linux-mpris-check/classpath.txt
[ -f "$CP_FILE" ] || { echo "linux-mpris-check: $CP_FILE missing (run without --no-build)" >&2; exit 1; }
GRADLE_HOME=${GRADLE_USER_HOME:-$HOME/.gradle}
docker run --rm \
    -v "$ROOT:$ROOT:ro" -v "$GRADLE_HOME:$GRADLE_HOME:ro" \
    -e CP="$(cat "$CP_FILE")" -e ROOT="$ROOT" \
    "$IMAGE" bash -euc '
        export DEBIAN_FRONTEND=noninteractive
        apt-get update -qq >/dev/null && apt-get install -y -qq dbus playerctl >/dev/null
        dbus-daemon --session --address=unix:path=/tmp/session-bus --fork --nopidfile
        export DBUS_SESSION_BUS_ADDRESS=unix:path=/tmp/session-bus MPRIS_PLAYERCTL=1
        java -Djava.awt.headless=true -cp "$CP" "$ROOT/tools/linux-mpris-check/RunTests.java" \
            io.siggi.togethertunes.desktop.media.MprisDbusTest io.siggi.togethertunes.desktop.media.MprisModelTest \
            2> >(grep -v -e "unknown enum constant" -e "org.apiguardian" -e "^[0-9]* warnings$" -e "^SLF4J" >&2)
    '
