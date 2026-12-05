#!/usr/bin/env bash
# Builds the release builds of the mobile and Mac apps (PLAN.md A11, "Mobile release builds").
#
# Usage: tools/release.sh android|android-store|ios|ios-sideload|macos|android-key [options] [-h|--help]
#
# Store builds (PLAN.md A12, "Store builds with no trace of the link features"): what goes to the App Store /
# TestFlight (ios) and to Google Play (android-store) is the store build, compiled without the features that make the
# server fetch media from another service (shared's and ui-compose's src/linkFeatures/store/, the Swift files left out
# by the AppStore configuration); tools/store-scan.py checks each for any trace of them (names, texts, server paths,
# JSON fields) and this script refuses to produce or upload one that fails it. The APK handed out
# (android), the sideload IPA (ios-sideload) and the Mac DMG (macos) are full builds.
#
#   android      the signed release APK handed out on GitHub (the full build; universal: one APK for every ABI) with
#                R8, into build/release/: TogetherTunes-<version>-<build>.apk, its R8 mapping (keep it: it turns stack
#                traces from that release back into names) and SHA-256 sums. Needs the release key (android-key
#                below), found through ~/.togethertunes/android-signing.properties or TOGETHERTUNES_ANDROID_SIGNING.
#                The key's certificate must match androidApp/release-cert.sha256 when that file exists.
#   android-store  the Google Play bundle: the store build (build type `store`) as a signed Android App Bundle,
#                TogetherTunes-<version>-<build>-play.aab, with its R8 mapping, signed with the same release key
#                (upload it in the Play Console; Play App Signing re-signs it).
#   ios          archives TogetherTunes-iOS (the AppStore configuration: the store build, iPhone and iPad) and uploads
#                it to App Store Connect, where it shows up in TestFlight after processing. Signs with the team in
#                apple/Local.xcconfig (automatic signing, -allowProvisioningUpdates: Xcode makes the Apple
#                Distribution certificate and the App Store profile when they are missing). Uses the Apple account
#                signed in to Xcode, or an App Store Connect API key when TOGETHERTUNES_ASC_KEY_PATH,
#                TOGETHERTUNES_ASC_KEY_ID and TOGETHERTUNES_ASC_ISSUER_ID are set. The app must exist in App Store
#                Connect (bundle ID io.siggi.togethertunes).
#   ios-sideload the IPA for a GitHub release (the full build, Release; iPhone and iPad):
#                build/release/TogetherTunes-<version>-<build>-sideload.ipa and its SHA-256. Ad-hoc signed
#                (codesign -s -) with no entitlements, no provisioning profile and no team: people re-sign it with
#                their own Apple ID (AltStore, SideStore, Sideloadly), which applies their profile's entitlements,
#                or install it with TrollStore, which signs an executable without entitlements with its own default
#                set (application identifier and keychain groups). The app needs no entitlement beyond those.
#   macos        archives TogetherTunes-macOS (Release), exports it signed with Developer ID, puts it in a DMG
#                (with an Applications link), signs the DMG, notarizes it (xcrun notarytool, the keychain
#                profile in TOGETHERTUNES_NOTARY_PROFILE, default "togethertunes-notary") and staples the
#                ticket: build/release/TogetherTunes-<version>-<build>.dmg.
#   android-key  makes the Android release key once: a PKCS12 keystore (RSA 4096, valid 100 years) and the
#                properties file Gradle reads, both in ~/.togethertunes/ (or --dir DIR), outside the repository,
#                and writes the certificate's fingerprint to androidApp/release-cert.sha256 (commit that).
#                Back up the keystore and the properties file: without them no update can be installed over
#                the installed app.
#
#   --test        a trial build: skips the release checks and the tag. android, android-store: built as for a
#                 release (android-store may be unsigned without the key). ios: archive only (no upload). ios-sideload:
#                 built as for a release, named -sideload-test.ipa. macos: no Developer ID export and no notarization;
#                 the DMG holds the archive's development-signed app (only for checking the DMG).
#   --export-only (ios) export an .ipa for App Store Connect into build/release/ instead of uploading it.
#   --no-tag      don't tag the release.
#   --dir DIR     (android-key) where to put the keystore and the properties file (default ~/.togethertunes).
#   --dname DN    (android-key) the certificate's name (default "CN=TogetherTunes").
#   -h, --help    this text
#
# Release checks (all but android-key, skipped with --test): the working tree is clean, and app.build in
# gradle.properties is higher than every earlier release's. Each release is tagged release/<version>-<build>
# on the commit it was built from (a local tag; push it with `git push origin <tag>`). Several platforms can be
# released from the same commit and build: a tag on HEAD with the same build is fine.
set -euo pipefail

APP_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
OUT="$APP_ROOT/build/release"

log() { echo "release: $*" >&2; }
die() { log "$*"; exit 1; }
usage() { sed -n '/^# Usage:/,/^#   -h, --help/s/^# \{0,1\}//p' "${BASH_SOURCE[0]}"; }

WHAT=""; TEST=""; EXPORT_ONLY=""; NO_TAG=""; KEY_DIR="$HOME/.togethertunes"; DNAME="CN=TogetherTunes"
while [ $# -gt 0 ]; do
  case "$1" in
    android|android-store|ios|ios-sideload|macos|android-key) WHAT="$1" ;;
    --test) TEST=1 ;;
    --export-only) EXPORT_ONLY=1 ;;
    --no-tag) NO_TAG=1 ;;
    --dir) [ $# -ge 2 ] || die "--dir needs a folder"; KEY_DIR="$2"; shift ;;
    --dname) [ $# -ge 2 ] || die "--dname needs a name"; DNAME="$2"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
  esac
  shift
done
[ -n "$WHAT" ] || { usage >&2; exit 2; }

prop() { sed -n "s/^$1=//p" "$APP_ROOT/gradle.properties" | tr -d '[:space:]'; }
VERSION="$(prop app.version)"
BUILD="$(prop app.build)"
[ -n "$VERSION" ] && [ -n "$BUILD" ] || die "app.version / app.build missing in gradle.properties"
NAME="TogetherTunes-$VERSION-$BUILD"
TAG="release/$VERSION-$BUILD"

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
apksigner() {
  local bt
  bt="$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1)"
  [ -n "$bt" ] || die "no Android build-tools in $SDK (set ANDROID_HOME)"
  "$bt/apksigner" "$@"
}

# --- release checks and the tag ----------------------------------------------------------------------

release_checks() {
  [ -n "$TEST" ] && { log "trial build (--test): no release checks, no tag"; return; }
  cd "$APP_ROOT"
  [ -z "$(git status --porcelain --untracked-files=no)" ] || die "the working tree has changes; commit them first"
  local head tag build at highest=0
  head="$(git rev-parse HEAD)"
  for tag in $(git tag -l 'release/*'); do
    build="${tag##*-}"
    case "$build" in ''|*[!0-9]*) continue ;; esac
    at="$(git rev-list -n 1 "$tag")"
    if [ "$build" = "$BUILD" ] && [ "$at" = "$head" ] && [ "$tag" = "$TAG" ]; then continue; fi
    [ "$build" -gt "$highest" ] && highest="$build"
  done
  [ "$BUILD" -gt "$highest" ] || die "app.build is $BUILD, but release build $highest exists: raise app.build in gradle.properties (every release needs a higher one)"
  log "release $VERSION ($BUILD) from $(git rev-parse --short=7 HEAD)"
}

tag_release() {
  [ -n "$TEST" ] || [ -n "$NO_TAG" ] && return
  cd "$APP_ROOT"
  if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
    log "tag $TAG is already on this commit"
  else
    git tag -a "$TAG" -m "TogetherTunes $VERSION ($BUILD)"
    log "tagged $TAG; push it with: git push origin $TAG"
  fi
}

# --- the store builds' check ----------------------------------------------------------------------------

store_scan() {  # $1: --absent (a store build) or --present (a full build), then the built app(s)
  python3 -I "$APP_ROOT/tools/store-scan.py" "$@" || die "the link features check failed for ${*:2} (tools/store-scan.py above)"
}

# --- Android -------------------------------------------------------------------------------------------

signing_file() {
  echo "${TOGETHERTUNES_ANDROID_SIGNING:-$HOME/.togethertunes/android-signing.properties}"
}

cert_sha256() {  # the signing certificate's SHA-256 of an APK, lowercase hex without colons
  apksigner verify --print-certs "$1" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | tr -d ': ' | tr 'A-F' 'a-f'
}

android_release() {
  local sf apk mapping pinned actual
  sf="$(signing_file)"
  [ -f "$sf" ] || die "no release key: $sf is missing (tools/release.sh android-key makes one; or set TOGETHERTUNES_ANDROID_SIGNING)"
  release_checks
  cd "$APP_ROOT"
  TOGETHERTUNES_ANDROID_SIGNING="$sf" ./gradlew :androidApp:assembleRelease --console=plain
  apk="androidApp/build/outputs/apk/release/androidApp-release.apk"
  mapping="androidApp/build/outputs/mapping/release/mapping.txt"
  [ -f "$apk" ] || die "no signed APK at $apk (is the release key's properties file complete?)"
  apksigner verify "$apk" || die "the APK's signature doesn't verify"
  actual="$(cert_sha256 "$apk")"
  if [ -f androidApp/release-cert.sha256 ]; then
    pinned="$(tr -d '[:space:]:' < androidApp/release-cert.sha256 | tr 'A-F' 'a-f')"
    [ "$actual" = "$pinned" ] || die "the APK is signed with certificate $actual, not the release key's $pinned (androidApp/release-cert.sha256): wrong key?"
  else
    log "no androidApp/release-cert.sha256 yet: this key's certificate is $actual"
  fi
  mkdir -p "$OUT"
  cp "$apk" "$OUT/$NAME.apk"
  cp "$mapping" "$OUT/$NAME-mapping.txt"
  store_scan --present "$OUT/$NAME.apk"
  (cd "$OUT" && shasum -a 256 "$NAME.apk" > "$NAME.apk.sha256")
  tag_release
  log "done: $OUT/$NAME.apk ($(du -h "$OUT/$NAME.apk" | cut -f1)), versionCode $BUILD, signing certificate SHA-256 $actual"
  log "keep $OUT/$NAME-mapping.txt with the release (retrace stack traces with it)"
}

android_store() {
  local sf aab mapping
  sf="$(signing_file)"
  if [ ! -f "$sf" ]; then
    [ -n "$TEST" ] || die "no release key: $sf is missing (tools/release.sh android-key makes one; or set TOGETHERTUNES_ANDROID_SIGNING)"
    log "trial build without the release key: the bundle is unsigned"
  fi
  release_checks
  cd "$APP_ROOT"
  # The store source sets (PLAN.md A12); --rerun-tasks so nothing compiled for a full build is reused.
  TOGETHERTUNES_ANDROID_SIGNING="$sf" ./gradlew :androidApp:bundleStore -Ptogethertunes.storeBuild=true --rerun-tasks --console=plain
  aab="androidApp/build/outputs/bundle/store/androidApp-store.aab"
  mapping="androidApp/build/outputs/mapping/store/mapping.txt"
  [ -f "$aab" ] || die "no bundle at $aab"
  store_scan --absent "$aab"
  if [ -f "$sf" ]; then
    jarsigner -verify "$aab" >/dev/null || die "the bundle's signature doesn't verify"
  fi
  mkdir -p "$OUT"
  cp "$aab" "$OUT/$NAME-play.aab"
  cp "$mapping" "$OUT/$NAME-play-mapping.txt"
  (cd "$OUT" && shasum -a 256 "$NAME-play.aab" > "$NAME-play.aab.sha256")
  tag_release
  log "done: $OUT/$NAME-play.aab (the store build for Google Play), versionCode $BUILD"
  log "keep $OUT/$NAME-play-mapping.txt with the release (retrace stack traces with it)"
}

android_key() {
  local ks="$KEY_DIR/android-release.p12" pf="$KEY_DIR/android-signing.properties" pw pw2 cert
  [ -e "$ks" ] && die "$ks exists already; never replace the release key (installed apps only update from the same key)"
  [ -e "$pf" ] && die "$pf exists already"
  mkdir -p "$KEY_DIR"; chmod 700 "$KEY_DIR"
  if [ -n "${TOGETHERTUNES_ANDROID_KEY_PASSWORD:-}" ]; then
    pw="$TOGETHERTUNES_ANDROID_KEY_PASSWORD"
  else
    read -r -s -p "Password for the new release key (12 characters or more): " pw; echo >&2
    read -r -s -p "Again: " pw2; echo >&2
    [ "$pw" = "$pw2" ] || die "the passwords differ"
  fi
  [ "${#pw}" -ge 12 ] || die "use a password of 12 characters or more"
  KEYPW="$pw" keytool -genkeypair -keystore "$ks" -storetype PKCS12 -alias togethertunes \
    -keyalg RSA -keysize 4096 -validity 36500 -dname "$DNAME" \
    -storepass:env KEYPW -keypass:env KEYPW >/dev/null
  umask 077
  {
    echo "# The TogetherTunes Android release key (tools/release.sh android-key). Keep it secret, back it up."
    echo "storeFile=android-release.p12"
    echo "storePassword=$pw"
    echo "keyAlias=togethertunes"
    echo "keyPassword=$pw"
  } > "$pf"
  chmod 600 "$ks" "$pf"
  cert="$(KEYPW="$pw" keytool -list -v -keystore "$ks" -storepass:env KEYPW -alias togethertunes \
    | sed -n 's/^[[:space:]]*SHA256: //p' | tr -d ': ' | tr 'A-F' 'a-f')"
  echo "$cert" > "$APP_ROOT/androidApp/release-cert.sha256"
  log "made $ks and $pf (both readable only by you)"
  log "certificate SHA-256 $cert, written to androidApp/release-cert.sha256: commit it"
  log "BACK UP both files (e.g. in your password manager): without them no update installs over the app"
  [ "$KEY_DIR" = "$HOME/.togethertunes" ] || log "set TOGETHERTUNES_ANDROID_SIGNING=$pf for builds"
}

# --- Apple ---------------------------------------------------------------------------------------------

team_id() {
  local t
  t="$(sed -n 's/^[[:space:]]*DEVELOPMENT_TEAM[[:space:]]*=[[:space:]]*//p' "$APP_ROOT/apple/Local.xcconfig" 2>/dev/null | tr -d '[:space:]')"
  [ -n "$t" ] || die "no DEVELOPMENT_TEAM in apple/Local.xcconfig (README.md, \"Signing for your own devices\")"
  echo "$t"
}

asc_auth() {  # App Store Connect API key arguments for xcodebuild, when set
  if [ -n "${TOGETHERTUNES_ASC_KEY_PATH:-}" ]; then
    [ -n "${TOGETHERTUNES_ASC_KEY_ID:-}" ] && [ -n "${TOGETHERTUNES_ASC_ISSUER_ID:-}" ] \
      || die "TOGETHERTUNES_ASC_KEY_PATH needs TOGETHERTUNES_ASC_KEY_ID and TOGETHERTUNES_ASC_ISSUER_ID"
    echo "-authenticationKeyPath $TOGETHERTUNES_ASC_KEY_PATH -authenticationKeyID $TOGETHERTUNES_ASC_KEY_ID -authenticationKeyIssuerID $TOGETHERTUNES_ASC_ISSUER_ID"
  fi
}

export_options() {  # $1 file, $2 method, $3 destination (upload|export)
  local pb=/usr/libexec/PlistBuddy
  rm -f "$1"
  $pb -c "Add :method string $2" "$1" >/dev/null
  $pb -c "Add :destination string $3" "$1"
  $pb -c "Add :teamID string $TEAM" "$1"
  $pb -c "Add :signingStyle string automatic" "$1"
  if [ "$2" = "app-store-connect" ]; then
    $pb -c "Add :uploadSymbols bool true" "$1"
    # The build number is app.build (gradle.properties), never changed by Xcode.
    $pb -c "Add :manageAppVersionAndBuildNumber bool false" "$1"
  fi
}

archive() {  # $1 scheme, $2 configuration, $3 destination, $4 archive path, extra xcodebuild settings after
  local scheme="$1" config="$2" dest="$3" path="$4"; shift 4
  cd "$APP_ROOT/apple"
  xcodegen generate --quiet
  rm -rf "$path"
  xcodebuild archive -project TogetherTunes.xcodeproj -scheme "$scheme" -configuration "$config" \
    -destination "$dest" -archivePath "$path" -allowProvisioningUpdates "$@" | tail -n 25
  [ -d "$path" ] || die "the archive failed (xcodebuild's output above)"
}

ios_release() {
  TEAM="$(team_id)"
  release_checks
  local work="$OUT/ios-$VERSION-$BUILD" auth
  mkdir -p "$work"
  # The store build (the AppStore configuration, PLAN.md A12).
  archive TogetherTunes-iOS AppStore 'generic/platform=iOS' "$work/TogetherTunes.xcarchive"
  store_scan --absent "$work/TogetherTunes.xcarchive/Products/Applications/TogetherTunes.app"
  # Only the app goes out: no dSYM inside the app.
  if find "$work/TogetherTunes.xcarchive/Products/Applications/TogetherTunes.app" -name '*.dSYM' | grep -q .; then
    die "the app holds a dSYM"
  fi
  log "archived: $work/TogetherTunes.xcarchive"
  [ -n "$TEST" ] && { log "trial build: no upload"; return; }
  auth="$(asc_auth)"
  if [ -n "$EXPORT_ONLY" ]; then
    export_options "$work/ExportOptions.plist" app-store-connect export
  else
    export_options "$work/ExportOptions.plist" app-store-connect upload
  fi
  # shellcheck disable=SC2086
  xcodebuild -exportArchive -archivePath "$work/TogetherTunes.xcarchive" -exportPath "$work/export" \
    -exportOptionsPlist "$work/ExportOptions.plist" -allowProvisioningUpdates $auth
  if [ -n "$EXPORT_ONLY" ]; then
    store_scan --absent "$work/export/"*.ipa
    cp "$work/export/"*.ipa "$OUT/$NAME.ipa"
    log "done: $OUT/$NAME.ipa (upload it with Transporter, or run without --export-only)"
  else
    log "uploaded $VERSION ($BUILD); it appears in TestFlight after App Store Connect has processed it"
  fi
  tag_release
}

ios_sideload() {
  release_checks
  local work="$OUT/ios-sideload-$VERSION-$BUILD" app payload ipa f team
  mkdir -p "$work"
  # The full build (Release), archived without signing and without the team, so nothing of the developer's
  # account (team id, provisioning profile, certificate) ends up in it.
  archive TogetherTunes-iOS Release 'generic/platform=iOS' "$work/TogetherTunes.xcarchive" \
    CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" DEVELOPMENT_TEAM="" \
    PROVISIONING_PROFILE_SPECIFIER=""
  app="$work/TogetherTunes.xcarchive/Products/Applications/TogetherTunes.app"
  [ -d "$app" ] || die "no app at $app"
  payload="$work/ipa/Payload"
  rm -rf "$work/ipa"; mkdir -p "$payload"
  ditto "$app" "$payload/TogetherTunes.app"
  app="$payload/TogetherTunes.app"
  rm -f "$app/embedded.mobileprovision"
  # Ad-hoc signatures without entitlements, inside out (nested code first, then the app). An executable without
  # entitlements is what TrollStore expects (it then gives it its default ones, with keychain access); re-signing
  # tools replace the signature and apply their own profile's entitlements anyway.
  while IFS= read -r f; do
    codesign --force --sign - --timestamp=none "$f" >/dev/null
  done < <(find "$app" -mindepth 1 \( -name '*.framework' -o -name '*.dylib' -o -name '*.appex' \) -prune -print)
  codesign --force --sign - --timestamp=none "$app"
  codesign --verify --deep --strict "$app" || die "the app's ad-hoc signature doesn't verify"
  team="$(codesign -dv "$app" 2>&1 | sed -n 's/^TeamIdentifier=//p')"
  [ "$team" = "not set" ] || die "the app is signed with team $team, not ad-hoc"
  [ -z "$(codesign -d --entitlements - --xml "$app" 2>/dev/null)" ] || die "the app's signature has entitlements"
  [ ! -e "$app/embedded.mobileprovision" ] || die "a provisioning profile is in the app"
  store_scan --present "$app"

  ipa="$OUT/$NAME-sideload.ipa"
  [ -n "$TEST" ] && ipa="$OUT/$NAME-sideload-test.ipa"
  rm -f "$ipa"
  (cd "$work/ipa" && zip -qry -X "$ipa" Payload)
  (cd "$OUT" && shasum -a 256 "$(basename "$ipa")" > "$(basename "$ipa").sha256")
  tag_release
  log "done: $ipa ($(du -h "$ipa" | cut -f1); ad-hoc signed, no team, no profile, no entitlements)"
}

macos_release() {
  TEAM="$(team_id)"
  release_checks
  local work="$OUT/macos-$VERSION-$BUILD" app stage dmg identity profile
  mkdir -p "$work"
  # Signed with the team's development certificate in the archive (the target's ad-hoc "-" is for local builds);
  # the Developer ID export re-signs it.
  archive TogetherTunes-macOS Release 'generic/platform=macOS' "$work/TogetherTunes.xcarchive" \
    CODE_SIGN_IDENTITY="Apple Development" DEVELOPMENT_TEAM="$TEAM" CODE_SIGN_STYLE=Automatic
  if [ -n "$TEST" ]; then
    app="$work/TogetherTunes.xcarchive/Products/Applications/TogetherTunes.app"
  else
    export_options "$work/ExportOptions.plist" developer-id export
    xcodebuild -exportArchive -archivePath "$work/TogetherTunes.xcarchive" -exportPath "$work/export" \
      -exportOptionsPlist "$work/ExportOptions.plist" -allowProvisioningUpdates
    app="$work/export/TogetherTunes.app"
  fi
  [ -d "$app" ] || die "no app at $app"
  codesign --verify --deep --strict "$app" || die "the app's signature doesn't verify"
  # The DMG is a full build (not the store build): the link features are in it.
  store_scan --present "$app"

  stage="$work/dmg"
  rm -rf "$stage"; mkdir -p "$stage"
  ditto "$app" "$stage/TogetherTunes.app"
  ln -s /Applications "$stage/Applications"
  dmg="$OUT/$NAME.dmg"
  [ -n "$TEST" ] && dmg="$OUT/$NAME-test.dmg"
  rm -f "$dmg"
  hdiutil create -volname "TogetherTunes" -srcfolder "$stage" -fs HFS+ -format UDZO -ov "$dmg" >/dev/null
  if [ -n "$TEST" ]; then
    log "trial DMG (not Developer ID signed, not notarized): $dmg"
    return
  fi
  identity="$(codesign -dvv "$app" 2>&1 | sed -n 's/^Authority=\(Developer ID Application: .*\)$/\1/p' | head -1)"
  [ -n "$identity" ] || die "the exported app isn't signed with a Developer ID Application certificate"
  codesign --sign "$identity" --timestamp "$dmg"
  profile="${TOGETHERTUNES_NOTARY_PROFILE:-togethertunes-notary}"
  log "notarizing (keychain profile $profile; this takes a few minutes)"
  if ! xcrun notarytool submit "$dmg" --keychain-profile "$profile" --wait --output-format json > "$work/notary.json"; then
    cat "$work/notary.json" >&2 || true
    die "notarization failed to run (is the keychain profile $profile set up? README.md, \"Release builds\")"
  fi
  if ! grep -q '"status" *: *"Accepted"' "$work/notary.json"; then
    cat "$work/notary.json" >&2
    local id; id="$(sed -n 's/.*"id" *: *"\([^"]*\)".*/\1/p' "$work/notary.json" | head -1)"
    [ -n "$id" ] && xcrun notarytool log "$id" --keychain-profile "$profile" >&2 || true
    die "notarization wasn't accepted (the log is above)"
  fi
  xcrun stapler staple "$dmg"
  spctl --assess --type open --context context:primary-signature -v "$dmg"
  (cd "$OUT" && shasum -a 256 "$NAME.dmg" > "$NAME.dmg.sha256")
  tag_release
  log "done: $dmg (Developer ID signed, notarized and stapled)"
}

case "$WHAT" in
  android) android_release ;;
  android-store) android_store ;;
  android-key) android_key ;;
  ios) ios_release ;;
  ios-sideload) ios_sideload ;;
  macos) macos_release ;;
esac
