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

# tools/ios-scrollperf.sh's measurement build only (TT_ALLOW_HTTP=YES on its xcodebuild command line, with the bundle
# id .scrollperf; never a build that ships): plain http:// to the test server on this Mac's network address, which the
# app's ATS (no exception) refuses otherwise ("Could not reach the server").
if [ "${TT_ALLOW_HTTP:-}" = YES ]; then
    plutil -replace NSAppTransportSecurity -json '{"NSAllowsArbitraryLoads":true}' "$PLIST"
    echo "ATS: arbitrary loads allowed (measurement build)"
fi
