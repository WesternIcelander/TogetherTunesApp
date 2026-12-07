#!/bin/sh
# Xcode build phase (after the build, before signing): writes the app's version from gradle.properties (app.version /
# app.build; shared/build/xcode-version/version.env, written by the Gradle phase) into the built app's Info.plist as
# CFBundleShortVersionString and CFBundleVersion. One place for every app's version (PLAN.md A11).
set -e

ENV_FILE="$SRCROOT/../shared/build/xcode-version/version.env"
if [ ! -f "$ENV_FILE" ]; then
    echo "error: $ENV_FILE is missing (the Gradle build phase writes it; was it skipped?)" >&2
    exit 1
fi
VERSION="$(sed -n 's/^TT_APP_VERSION=//p' "$ENV_FILE")"
BUILD="$(sed -n 's/^TT_APP_BUILD=//p' "$ENV_FILE")"
if [ -z "$VERSION" ] || [ -z "$BUILD" ]; then
    echo "error: no version in $ENV_FILE" >&2
    exit 1
fi
PLIST="$TARGET_BUILD_DIR/$INFOPLIST_PATH"
plutil -replace CFBundleShortVersionString -string "$VERSION" "$PLIST"
plutil -replace CFBundleVersion -string "$BUILD" "$PLIST"
echo "Version $VERSION ($BUILD)"

# A test build (TT_TEST_BUILD=YES; PLAN.md A12, "Test builds tell when a newer test build is uploaded"): this build's
# number (`git rev-list --count HEAD`) and commit for the update notice, compared with version.json's. TT_TEST_BUILD_NUMBER
# and TT_TEST_BUILD_COMMIT give them for a build outside a git checkout.
if [ "${TT_TEST_BUILD:-}" = YES ]; then
    TB_NUMBER="${TT_TEST_BUILD_NUMBER:-$(git -C "$SRCROOT/.." rev-list --count HEAD 2>/dev/null || true)}"
    TB_COMMIT="${TT_TEST_BUILD_COMMIT:-$(git -C "$SRCROOT/.." rev-parse --short=7 HEAD 2>/dev/null || true)}"
    case "$TB_NUMBER" in
        ''|*[!0-9]*) echo "error: no test build number (git rev-list --count HEAD, or TT_TEST_BUILD_NUMBER)" >&2; exit 1 ;;
    esac
    if [ -z "$TB_COMMIT" ]; then
        echo "error: no test build commit (git rev-parse --short=7 HEAD, or TT_TEST_BUILD_COMMIT)" >&2
        exit 1
    fi
    plutil -replace TTTestBuild -integer "$TB_NUMBER" "$PLIST"
    plutil -replace TTTestBuildCommit -string "$TB_COMMIT" "$PLIST"
    echo "Test build $TB_NUMBER ($TB_COMMIT)"
fi

# tools/ios-scrollperf.sh's measurement build only (TT_ALLOW_HTTP=YES on its xcodebuild command line, with the bundle
# id .scrollperf; never a build that ships): plain http:// to the test server on this Mac's network address, which the
# app's ATS (no exception) refuses otherwise ("Could not reach the server").
if [ "${TT_ALLOW_HTTP:-}" = YES ]; then
    plutil -replace NSAppTransportSecurity -json '{"NSAllowsArbitraryLoads":true}' "$PLIST"
    echo "ATS: arbitrary loads allowed (measurement build)"
fi
