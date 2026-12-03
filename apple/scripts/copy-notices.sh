#!/bin/sh
# Xcode build phase (after the build, before signing): copies the app's third-party notices into its resources, where
# Settings → About → Third-party notices reads them (PLAN.md A12). :shared:generateThirdPartyNoticesIos / …Macos write
# them in the Gradle phase (shared/build/xcode-notices/<ios|macos>/THIRD-PARTY-NOTICES.txt).
set -e

case "$PLATFORM_NAME" in
    macosx) PLATFORM=macos ;;
    *) PLATFORM=ios ;;
esac
SRC="$SRCROOT/../shared/build/xcode-notices/$PLATFORM/THIRD-PARTY-NOTICES.txt"
if [ ! -f "$SRC" ]; then
    echo "error: $SRC is missing (the Gradle build phase writes it; was it skipped?)" >&2
    exit 1
fi
DEST="$TARGET_BUILD_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH"
mkdir -p "$DEST"
cp "$SRC" "$DEST/THIRD-PARTY-NOTICES.txt"
echo "Third-party notices: $DEST/THIRD-PARTY-NOTICES.txt"
