# TogetherTunes apps

Native apps for TogetherTunes, the self-hosted media server built around shared listening rooms:
iOS, iPadOS and macOS (SwiftUI), Android (Jetpack Compose) and Windows and Linux (Compose Desktop with libmpv).
All logic lives in one Kotlin Multiplatform module, `shared/`.

| Folder | What |
| --- | --- |
| `shared/` | Kotlin Multiplatform: API client, auth, room client, sync engine, offline storage, view models. No UI. |
| `ui-compose/` | Compose Multiplatform screens shared by the Android and desktop apps. |
| `androidApp/` | The Android app (Compose, Media3 / ExoPlayer). |
| `baselineprofile/` | Generates the Android app's baseline profile on an emulator (`tools/android-baselineprofile.sh`). |
| `desktopApp/` | The Windows / Linux desktop app (Compose Desktop, libmpv). |
| `apple/` | The iOS and macOS apps (SwiftUI, AVFoundation); the Xcode project is generated from `apple/project.yml`. |
| `build-logic/` | Gradle build logic (the UI strings check, the test server service). |
| `tools/` | `testserver.sh`, a throwaway server for tests; `ios-uitests.sh`, the iOS test rounds; `sync-graphics.sh`, Siggi's icons and missing-cover pictures from the web; `app-icon.sh`, the app icons from the web's logo; `linux-mpris-check.sh`, the desktop app's MPRIS test in a Linux container; `linux-package.sh` / `windows-package.ps1`, the desktop installers; `release.sh`, the Android APK and Play bundle, TestFlight, the sideload IPA and the notarized Mac DMG. |

Requires **JDK 21**. Versions of every dependency are in `gradle/libs.versions.toml`.

## Commands

All from the repository root:

- **Shared module tests:** `./gradlew :shared:jvmTest` (fast), `./gradlew :shared:allTests` (every target, including the iOS simulator).
- **Android:** `./gradlew :androidApp:assembleDebug`, install with `./gradlew :androidApp:installDebug` on a running emulator.
  The `profile` build (`./gradlew :androidApp:installProfile`, or `tools/install-device.sh android --profile`) is
  release-like (R8, not debuggable) and is the one to judge smoothness with. Its baseline profile
  (`androidApp/src/main/generated/baselineProfiles/`, committed) is regenerated with
  `tools/android-baselineprofile.sh` on a running emulator; scrolling is measured with
  `tools/testserver.sh -- /usr/bin/python3 -I tools/android-scrollperf.py [--compile profile|none]`.
- **Desktop:** `./gradlew :desktopApp:run`; installers: see **Desktop installers** below.
  Until A4 every app opens on the A3 debug screen (add a server, sign in, pick a room, listen with the debug overlay).
  The desktop app keeps its data in `~/Library/Application Support/io.siggi.togethertunes` (macOS, like the SwiftUI
  app; cache in `~/Library/Caches/io.siggi.togethertunes`), `%LOCALAPPDATA%\io.siggi\TogetherTunes` (Windows; cache
  in its `Cache` subfolder) or `$XDG_DATA_HOME/togethertunes` (Linux; cache in `$XDG_CACHE_HOME/togethertunes`), or in
  `-Dtogethertunes.dataDir=<dir>` / `TOGETHERTUNES_APP_DATA` (e.g. a throwaway folder for a test server). These
  never touch the 2016 TogetherTunes's folders (`~/Library/Application Support/TogetherTunes`,
  `%APPDATA%\TogetherTunes`, `~/.togethertunes`); the folder names are in `DesktopFolders` / `AppleFolders`.
  Needs libmpv (client API 2.x): on macOS `brew install mpv` (found in `/opt/homebrew/lib` or `/usr/local/lib`);
  on Linux the distribution's `libmpv.so.2`; the installers bundle it. Another build can be picked with
  `-Dtogethertunes.libmpv=<file or folder>` or `TOGETHERTUNES_LIBMPV` (order: `LibMpvLocator`). `:desktopApp:test`
  runs the libmpv tests, including the desktop player (`MpvPlatformPlayer`) against the shared sync engine in real
  time with test media made by ffmpeg (skipped where libmpv or ffmpeg isn't installed; no sound by default,
  `MPV_TEST_AO=coreaudio` plays through the real output, `MPVSYNC_VERBOSE=1` prints every drift sample).
- **Desktop installers** (jpackage with a trimmed `jlink` runtime and libmpv bundled; no Android SDK needed):
  - **Windows** (on Windows): `powershell -ExecutionPolicy Bypass -File tools\windows-package.ps1` builds the media
    controls helper, fetches libmpv (`desktopApp\native\libmpv\fetch-windows.ps1`: a pinned, hash-checked
    shinchiro/mpv-winbuild-cmake build; `-Latest` when the pinned one is gone, plus the Vulkan loader `vulkan-1.dll`
    it imports, from LunarG's Vulkan Runtime, also pinned) and runs `gradlew :desktopApp:createDistributable
    :desktopApp:packageMsi` (per-user MSI in `desktopApp\build\compose\binaries\main\msi\`), then checks the app
    image's native libraries and runs its `--self-test`. Needs JDK 21,
    the WiX Toolset 3.14 (on the `PATH` or in `%WIX%\bin`, where its installer puts it), 7-Zip (or Windows 11's `tar`), CMake and Visual Studio 2022 (the helper).
    The installed app registers the `togethertunes:` scheme for the user at each start (`HKCU\Software\Classes`).
  - **Linux** (from any machine with Docker): `tools/linux-package.sh [--arch amd64|arm64] [--test]` builds the
    `.deb` and `.rpm` in an Ubuntu 24.04 container into `desktopApp/build/linux-packages/<arch>/` (they need glibc 2.39+:
    Ubuntu 24.04, Debian 13, Fedora 40 and newer); `--test` installs each in a clean Ubuntu / Fedora container without
    libmpv and runs the self-test there. On a Linux machine: `desktopApp/native/libmpv/collect-linux.sh` (bundles the
    system's libmpv with the libraries a desktop may lack), then `./gradlew :desktopApp:packageLinuxDeb
    :desktopApp:packageLinuxRpm`. The menu entry (`desktopApp/packaging/linux/`) registers the `togethertunes:` scheme.
  - A link opened while the app runs reaches the running app (one app per user: `SingleInstance`, a socket in the data
    folder). `TogetherTunes --self-test` checks an installed copy (libmpv and its decoders, the runtime, SQLite, TLS).
  - macOS: `./gradlew :desktopApp:createDistributable` / `packageDmg` (development only; the Mac app is the SwiftUI one).
- **Desktop media controls:** MPRIS on Linux (`dbus-java`, session bus at a `unix:path=` address), the Windows
  helper `desktopApp/native/windows-smtc/` (C++/WinRT, built on Windows with its `build.ps1`, never committed; see its
  README) and a tray menu with Play / Pause and Next on both. `tools/linux-mpris-check.sh` runs `MprisDbusTest` in a
  Linux container (Docker) with its own session bus and `playerctl` as the client; elsewhere that test is skipped.
- **Apple:** `cd apple && xcodegen generate` (XcodeGen: `brew install xcodegen`), then
  `xcodebuild -project apple/TogetherTunes.xcodeproj -scheme TogetherTunes-iOS -destination 'platform=iOS Simulator,name=iPhone 17' build` /
  `-scheme TogetherTunes-macOS -destination 'platform=macOS' build` (`test` runs the XCTest targets). A build phase
  (`apple/scripts/build-shared.sh`) runs `./gradlew :shared:embedAndSignAppleFrameworkForXcode`, which builds the `shared`
  framework for Xcode's current SDK, architectures and configuration; it finds JDK 21 with `/usr/libexec/java_home` when
  `JAVA_HOME` isn't set.
- **Test server:** `tools/testserver.sh` runs a throwaway TogetherTunes server for tests: it builds the server jar in
  `../` when it is missing or older than the server's sources, builds the server's test fixture
  (`../tools/testenv/fixture.mjs`: users `alice` / `bob`, a room, playlists, likes, media of every type), copies its
  data dir and manifest into a temp dir and starts the server there on a free port. It prints the base URL and the
  manifest path and runs until Ctrl-C; `tools/testserver.sh -- <command>` instead runs the command with
  `TOGETHERTUNES_TEST_BASE_URL` / `TOGETHERTUNES_TEST_MANIFEST` and then stops. It never touches `../config.json`,
  `../data/` or `../.testenv/` itself. `--help` lists the options. Needs JDK 21, Maven, ffmpeg and curl.
- **Integration tests:** `./gradlew :shared:desktopIntegrationTest` (source set `shared/src/desktopIntegrationTest/`)
  runs against one test server per build (build plugin `togethertunes.test-server`, which starts
  `tools/testserver.sh`; tests read it through `TestServer`). Not part of `jvmTest` or `check`.
- **iOS UI tests on both simulators:** `tools/ios-uitests.sh` builds once (`build-for-testing`), then runs
  `test-without-building` on the iPhone 17 (the whole scheme) and the iPad Pro 13-inch (M5) (the UI tests) at the
  same time, each against its own `tools/testserver.sh` server, and prints per device the passed, failed and skipped
  tests, the idle stalls and where the logs, result bundles and attachments are. `--serial`, `--only-testing ID`,
  `--device iphone|ipad`, `--no-build`; `--help`.
- **Icons and missing-cover pictures:** `tools/sync-graphics.sh` copies Siggi's graphics from
  `../web/static/img/icons/*.svg` and `../web/static/img/cover/*.png` and converts them: vector drawables and
  light / dark PNGs in `ui-compose/src/commonMain/composeResources/drawable/`, SVG image sets (template rendering)
  and Any / Dark cover sets in `apple/App/Assets.xcassets/`. Rerun it after the web's graphics change and commit the
  result. Compose draws them with `TTIcon` / `CoverPlaceholder`, SwiftUI with `TTIcon` / `CoverView`.
- **App icons:** `tools/app-icon.sh` builds the app icons from the web's logo (`../web/static/img/logo-flat.svg`):
  `apple/App/Assets.xcassets/AppIcon.appiconset/`, Android's adaptive icon (`androidApp/src/main/res/mipmap-*`) and
  the desktop icons (`desktopApp/icons/`, the window icon). Needs `rsvg-convert` and `magick`
  (`brew install librsvg imagemagick`). Rerun it after the logo changes and commit the result.
- **Version:** `app.version` (MAJOR.MINOR.PATCH) and `app.build` (rises with every release) in `gradle.properties`
  are the one place for every app: Android's versionName / versionCode, the desktop packages, the Apple apps'
  Info.plist (Xcode's "Set the version" phase, `apple/scripts/set-version.sh`) and Settings → About.
- **Install on your own device:** `tools/install-device.sh ios` / `tools/install-device.sh android` (`--device NAME`
  when more than one is connected; `--help`). `ios --release` builds the Release configuration (still signed for
  development) and `android --profile` the profile build: judge smoothness with those, not the debug builds. iOS
  scrolling is measured with `tools/ios-scrollperf.sh [--device NAME --lan ADDR]` (Release, XCTest's hitch metrics on
  a device). See [Signing for your own devices](#signing-for-your-own-devices).
- **Release builds:** `tools/release.sh android|android-store|ios|ios-sideload|macos` (`--test` for a trial build; `--help`). See
  [Release builds](#release-builds).
- **UI strings check:** `./gradlew checkUiStrings` (also part of `check`).
- **Everything:** `./gradlew check` plus `xcodebuild test` for both Apple schemes.

## Signing for your own devices

Simulator builds need no signing, and the macOS app is ad-hoc signed for local builds. To install the iOS app on
your own iPhone or iPad, Xcode needs your Apple team. Every target reads `apple/Signing.xcconfig` (committed), which
includes `apple/Local.xcconfig` when it exists. That file is git-ignored and made once per Mac:

```
# apple/Local.xcconfig
DEVELOPMENT_TEAM = ABCDE12345
CODE_SIGN_STYLE = Automatic
```

The Team ID is under Membership details at developer.apple.com/account, or in Xcode > Settings > Accounts. Sign in
to Xcode with that Apple account (Settings > Accounts) so automatic signing can make the development certificate and
provisioning profile. Since the team isn't set in the generated project, `xcodegen generate` keeps it.

`tools/install-device.sh ios` then generates the project, builds `TogetherTunes-iOS` for a device
(`-destination 'generic/platform=iOS' -allowProvisioningUpdates`) and installs it with
`xcrun devicectl device install app` on the connected device (`--device NAME` picks one of several). The device
needs Developer Mode (Settings > Privacy & Security > Developer Mode) and must trust the Mac; the first time, trust
the developer under Settings > General > VPN & Device Management. `devicectl` only reaches iOS 17 and newer: an
iOS 15/16 device connected by USB is installed with Apple Configurator's `cfgutil` when Apple Configurator is
installed, otherwise run the app from Xcode on it.

`tools/install-device.sh android` runs `./gradlew :androidApp:installDebug` on the connected phone (USB debugging on;
`--device SERIAL` picks one of several, as `adb devices` lists them).

## Release builds

`tools/release.sh` builds what is handed out; the files land in `build/release/`. Before a release, raise `app.build`
in `gradle.properties` (and `app.version` as needed) and commit: the script refuses a dirty working tree and a build
number that isn't higher than every earlier release's, and tags the commit `release/<version>-<build>` (a local tag;
push it with `git push origin <tag>`). All platforms of one release share the build number, so they can be built one
after the other from the same commit. `--test` makes a trial build without those checks and without the tag.

### Store builds and full builds

What goes to an app store is the **store build** (App Store Review Guideline 5.2.3 and Google Play's policy on
downloading from video services): it leaves out every feature that makes the server fetch media from another
service. That is Add from link (and dropping a link on the library or the queue), Request Link, Search online with
its Online results, Find a music video, Retry and "Fetch again" for media fetched from a link, the rooms' "Guests can
add links", the admin's online video service box and its settings, and any sign of an item's source ("From a link",
Open in browser for its page). Items already on the server play, download and show like any other. The features
are never compiled into it: their code, texts, server calls and JSON fields live only in the `full` source sets
(`shared/src/linkFeatures/full/`, `ui-compose/src/linkFeatures/full/`; a store build, `-Ptogethertunes.storeBuild=true`,
compiles the neutral `store/` ones), their Swift files are left out of the `AppStore` configuration, and
`tools/store-scan.py --absent` checks each store artifact for any trace of them.
Everything handed out outside the stores is the **full build**.

| Artifact | Command | Build |
|---|---|---|
| App Store / TestFlight (iOS, iPadOS) | `tools/release.sh ios` | store (Xcode configuration `AppStore`) |
| Google Play bundle (`-play.aab`) | `tools/release.sh android-store` | store (build type `store`) |
| GitHub APK (`.apk`) | `tools/release.sh android` | full (`release`) |
| Mac DMG | `tools/release.sh macos` | full (`Release`) |
| Sideload IPA (`-sideload.ipa`) | `tools/release.sh ios-sideload` | full (`Release`) |
| Windows MSI, Linux .deb / .rpm | `tools/windows-package.ps1`, `tools/linux-package.sh` | full (the desktop has no store build) |

`tools/store-scan.py --absent <app>` checks a store build for the link features' texts (in UTF-8 and in UTF-16,
which Kotlin/Native uses, inside `.apk`, `.aab`, `.ipa` and `.app`), `--present` that a full build has them; the
release script runs it on every artifact. A store build to try out: `./gradlew :androidApp:assembleStore` (signed
with the release key like the release, unsigned without it), or the `AppStore` configuration in Xcode
(`xcodebuild -configuration AppStore …`; it builds `shared` with `-Ptogethertunes.storeBuild=true`). The iOS UI
tests of the store build: `tools/ios-uitests.sh --store` (StoreBuildUITests). The Mac has an `AppStore`
configuration too, for a Mac App Store build later.

### Test builds (Siggi's test installs; for testing only)

The test builds Siggi installs come from `https://siggi.io/togethertunes/` (the IPA, its manifest
`TogetherTunes.plist`, the APK; the download page is `https://siggi.io/togethertunes`). A **test build** tells when a
newer one is uploaded there (PLAN.md A12): once per launch (not when it comes back from the background) it fetches `https://siggi.io/togethertunes/version.json` with a plain GET, and when its platform's `build` is greater
than its own it shows "A newer test build is available." with **Update** (iOS: the over-the-air install link when the
app is signed by team `722346X97C`, with any profile, else the download page; Android: the APK in the
browser). Dismissing hides it until the next launch. This is for testing only and may change or go after
a stable release.

That GET also says which devices still run test builds (PLAN.md A12, "Test builds report who still uses them"), as
its query, so siggi.io's access log records it: `i` (a random install id, kept in the app's prefs as
`testBuild.installId`; not the app's `deviceId`), `m` (the model code: iOS `utsname.machine` like `iPad13,8`, Android
manufacturer and model), `os` (the OS version), `b` (the build number), `p` (`ios` / `android`) and `u` (the accounts
stored on the device as `username@host`, comma-separated, only for servers on a subdomain of `siggi.io`; left out when
there are none). All URL-encoded; no tokens, other servers or device names. Nothing else is sent anywhere.

Only builds made with the flag have any of it; every other build (store builds, the GitHub APK, the DMG, desktop,
plain Debug / Release, `tools/install-device.sh`) has none. The flag can't be combined with a store build.

| | Flag | Build number and commit |
|---|---|---|
| Android | `-Ptogethertunes.testBuild=true`, e.g. `./gradlew :androidApp:assembleProfile -Ptogethertunes.testBuild=true` | generated `TestBuildInfo` |
| iOS | `TT_TEST_BUILD=YES` on the `xcodebuild` command line (builds `shared` with the Gradle flag, Swift `#if TEST_BUILD`) | Info.plist `TTTestBuild`, `TTTestBuildCommit` |

The build number is `git rev-list --count HEAD` and the commit `git rev-parse --short=7 HEAD`, taken from the
checkout. Outside a git checkout (a `git archive` copy) give them yourself: Gradle
`-Ptogethertunes.testBuildNumber=N -Ptogethertunes.testBuildCommit=abc1234`, Xcode `TT_TEST_BUILD_NUMBER=N
TT_TEST_BUILD_COMMIT=abc1234`.

The upload (the session's scripts, not in this repository) then writes `version.json` next to the files, keeping the
other platform's part: `{"ios": {"build": N, "commit": "abc1234", "uploadedAtMs": T}, "android": {…}}` with the same
number and commit the build embedded. To try the notice against a local file, a Debug build reads another URL: iOS
the launch argument `-TTTestBuildVersionURL http://127.0.0.1:8765/version.json`, Android
`adb reverse tcp:8765 tcp:8765` and `adb shell am start -n io.siggi.togethertunes/io.siggi.togethertunes.android.MainActivity
--es testBuildVersionUrl http://127.0.0.1:8765/version.json`. Tests: `TestBuildUpdatesTest` (shared, in every test
run), `:androidApp:testDebugUnitTest -Ptogethertunes.testBuild=true --tests '*TestBuildLinksTest*'`, and
`xcodebuild test -scheme TogetherTunes-iOS … TT_TEST_BUILD=YES -only-testing:TogetherTunesTests-iOS/TestBuildLinkTests`.

### Android (a signed APK for GitHub, and the Play bundle)

1. **Once:** `tools/release.sh android-key` makes the release key: `~/.togethertunes/android-release.p12` (PKCS12,
   RSA 4096, valid for 100 years) and `~/.togethertunes/android-signing.properties` (the keystore's file name, alias
   and password), both outside the repository and readable only by you. It writes the certificate's SHA-256 to
   `androidApp/release-cert.sha256`: commit that file, so a build signed with any other key is refused.
   **Back up both files** (e.g. in a password manager). Android installs an update only over an app signed with the
   same key: with the key lost, every user would have to uninstall (losing their downloads) and install again.
   Builds on another machine point `TOGETHERTUNES_ANDROID_SIGNING` (or the Gradle property
   `togethertunes.androidSigning`) at a copy of the properties file; the keystore is found next to it.
2. **Each release:** `tools/release.sh android` builds `TogetherTunes-<version>-<build>.apk`: one universal APK
   (every ABI; the app's only native code is a tiny AndroidX library, so per-ABI APKs would save nothing), minified
   with R8, versionCode = `app.build`. Keep the `-mapping.txt` next to it: it turns stack traces from that release
   back into names (`retrace`). Hand out the APK with its `.sha256`; install notes for users:
   [docs/install-android.md](docs/install-android.md).

Without the properties file, `./gradlew :androidApp:assembleRelease` still builds, but leaves the APK unsigned.

**Google Play:** `tools/release.sh android-store` builds `TogetherTunes-<version>-<build>-play.aab`, the store build
as an Android App Bundle signed with the same key (the upload key; Play App Signing re-signs it), with its
`-play-mapping.txt` (upload it to the Play Console with the bundle).

### iOS and iPadOS (TestFlight)

Once: the App ID `io.siggi.togethertunes` and the app in App Store Connect (My Apps → New App, bundle ID
`io.siggi.togethertunes`, name TogetherTunes), and `apple/Local.xcconfig` with the team
([Signing for your own devices](#signing-for-your-own-devices)). Xcode must be signed in to an account of that team
with the Admin or App Manager role, or set `TOGETHERTUNES_ASC_KEY_PATH`, `TOGETHERTUNES_ASC_KEY_ID` and
`TOGETHERTUNES_ASC_ISSUER_ID` to an App Store Connect API key (Users and Access → Integrations).

`tools/release.sh ios` archives `TogetherTunes-iOS` (the `AppStore` configuration: the store build, iPhone and
iPad), checks it with `tools/store-scan.py` and uploads it; Xcode's automatic
signing makes the Apple Distribution certificate and the App Store profile the first time. After processing (some
minutes) the build is in TestFlight; add testers there. `--export-only` writes an `.ipa` instead (for Transporter).
The app declares no non-exempt encryption (`ITSAppUsesNonExemptEncryption`) and has a privacy manifest
(`apple/App/PrivacyInfo.xcprivacy`). Submitting it to the App Store is a separate decision, made in App Store Connect.

### iOS and iPadOS outside the App Store (a sideload IPA for GitHub)

`tools/release.sh ios-sideload` archives `TogetherTunes-iOS` in the `Release` configuration (the full build, iPhone
and iPad, iOS 15 and newer) without signing and without the team, and packs it as
`TogetherTunes-<version>-<build>-sideload.ipa` with its `.sha256`. The app is ad-hoc signed (`codesign -s -`) with
**no entitlements, no provisioning profile and no team** (the script checks all three), so nothing of the developer
account is in it. Attach the IPA to the GitHub release; it needs no Apple account to build.

#### Installing without the App Store

The IPA isn't signed for any device: install it in one of these ways.

- **Re-signing with your own Apple ID:** AltStore, SideStore or Sideloadly sign the IPA with your Apple ID (a free
  account is enough) and install it. The app needs no capability beyond what a free account gets: background audio
  (an Info.plist key), the Keychain (the app's default group, from the signing profile), the sign-in through the
  system browser (`togethertunes://` callback) and the downloads all work. Limits of a free account: the app must be
  re-signed every 7 days (AltStore / SideStore refresh it in the background), at most 3 sideloaded apps at once, and
  AltStore / SideStore change the bundle ID, so a re-signed copy is a separate app from one installed another way
  (servers and downloads don't carry over). With a paid developer account the app lasts a year.
- **TrollStore** (iOS 14.0 beta 2 to 16.6.1, 16.7 RC and 17.0; e.g. the iPhone X on iOS 15.1): open the IPA in
  TrollStore. It signs an app whose executable has no entitlements with its own default set (application
  identifier and keychain access groups), which is all the app needs; it never expires.
- **Your own certificate:** re-sign it with any tool that takes a development or ad-hoc profile for your devices
  (e.g. `codesign` with an `embedded.mobileprovision` and entitlements matching the profile's app ID).

### macOS (a notarized DMG)

Once: a **Developer ID Application** certificate (Xcode → Settings → Accounts → Manage Certificates → + →
Developer ID Application; only the team's Account Holder can make it), and a notarytool keychain profile with an
app-specific password (appleid.apple.com → Sign-In and Security → App-Specific Passwords):

```
xcrun notarytool store-credentials togethertunes-notary --apple-id <your Apple ID> --team-id <Team ID>
```

(`TOGETHERTUNES_NOTARY_PROFILE` picks another profile name.) `tools/release.sh macos` archives
`TogetherTunes-macOS` (Release, Apple silicon and Intel), exports it signed with Developer ID (hardened runtime),
makes `TogetherTunes-<version>-<build>.dmg` with an Applications link, signs and notarizes it and staples the ticket,
then checks it with `spctl`. Users open the DMG and drag the app into Applications.

## UI strings check

The apps never name an online service or product (YouTube, Spotify, TIDAL, …) in their own UI text.
`./gradlew checkUiStrings` fails when such a name (case-insensitive; the list is in
`build-logic/src/main/kotlin/io/siggi/togethertunes/buildlogic/uistrings/ServiceNames.kt`) appears in:

- string resources: Android and Compose resources (`values*/….xml`), Apple `.xcstrings`, `.strings` and `.stringsdict`;
- string literals in UI code: `ui-compose/`, `androidApp/`, `desktopApp/`, `apple/`, and the view models in
  `shared/` (files in a `viewmodel` package folder, or named `*ViewModel.kt`).

Comments, tests, API models and network code aren't scanned. A literal that never reaches the UI can be exempted
with a `// not-ui` comment on its line.

## Third-party notices

Every app ships a `THIRD-PARTY-NOTICES.txt`, generated by the build so it lists exactly the libraries that app
contains, and shows it under Settings → About → Third-party notices. Build-logic's
`togethertunes.third-party-notices` plugin resolves the app's configuration and each library's POM (licences
inherited from parent POMs), maps the licences to SPDX ids, copies NOTICE files (and licence files with copyright
lines) out of the jars, and appends each licence's full text once (`build-logic/src/main/resources/…/notices/licenses/`,
from SPDX). **A library whose licence it doesn't recognise fails the build**: check the licence, then add it to
`Licenses.spdx` or to that module's `overrides`.

| App | Task | Ships it as |
|---|---|---|
| Desktop | `:desktopApp:generateThirdPartyNotices` (`runtimeClasspath`) | a jar resource, and `app/resources/THIRD-PARTY-NOTICES.txt` in the installers |
| Android | `:androidApp:generateThirdPartyNotices` (`releaseRuntimeClasspath`) | an asset |
| iOS / macOS | `:shared:generateThirdPartyNoticesIos` / `…Macos` (the klibs, plus SKIE's runtime) | a bundle resource (Xcode phase "Third-party notices", `apple/scripts/copy-notices.sh`) |

What isn't a Maven library is described by hand in `notices/` (header, Kotlin's runtime, Kotlin/Native, Skia in
skiko, the jlinked Java runtime) and `desktopApp/packaging/notices/` (the Windows libmpv build and Vulkan loader, the
Windows media-controls helper, the Linux libmpv). The Linux section's package list, and the copyright files in
`app/resources/licenses/`, come from `collect-linux.sh`. **Re-pinning the Windows libmpv** (`fetch-windows.ps1`) means
updating `desktopApp/packaging/notices/windows.txt` (version, commits, licence, where its source is); packaging
refuses a libmpv that file doesn't name. The bundled libmpv/FFmpeg builds are GPL: see that file for what it means for
handing out the installers.
