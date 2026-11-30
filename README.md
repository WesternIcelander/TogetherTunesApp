# TogetherTunes apps

Native apps for TogetherTunes, the self-hosted media server built around shared listening rooms:
iOS, iPadOS and macOS (SwiftUI), Android (Jetpack Compose) and Windows and Linux (Compose Desktop with libmpv).
All logic lives in one Kotlin Multiplatform module, `shared/`.

| Folder | What |
| --- | --- |
| `shared/` | Kotlin Multiplatform: API client, auth, room client, sync engine, offline storage, view models. No UI. |
| `ui-compose/` | Compose Multiplatform screens shared by the Android and desktop apps. |
| `androidApp/` | The Android app (Compose, Media3 / ExoPlayer). |
| `desktopApp/` | The Windows / Linux desktop app (Compose Desktop, libmpv). |
| `apple/` | The iOS and macOS apps (SwiftUI, AVFoundation); the Xcode project is generated from `apple/project.yml`. |
| `build-logic/` | Gradle build logic (the UI strings check, the test server service). |
| `tools/` | `testserver.sh`, a throwaway server for tests. |

Requires **JDK 21**. Versions of every dependency are in `gradle/libs.versions.toml`.

## Commands

All from the repository root:

- **Shared module tests:** `./gradlew :shared:jvmTest` (fast), `./gradlew :shared:allTests` (every target, including the iOS simulator).
- **Android:** `./gradlew :androidApp:assembleDebug`, install with `./gradlew :androidApp:installDebug` on a running emulator.
- **Desktop:** `./gradlew :desktopApp:run`; installers with `./gradlew :desktopApp:packageDistributionForCurrentOS`.
  Until A4 every app opens on the A3 debug screen (add a server, sign in, pick a room, listen with the debug overlay).
  The desktop app keeps its data in Application Support / `%APPDATA%` / `$XDG_DATA_HOME`, or in
  `-Dtogethertunes.dataDir=<dir>` / `TOGETHERTUNES_APP_DATA` (e.g. a throwaway folder for a test server).
  Needs libmpv (client API 2.x): on macOS `brew install mpv` (found in `/opt/homebrew/lib` or `/usr/local/lib`);
  on Linux the distribution's `libmpv.so.2`; the installers bundle it (A11). Another build can be picked with
  `-Dtogethertunes.libmpv=<file or folder>` or `TOGETHERTUNES_LIBMPV` (order: `LibMpvLocator`). `:desktopApp:test`
  runs the libmpv tests, including the desktop player (`MpvPlatformPlayer`) against the shared sync engine in real
  time with test media made by ffmpeg (skipped where libmpv or ffmpeg isn't installed; no sound by default,
  `MPV_TEST_AO=coreaudio` plays through the real output, `MPVSYNC_VERBOSE=1` prints every drift sample).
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
- **UI strings check:** `./gradlew checkUiStrings` (also part of `check`).
- **Everything:** `./gradlew check` plus `xcodebuild test` for both Apple schemes.

## UI strings check

The apps never name an online service or product (YouTube, Spotify, TIDAL, …) in their own UI text.
`./gradlew checkUiStrings` fails when such a name (case-insensitive; the list is in
`build-logic/src/main/kotlin/io/siggi/togethertunes/buildlogic/uistrings/ServiceNames.kt`) appears in:

- string resources: Android and Compose resources (`values*/….xml`), Apple `.xcstrings`, `.strings` and `.stringsdict`;
- string literals in UI code: `ui-compose/`, `androidApp/`, `desktopApp/`, `apple/`, and the view models in
  `shared/` (files in a `viewmodel` package folder, or named `*ViewModel.kt`).

Comments, tests, API models and network code aren't scanned. A literal that never reaches the UI can be exempted
with a `// not-ui` comment on its line.
