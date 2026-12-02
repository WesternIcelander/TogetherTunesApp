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
| `tools/` | `testserver.sh`, a throwaway server for tests; `ios-uitests.sh`, the iOS test rounds; `sync-graphics.sh`, Siggi's icons and missing-cover pictures from the web; `app-icon.sh`, the app icons from the web's logo; `linux-mpris-check.sh`, the desktop app's MPRIS test in a Linux container; `linux-package.sh` / `windows-package.ps1`, the desktop installers. |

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
  The desktop app keeps its data in Application Support / `%APPDATA%` / `$XDG_DATA_HOME`, or in
  `-Dtogethertunes.dataDir=<dir>` / `TOGETHERTUNES_APP_DATA` (e.g. a throwaway folder for a test server).
  Needs libmpv (client API 2.x): on macOS `brew install mpv` (found in `/opt/homebrew/lib` or `/usr/local/lib`);
  on Linux the distribution's `libmpv.so.2`; the installers bundle it. Another build can be picked with
  `-Dtogethertunes.libmpv=<file or folder>` or `TOGETHERTUNES_LIBMPV` (order: `LibMpvLocator`). `:desktopApp:test`
  runs the libmpv tests, including the desktop player (`MpvPlatformPlayer`) against the shared sync engine in real
  time with test media made by ffmpeg (skipped where libmpv or ffmpeg isn't installed; no sound by default,
  `MPV_TEST_AO=coreaudio` plays through the real output, `MPVSYNC_VERBOSE=1` prints every drift sample).
- **Desktop installers** (jpackage with a trimmed `jlink` runtime and libmpv bundled; no Android SDK needed):
  - **Windows** (on Windows): `powershell -ExecutionPolicy Bypass -File tools\windows-package.ps1` builds the media
    controls helper, fetches libmpv (`desktopApp\native\libmpv\fetch-windows.ps1`: a pinned, hash-checked
    shinchiro/mpv-winbuild-cmake build; `-Latest` when the pinned one is gone) and runs `gradlew :desktopApp:packageMsi`
    (per-user MSI in `desktopApp\build\compose\binaries\main\msi\`), then the app's `--self-test`. Needs JDK 21,
    the WiX Toolset 3.14 on the `PATH`, 7-Zip (or Windows 11's `tar`), CMake and Visual Studio 2022 (the helper).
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
  when more than one is connected; `--help`). See [Signing for your own devices](#signing-for-your-own-devices).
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

Release signing (TestFlight, notarization, store builds) isn't set up yet.

## UI strings check

The apps never name an online service or product (YouTube, Spotify, TIDAL, …) in their own UI text.
`./gradlew checkUiStrings` fails when such a name (case-insensitive; the list is in
`build-logic/src/main/kotlin/io/siggi/togethertunes/buildlogic/uistrings/ServiceNames.kt`) appears in:

- string resources: Android and Compose resources (`values*/….xml`), Apple `.xcstrings`, `.strings` and `.stringsdict`;
- string literals in UI code: `ui-compose/`, `androidApp/`, `desktopApp/`, `apple/`, and the view models in
  `shared/` (files in a `viewmodel` package folder, or named `*ViewModel.kt`).

Comments, tests, API models and network code aren't scanned. A literal that never reaches the UI can be exempted
with a `// not-ui` comment on its line.
