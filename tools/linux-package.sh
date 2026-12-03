#!/bin/bash
# Builds the desktop app's Linux packages (.deb and .rpm, PLAN.md A11) in Docker, from any machine: a Linux container
# (tools/linux-package/Dockerfile: Ubuntu 24.04, JDK 21, libmpv2) gets a copy of the working tree, collects libmpv
# (desktopApp/native/libmpv/collect-linux.sh) and runs `./gradlew :desktopApp:packageLinuxDeb :desktopApp:packageLinuxRpm`
# (no Android SDK needed). The packages land in desktopApp/build/linux-packages/<arch>/.
# --test then installs each package in a clean container (Ubuntu 24.04 for the .deb, Fedora for the .rpm; neither has
# libmpv), runs `TogetherTunes --self-test` (bundled libmpv, a short tone played through the app's player, trimmed
# runtime, SQLite, TLS) under a real non-C locale (de_DE.UTF-8, as on a desktop: libmpv refuses a non-C LC_NUMERIC
# unless the app resets it), checks that the menu entry registers the togethertunes: scheme and that the third-party
# notices are installed next to the app, and removes the package.
#   tools/linux-package.sh [--arch amd64|arm64] [--test] [--test-only]
# On a Linux machine without Docker, the same steps run directly: install the Dockerfile's packages, then
# desktopApp/native/libmpv/collect-linux.sh and the two Gradle tasks.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$(pwd)
ARCH=amd64
TEST=0
BUILD=1
while [ $# -gt 0 ]; do
    case "$1" in
        --arch) ARCH=$2; shift 2 ;;
        --test) TEST=1; shift ;;
        --test-only) TEST=1; BUILD=0; shift ;;
        --help) sed -n '2,12p' "$0"; exit 0 ;;
        *) echo "linux-package: unknown option $1" >&2; exit 2 ;;
    esac
done
case "$ARCH" in amd64|arm64) ;; *) echo "linux-package: --arch is amd64 or arm64" >&2; exit 2 ;; esac
OUT=$ROOT/desktopApp/build/linux-packages/$ARCH
IMAGE=togethertunes-linux-package:$ARCH

if [ $BUILD = 1 ]; then
    docker build --platform "linux/$ARCH" -t "$IMAGE" tools/linux-package
    rm -rf "$OUT"
    mkdir -p "$OUT"
    # The source is copied into the container (build outputs, Gradle state, the Apple project and local.properties with
    # this machine's SDK path left out); Gradle's cache lives in a Docker volume per architecture.
    docker run --rm --platform "linux/$ARCH" \
        -v "$ROOT:/src:ro" -v "$OUT:/out" -v "togethertunes-gradle-$ARCH:/root/.gradle" \
        "$IMAGE" bash -euc '
            mkdir -p /work
            tar -C /src --exclude=./plan --exclude=./apple --exclude=./local.properties --exclude=.gradle \
                --exclude=.kotlin --exclude=build --exclude=./desktopApp/native/libmpv/linux-x64 \
                --exclude=./desktopApp/native/libmpv/linux-arm64 -cf - . | tar -C /work -xf -
            cd /work
            desktopApp/native/libmpv/collect-linux.sh
            ./gradlew --no-daemon --console=plain -q :desktopApp:packageLinuxDeb :desktopApp:packageLinuxRpm \
                > /out/gradle.log 2>&1 || { tail -60 /out/gradle.log >&2; exit 1; }
            cp desktopApp/build/compose/binaries/main/deb/*.deb desktopApp/build/compose/binaries/main/rpm/*.rpm /out/
            du -sh desktopApp/native/libmpv/linux-*/ desktopApp/build/compose/binaries/main/app/TogetherTunes
        '
    ls -l "$OUT"
fi

if [ $TEST = 1 ]; then
    DEB=$(ls "$OUT"/*.deb | head -1)
    RPM=$(ls "$OUT"/*.rpm | head -1)
    # What every installed copy must show; the app's data folder is a throwaway one.
    CHECK='
        set -e
        # xdg-desktop-menu takes the first applications folder there is: /usr/local/share (Fedora) or /usr/share.
        desktop=$(ls /usr/local/share/applications/togethertunes-*.desktop /usr/share/applications/togethertunes-*.desktop 2>/dev/null | head -1)
        [ -n "$desktop" ] || { echo "menu entry not installed" >&2; exit 1; }
        echo "menu entry: $desktop"
        grep -q "^MimeType=x-scheme-handler/togethertunes;" "$desktop"
        grep -q "^Exec=.*/opt/togethertunes/bin/TogetherTunes %u" "$desktop"
        cache=$(dirname "$desktop")/mimeinfo.cache
        grep -q "x-scheme-handler/togethertunes=" "$cache"
        echo "scheme: registered ($(grep "x-scheme-handler/togethertunes=" "$cache"))"
        ls /opt/togethertunes/lib/app/resources/libmpv.so.2 >/dev/null
        if ldconfig -p | grep -q "libmpv.so.2 "; then echo "the system has libmpv: not a clean check" >&2; exit 1; fi
        # A desktop locale (C.UTF-8 does not count: its LC_NUMERIC is C-like and mpv accepts it).
        locale -a | grep -qix "de_DE\.utf-\?8" || { echo "de_DE.UTF-8 not generated" >&2; exit 1; }
        status=0
        LANG=de_DE.UTF-8 LC_ALL= TOGETHERTUNES_APP_DATA=/tmp/ttdata /opt/togethertunes/bin/TogetherTunes --self-test \
            > /tmp/selftest.log 2>&1 || status=$?
        cat /tmp/selftest.log
        [ $status = 0 ] || { echo "self-test failed ($status)" >&2; exit 1; }
        grep -q "^libmpv: OK (.*LC_NUMERIC de_DE.UTF-8 set to C)" /tmp/selftest.log \
            || { echo "self-test did not run under de_DE.UTF-8" >&2; exit 1; }
        grep -q "^playback: OK" /tmp/selftest.log
        # The third-party notices next to the app: the generated file with the Linux section and the bundled
        # packages, their copyright files and common licences, and the runtime'"'"'s own legal folder.
        res=/opt/togethertunes/lib/app/resources
        grep -q "^TogetherTunes for desktop: third-party notices" $res/THIRD-PARTY-NOTICES.txt
        grep -q "^libmpv, FFmpeg and their libraries (Linux)" $res/THIRD-PARTY-NOTICES.txt
        grep -q "^  libmpv2 .*(source: mpv " $res/THIRD-PARTY-NOTICES.txt
        grep -q "^--- GPL-2.0-or-later ---" $res/THIRD-PARTY-NOTICES.txt
        test -s $res/licenses/libmpv2.copyright
        test -s $res/licenses/libavcodec60.copyright
        test -s $res/licenses/common-licenses/GPL-2
        test -s /opt/togethertunes/lib/runtime/legal/java.base/LICENSE
        echo "notices: OK ($(ls $res/licenses/*.copyright | wc -l) copyright files)"
    '
    # A desktop has a menu folder (xdg-desktop-menu, which the install scripts call, needs it) and desktop-file-utils,
    # which updates the scheme handlers; the minimal images have neither.
    echo "== .deb on Ubuntu 24.04: $(basename "$DEB")"
    docker run --rm --platform "linux/$ARCH" -v "$OUT:/pkg:ro" ubuntu:24.04 bash -euc "
        export DEBIAN_FRONTEND=noninteractive
        apt-get update -qq >/dev/null
        apt-get install -y -qq desktop-file-utils locales >/dev/null
        locale-gen de_DE.UTF-8 >/dev/null
        mkdir -p /etc/xdg/menus /usr/share/applications /usr/share/desktop-directories
        apt-get install -y -qq /pkg/$(basename "$DEB") >/dev/null
        $CHECK
        apt-get remove -y -qq togethertunes >/dev/null
        test ! -e /opt/togethertunes/bin/TogetherTunes
        ! ls /usr/local/share/applications/togethertunes-* /usr/share/applications/togethertunes-* 2>/dev/null
        echo 'removed: OK'
    "
    echo "== .rpm on Fedora: $(basename "$RPM")"
    docker run --rm --platform "linux/$ARCH" -v "$OUT:/pkg:ro" fedora:latest bash -euc "
        dnf install -y -q desktop-file-utils glibc-langpack-de >/dev/null
        mkdir -p /etc/xdg/menus /usr/share/applications /usr/share/desktop-directories
        dnf install -y -q /pkg/$(basename "$RPM") >/dev/null 2>&1
        $CHECK
        dnf remove -y -q togethertunes >/dev/null
        test ! -e /opt/togethertunes/bin/TogetherTunes
        ! ls /usr/local/share/applications/togethertunes-* /usr/share/applications/togethertunes-* 2>/dev/null
        echo 'removed: OK'
    "
fi
