# Implementation plan

Step-by-step plan for the TogetherTunes apps: iOS, iPadOS and macOS (SwiftUI), Android (Jetpack Compose) and Windows and Linux (Compose Desktop). They share one Kotlin Multiplatform module. Work top to bottom. Every `- [ ]` line is one step; everything else is context. See CLAUDE.md for how to mark steps, the git workflow, and what to do after each one.

Legend: `[ ]` todo · `[x]` done · `[?]` implemented, awaiting manual verification by a person · `[-]` dropped (say why)

Steps marked *(manual)* need a person: real devices, side-by-side sync checks, Windows or Linux machines, store accounts. Do everything an agent can (simulators, emulators, scripts, instructions written under the step), then mark the step `[?]`. **Manual steps don't block gates** (CLAUDE.md): Siggi checks the `[?]` steps in batches whenever convenient, and a failed check gets a fix step added where it belongs.

Steps marked *(needs server: …)* depend on a server feature that isn't live yet. If it still isn't live when the step comes up, follow CLAUDE.md "The server (upstream)": check with the `TogetherTunes` session, leave the step `[ ]` with a note, and stop.

Each milestone ends with a **gate** step (see CLAUDE.md "Gates").

**References:**
- **Server design:** `../plan/docs/` (`apps.md`, `ui.md`, `api.md`, `rooms.md`, `auth.md`, `libraries.md`, `media-types.md`).
- **Reference client:** the web client, `../web/src/`. It is the model for every behaviour ported into `shared/`; each step names the web module it follows.
- **Layout:** follow the web UI as built (`ui.md` and its "As built" notes) over the drawings in `../plan/drawings/`. Each step builds a layout in the platform's native controls (CLAUDE.md "Look native, lay out like the web UI").

**How the UI work splits:** a UI feature has a **Compose** step (`ui-compose/`, used by both the Android and the desktop app) and a **SwiftUI** step (`apple/`, iOS, iPadOS and macOS). The Compose step comes first and also builds the feature's **view models in `shared/`**: UI-free, with tests, and usable from Swift (no Compose or Android types in them). The SwiftUI step then uses the same view models and changes them only where Swift needs it. Platform-only work (players, login launchers, system integration) is split per platform.

---

## Open questions for Siggi

These aren't steps. Steps assume the default given here until Siggi answers. Record the answers here and in the notes log.

1. **Platform minimums:** iOS/iPadOS 15 (**confirmed by Siggi, 2026-11-29**: the iPhone X stays on iOS 15), macOS 13, Android 8.0 (API 26), Windows 10, current Linux x64.
2. **Admin pages and the item page's advanced tools** (trim, Find a music video, look up details online, custom cover) **stay in the web UI**; the app opens them in the system browser. **Encodes are in the app** (Siggi, 2026-11-29; A8). The app's item page covers details, editing, processing status, retry, pin and delete.
3. **IDs:** `io.siggi.togethertunes` (Apple and Android), app name "TogetherTunes" (**confirmed by Siggi, 2026-11-29**).
4. **Distribution** (Siggi, 2026-11-29): Siggi has an **Apple Developer account** (TestFlight, App Store, notarized macOS builds). There is **no Google Play developer account**: Android is distributed as a signed **APK** at first.
5. **Offline rules** (**confirmed by Siggi, 2026-11-29**): stored copies keep playing after the server purges an item or the user loses access; downloading needs no extra permission; video in offline playlists is per playlist, off by default; outdated copies are replaced on Wi-Fi.
6. **Desktop system media controls** (decided by Siggi, 2026-11-29): Linux through **`dbus-java`** (MPRIS), Windows through a **small native helper** (C++/WinRT around the System Media Transport Controls, called through JNA). Siggi has a **Windows machine** for building and testing.

---

## A0 — Skeleton

- [x] Repository basics and Gradle setup:
  - On `main`: `.gitignore` (Gradle, IDE, Xcode, `apple/*.xcodeproj`, build output, `local.properties`), and a short `README.md` with the commands from CLAUDE.md.
  - Gradle: wrapper (current stable Gradle), `settings.gradle.kts`, the version catalog `gradle/libs.versions.toml` with the pre-approved libraries, and empty modules `shared/`, `ui-compose/`, `androidApp/` and `desktopApp/`. `./gradlew help` works with JDK 21.
  - **UI strings check** (`./gradlew checkUiStrings`, part of `check`): fails when an online service's name (YouTube, Spotify, TIDAL and the others in CLAUDE.md, case-insensitive) appears in the app's own UI strings: the string resources (Compose resources, Android `strings.xml`, Apple `Localizable.xcstrings` / `.strings`) and the string literals in UI code (`ui-compose/`, `androidApp/`, `desktopApp/`, `apple/`, and `shared/`'s view models). API models, network code and comments aren't scanned; a literal that never reaches the UI can be exempted with a `// not-ui` comment on its line. A test with a planted name proves it fails.
  - Commit and `git push -u origin main`. (`plan` is already committed.)
  - Commits d613d14, 89d492b (the second adds the check's sources: their package folder was named `build/`, which `.gitignore` skips; the package is now `io.siggi.togethertunes.buildlogic.uistrings`). Tests: `./gradlew :build-logic:check` (14 scanner tests, 3 TestKit tests that run `checkUiStrings` and `check` in a throwaway build with a planted name, with the configuration cache), `./gradlew help` and `./gradlew check` with JDK 21, a name planted by hand in `ui-compose/` failing `check`, and `./gradlew check` from a fresh clone.
  - Decisions:
    - **Gradle 9.9.3** (current stable, wrapper with the distribution checksum). Catalog versions (all checked to exist): Kotlin 2.4.21, AGP 9.5.3, Compose Multiplatform 1.12.2 (Material 3 1.9.0), coroutines 1.11.0, serialization 1.13.0, datetime 0.8.0, Ktor 3.6.2, SQLDelight 2.4.1, SKIE 0.10.16 (supports Kotlin 2.4.21), Media3 1.11.1, Coil 3.6.3, JNA 5.19.1, dbus-java 5.2.2, Turbine 1.2.1, JUnit 6.1.3. All plugins are declared `apply false` in the root build, so their versions resolve on every build. The `shared/` library uses AGP 9's `com.android.kotlin.multiplatform.library` (in the catalog); there is no `kotlin-android` plugin since AGP 9 has Kotlin built in.
    - Configuration cache and build cache are on (`gradle.properties`).
    - The check lives in the included build `build-logic/` (plugin `togethertunes.ui-strings`, applied to the root project; the root `check` also runs `build-logic`'s tests). It lexes Kotlin, Java and Swift (comments, raw strings, `$x` / `${…}` / `\(…)` interpolation left out of the text), reads `<string>` / `<item>` texts of `values*/*.xml`, `.xcstrings` values (and keys without a source-language value) and `.strings` / `.stringsdict` (UTF-16 too). Test source sets and `*Tests` folders are skipped.
    - **`shared/`'s view models are the files in a `viewmodel` / `viewmodels` package folder or named `*ViewModel.kt`**; later steps put them there so the check sees them (recorded in CLAUDE.md).
    - The name list (`ServiceNames.kt`) holds the CLAUDE.md names plus common music and video services; short names and ordinary words (TIDAL, ATS, ETS2, Twitch, Pandora, Apple Music, …) match only as whole words, the others anywhere (so `openYoutubeLink` is caught).
- [x] `shared/` as a KMP module with the targets `androidTarget`, `jvm("desktop")`, `iosArm64`, `iosSimulatorArm64`, `macosArm64` and `macosX64`. kotlinx.coroutines, kotlinx.serialization, Ktor (engine per target) and SKIE are wired in. Add a `Greeting` placeholder with a test that runs under `:shared:jvmTest` and `:shared:iosSimulatorArm64Test`.
  - Commit 2db0db1. Tests: `./gradlew :shared:jvmTest :shared:iosSimulatorArm64Test :shared:testAndroidHostTest` (`GreetingTest`, 2 tests on each), `:shared:assemble` (Android AAR, desktop jar), `linkDebugFramework*` for all four Apple targets (the `Shared.framework` header has `Greeting` and SKIE's wrappers), `checkUiStrings`.
  - Decisions:
    - **Android target:** AGP 9's KMP library plugin declares it as `kotlin { android { … } }` (it replaces `androidTarget()`): namespace `io.siggi.togethertunes.shared`, compileSdk 37 (the installed platform), minSdk 26, with `withHostTest {}` so `commonTest` also runs on the JVM against the Android code (`:shared:testAndroidHostTest`).
    - **`:shared:jvmTest`** is an alias task for `desktopTest` (the JVM target is named `desktop`), so the command in CLAUDE.md works.
    - JVM toolchain 21; Android bytecode target 11.
    - Apple: a static framework named **`Shared`** per target (bundle ID `io.siggi.togethertunes.shared`). `macosX64` is deprecated by Kotlin (warns on every build) but kept as PLAN.md asks; its tests can't run on Apple silicon, so `kotlin.native.ignoreDisabledTargets=true` is set.
    - Engines: OkHttp on Android and desktop, Darwin in `appleMain` (iOS and macOS), through `internal expect fun createHttpClient()`. Ktor types stay `internal` so they aren't exported to the Swift header (exporting them caused SKIE name-collision warnings).
    - The SDK path is in a git-ignored `local.properties` (`sdk.dir=~/Library/Android/sdk`); without it (or `ANDROID_HOME`) the Android parts can't configure.
- [x] Compose app skeletons:
  - `ui-compose/` as a Compose Multiplatform module (Android + JVM targets) with a placeholder screen showing text from `shared`.
  - Android (`androidApp/`): minSdk 26, current targetSdk, a Material 3 activity with dynamic colour showing that screen. `assembleDebug` works; screenshot on the emulator.
  - Desktop (`desktopApp/`): a Compose Desktop window with Material 3 showing that screen. `:desktopApp:run` opens it on macOS; screenshot.
  - Commit 7627aa9. Tests: `./gradlew :ui-compose:desktopTest` (`PlaceholderScreenTest`: Compose UI test that the screen shows `Greeting().greet()`), `:androidApp:assembleDebug`, `:desktopApp:jar`, `:shared:jvmTest`, `checkUiStrings`. Installed on the emulator (`Medium_Phone_API_37.0`, API 37) and launched: shows "TogetherTunes on Android 37" in dynamic colours (screenshot `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/android-placeholder.png`). `:desktopApp:run` opens the window on macOS: "TogetherTunes on Mac OS X", dark scheme following the system (screenshot `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/desktop-placeholder.png`). Emulator and app stopped afterwards.
  - Decisions:
    - **`ui-compose/`**: KMP with AGP 9's KMP library plugin (`android {}`, namespace `io.siggi.togethertunes.ui`, compileSdk 37, minSdk 26) and `jvm("desktop")`; it exposes `shared`, Compose runtime/foundation/ui and Material 3 as `api`. `TogetherTunesTheme` (Material 3, light/dark from the system) takes its colour scheme from `expect fun platformColorScheme`: dynamic colour on Android 12+, the baseline scheme on older Android and on desktop. `PlaceholderScreen` shows the greeting from `shared`.
    - **Android**: application ID `io.siggi.togethertunes`, namespace `io.siggi.togethertunes.android`, minSdk 26, targetSdk/compileSdk 37 (the installed, current platform), `ComponentActivity` with edge-to-edge and `setContent`. The window theme is the platform's `Theme.Material.Light.NoActionBar` (no AppCompat / Material Components dependency; Compose draws everything). No launcher icon yet (system default).
    - **Desktop**: Kotlin JVM + Compose Multiplatform plugin, `compose.desktop.currentOs`, kotlinx-coroutines-swing; main class `io.siggi.togethertunes.desktop.MainKt`, window 1000×700 dp. Native distributions declared for MSI, DEB, RPM and DMG (`packageName` TogetherTunes; set up for real in A11).
- [x] Apple skeleton (`apple/`): `project.yml` for XcodeGen with an iOS target (iOS 15, iPhone + iPad) and a macOS target (macOS 13). A build phase runs the Gradle task that builds the `shared` XCFramework for the current platform and SDK. Each target shows a SwiftUI view with text from `shared` (through SKIE). `xcodebuild build` works for both; screenshot of the iOS simulator and of the macOS app.
  - Commit 03750cb. Tests: `xcodegen generate`; `xcodebuild build` for `TogetherTunes-iOS` (generic iOS Simulator, and generic iOS device with `CODE_SIGNING_ALLOWED=NO`) and `TogetherTunes-macOS` (generic macOS: universal arm64 + x86_64, minos 13.0, ad-hoc signed); `xcodebuild test` on both schemes (`GreetingTests`, 1 test each: iPhone 17 simulator, macOS); `./gradlew checkUiStrings`. Launched on the iPhone 17 and iPad Air 11-inch (M4) simulators (iOS 27.2) and on macOS: each shows "TogetherTunes on Version …" from `shared`. Screenshots `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/ios-placeholder-iphone.png`, `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/ios-placeholder-ipad.png`, `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/macos-placeholder.png`. Simulators shut down and the app quit afterwards.
  - Decisions:
    - **XcodeGen 2.49.0**, installed with Homebrew (`brew install xcodegen`, in the README). Targets `TogetherTunes-iOS` (iOS 15, iPhone + iPad, `TARGETED_DEVICE_FAMILY 1,2`) and `TogetherTunes-macOS` (macOS 13), both product `TogetherTunes`, bundle ID `io.siggi.togethertunes`; schemes of the same names. Info.plists are generated (`GENERATE_INFOPLIST_FILE`, display name, music category, generated launch screen and scene manifest on iOS). Sources: `apple/App/` (shared by both targets: `TogetherTunesApp`, `PlaceholderView`). No app icon yet.
    - **Framework integration:** instead of an XCFramework, the build phase (`apple/scripts/build-shared.sh`, always runs; Gradle is incremental) runs Kotlin's standard `:shared:embedAndSignAppleFrameworkForXcode`, which builds the static `Shared.framework` for exactly the SDK, architectures and configuration Xcode is building into `shared/build/xcode-frameworks/<config>/<sdk>`; `FRAMEWORK_SEARCH_PATHS` and `-framework Shared` link it. That's what "for the current platform and SDK" needs without building every slice. The script finds JDK 21 with `/usr/libexec/java_home -v 21` when `JAVA_HOME` is unset, and `ENABLE_USER_SCRIPT_SANDBOXING = NO`.
    - The iOS simulator build excludes x86_64 (`shared` has no `iosX64` target), so it's arm64 only; macOS builds universal (macosArm64 + macosX64).
    - macOS: ad-hoc signing (`CODE_SIGN_IDENTITY -`) and hardened runtime, no sandbox yet; real signing comes with the release builds. iOS has no team set (simulator builds don't need one; device builds will).
    - **XCTest targets** `TogetherTunesTests-iOS` / `-macOS` (hosted in the app) with `GreetingTests`, so `xcodebuild test` on both schemes (CLAUDE.md's gate) works from now on.
    - The Apple `Platform.name` is `NSProcessInfo.operatingSystemVersionString` ("Version 27.2 (Build …)"); left as is for the placeholder.
- [x] libmpv proof for desktop: JNA bindings for the handful of libmpv calls needed (`mpv_create`, `initialize`, `command`, `set/get_property`, `observe_property`, `wait_event`, the render API). Play a local file with audio and show its video frames in a Compose window through `mpv_render_context` (software render into an `ImageBitmap` first; a GPU path later if needed). Write down how libmpv is found: Homebrew on the macOS dev machine, bundled for Windows and Linux in A11. Measure CPU for 720p30.
  - Commit 8168997. Tests: `./gradlew :desktopApp:test` (`LibMpvLocatorTest`, 4 tests: lookup order per OS; `MpvSoftwareRendererTest`, 2 tests against real libmpv: an `av://lavfi:testsrc2` pattern with `ao=null` renders 320×180 non-black frames, and properties, commands and observed properties (`time-pos`, `pause`, `speed`, `volume`) work; skipped where libmpv isn't installed), `:desktopApp:jar`, `checkUiStrings`. `:desktopApp:run --args="--mpv-proof <file>"` played a generated 90 s 1280×720 30 fps H.264 (3 Mbit/s, x264 veryfast with noise) + AAC file with sound in a Compose window (screenshot `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/mpv-proof.png`); the app quit itself after the timed runs.
  - **CPU for 720p30** (MacBook Pro, Apple silicon, macOS 27.2, libmpv 0.42.0 from Homebrew, whole JVM process, steady state after 10 s): software decode (`hwdec=no`) **55–63 %** of one core, VideoToolbox decode with copy-back (`hwdec=auto-copy`) **49–56 %**; 30.0 fps rendered. For comparison, standalone `mpv` with its GPU output and software decode uses about 28 %. So the software render path (mpv's swscale conversion to `bgr0`, one copy into a Skia image, Compose drawing it scaled) costs about 30 % of a core on top of decoding. Acceptable for now (music videos at 720p30, and audio-only items render nothing); a GPU path (OpenGL render API into a Skia texture) stays an option if Windows/Linux machines struggle (A11 check).
  - **How libmpv is found** (`LibMpvLocator`, also in the README): (1) `-Dtogethertunes.libmpv` / `TOGETHERTUNES_LIBMPV` (file or folder); (2) bundled next to the app: Compose's `compose.application.resources.dir` and the jar's folder (A11 ships `libmpv-2.dll` / `libmpv.so.2` there); (3) on macOS Homebrew, `/opt/homebrew/lib` then `/usr/local/lib` (`brew install mpv`, installed on the dev machine in this step); (4) the system search (`jna.library.path`, the OS loader: a distribution's `libmpv.so.2`, `libmpv-2.dll` on the `PATH`). Only client API 2.x is accepted (`mpv_client_api_version`).
  - Decisions:
    - Bindings in `desktopApp/…/desktop/mpv/` (JNA interface mapping, dependency `jna` from the catalog): `LibMpv` (client.h and render.h calls; structs read and written by offset, 64-bit only), `Mpv` (options, `initialize`, `command`, typed `set`/`get` properties, `observe` with callbacks, one daemon event thread on `mpv_wait_event`, `close` = `mpv_terminate_destroy` after the render context is freed), `MpvSoftwareRenderer` (`MPV_RENDER_API_TYPE_SW`; the update callback only wakes a render thread, which renders `bgr0` straight into a reused Skia `Bitmap`'s pixels and publishes an immutable `Image` copy; mpv times frames to the audio clock with `BLOCK_FOR_TARGET_TIME`), `MpvVideoFrames` + `MpvVideo` (Compose `Canvas`, fit with black bars; the UI thread closes every frame older than the one it drew, so the ~3.7 MB native images don't wait for the GC). `vo=libmpv` is set so mpv never opens its own window.
    - No `setlocale(LC_NUMERIC, "C")` was needed: libmpv 0.42 creates handles in the JVM as is. If an older Linux libmpv refuses, add it there.
    - The proof (`MpvProof.kt`, `--mpv-proof`) is temporary scaffolding; the A3 desktop player builds on `Mpv` and `MpvSoftwareRenderer`, and the proof entry can go when A3's debug screen exists.
- [x] Test server helper: `tools/testserver.sh` (or a Gradle task).
  - It builds the server jar in `../` if needed, builds the server's test fixture (`../tools/testenv/fixture.mjs`) and copies its data dir to a temp dir.
  - It starts the server on a free port, prints the base URL and the manifest path, and stops the server on exit.
  - Integration tests (`:shared:desktopIntegrationTest`, kept out of `jvmTest`) use it.
  - It never touches `../config.json` or `../data/`.
  - Commit 036f85c. Tests: `./gradlew :shared:desktopIntegrationTest` (`TestServerTest`, 2 tests: `/api/server-info` names the server with the right `publicBaseUrl`; fixture user A gets a bearer token from `POST /api/auth/token` (201) that works on `/api/me`), run again with the configuration cache reused; `:shared:jvmTest :shared:testAndroidHostTest checkUiStrings :build-logic:check :desktopApp:jar` (no server started); `check --dry-run` doesn't include the integration tests. The script by hand: `-- <command>` mode (exit status passed through, temp dir removed), `--info-file` mode stopped with SIGTERM, and the starting process killed with `-9` (the script notices within a second and stops the server); no server or temp dir left over after any of them.
  - Decisions:
    - **`tools/testserver.sh`** (bash): builds the jar with `mvn -q package -DskipTests` in `../` when it is missing or older than `../pom.xml`, `../src/main` or `../web/src` (`--build` forces, `--no-build` skips), runs `../tools/testenv/fixture.mjs` (with `../web/node/node`; it rebuilds the fixture only when its key changed, `--rebuild-fixture` forces), copies `../.testenv/data` (APFS clone) and `manifest.json` into `mktemp -d` and starts the jar there with its own `--config` (bind `127.0.0.1`, a free port, `publicBaseUrl` = that URL, `data.dir` = the copy) and without the caller's `TOGETHERTUNES_*` variables, waits for `GET /api/server-info` 200 (90 s), and prints the base URL, the manifest copy and the log. Then it runs until Ctrl-C / SIGTERM, or with `-- <command>` runs the command with `TOGETHERTUNES_TEST_BASE_URL` / `TOGETHERTUNES_TEST_MANIFEST` and exits with its status. `--info-file` writes `baseUrl` / `manifest` / `log` as properties; `--port`, `--keep`. Cleanup (SIGTERM to the server, SIGKILL after 5 s, temp dir removed) runs on every exit, and also when the starting process disappears (polled every 0.5 s), so a killed Gradle daemon leaves nothing running. JDK 21 from `JAVA_HOME` or `/usr/libexec/java_home -v 21`.
    - **Gradle:** a build service `TestServerService` in `build-logic` (plugin `togethertunes.test-server`, extension `testServer.useIn(task)`) starts the script once per build on first use (from a `CommandLineArgumentProvider`, so only when a task using it actually runs; configuration-cache safe), passes `-Dtogethertunes.testserver.baseUrl` / `.manifest` / `.log` to the test JVM and stops the script when the build ends. Script output goes to `build/testserver/testserver.log`.
    - **`:shared:desktopIntegrationTest`**: an extra `integrationTest` compilation of the `desktop` target (source set `shared/src/desktopIntegrationTest/`, associated with `main`, so internals are visible) and a plain `Test` task (JUnit 4 through `kotlin-test-junit`, added to the catalog) rather than a Kotlin test run, so it stays out of `jvmTest`, `allTests` and `check`; the gate runs it separately (CLAUDE.md's "server integration tests"). Tests read the server through `TestServer` (`baseUrl`, `manifest` as JSON, `user("A")`).
- [?] Sync spike (throwaway code in `spike/`, removed at the end of A3): prove early that each native player can follow a room's timeline.
  - Runs against the local test server (the helper above), signed in with a token from `POST /api/auth/token` using the fixture user's password from the manifest; no login flow yet, and nothing from Siggi needed.
  - A bare WebSocket join to the fixture room, a simple clock sync (lowest RTT of 8 exchanges), and the current entry's position from the timeline anchor.
  - On each player (AVPlayer on the iOS simulator and macOS, ExoPlayer on the emulator, libmpv on desktop): start the current item at the right position, nudge the rate to hold the drift, and show the measured drift (player position vs. the timeline) on screen and in a log.
  - Record the drift each player holds after a start and after a skip, in the step's notes. If a player can't get within about 40 ms, stop and report before building the rest on it.
  - Commit b194f68. Tests: `./gradlew :spike:core:test` (`DriftControllerTest`), `:spike:desktop:installDist :spike:android:assembleDebug :desktopApp:jar :androidApp:assembleDebug checkUiStrings`, `xcodegen generate` + `xcodebuild build` of `SyncSpike-iOS` (simulator) and `SyncSpike-macOS`; then the runs below against `tools/testserver.sh` (all stopped afterwards: server, emulator, simulator, apps). How to run it all: `spike/README.md`.
  - **What it is:** `spike/driver.mjs` uploads a 150 s click-track audio item and a 90 s 720p30 video item (the fixture's items are 4 s, too short to measure holding), queues audio, video, audio in `testroom` and plays; `next` skips. `:spike:core` (plain JVM, used by Android and desktop) and a Swift copy in `spike/apple/`: password token, bare WebSocket join, clock sync (8 sequential exchanges, lowest RTT, every 15 s, EMA), signed media URLs (`POST /api/items/{id}/media-urls`, so no player needs headers), and a 250 ms loop: load at the timeline position, measure where a load/seek settles (as `SeekLanding`), learn a seek lead (and a separate load lead), re-seek up to twice when > 150 ms off, then the web's rate nudges; the drift and stats are on screen and in `DRIFT` log lines; `spike/analyze.mjs` summarises a log. Each run: player started ~6 s into the audio item ("start"), `next` 40 s later to the video ("skip"), ~35 s each.
  - **Results** (drift = player-reported position − timeline; steady = after first within 40 ms):
    - **AVPlayer, macOS 27.2:** start within 40 ms after 5.5 s, then median |drift| 8.9 ms, max 10.7; skip (video) within 40 ms after 2.0 s, then 24 ms flat (max 24.3). Position reports are exact (±0.1 ms), so a residual offset just sits there below the 40 ms band.
    - **AVPlayer, iOS simulator (iPhone 17, iOS 27.2):** start within 40 ms after 5.5 s, then median 0.9 ms, max 1.1; skip (video) within 40 ms after 3.0 s, then median 6.3 ms, p95 7.4 (screenshot `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/spike-ios.png`).
    - **libmpv 0.42, macOS (desktop JVM):** start within 40 ms after 3.9 s, then median 5.6 ms, p95 12.9, max 40.9 (one tick); skip (video) within 40 ms after 3.1 s, then median 8.9 ms, p95 24.3, max 29.8. Video `time-pos` moves in frame steps (33 ms), hence the spread.
    - **ExoPlayer, Android emulator (API 37):** not measurable on the emulator. Its reported position is a sawtooth (±120 ms, period ~3.2 s; measured with corrections off: the mean stays flat, so no real drift) from the emulator's audio HAL, so raw |drift| median is ~63 ms whatever the loop does; deciding on the 3.5 s mean drift (`smoothMs=3500`) held the *mean* at median 8 ms, max 28 ms after a skip (29 / 69 ms while converging after the start). Video doesn't play at all on this system image: every H.264 decode fails (`ERROR_CODE_DECODING_FAILED`; logcat shows SELinux denying the codec process the app's memfd, `queueCSDInputBuffer failed w/ error 14`), also with decoder fallback; so the Android skip was measured audio → audio (`driver.mjs setup audio,audio,audio`).
  - **Findings for A3:**
    - Starts and seeks land late by a player-specific amount (AVPlayer ~135–190 ms after ready + seek, libmpv ~200 ms on `loadfile` and ~45 ms on a seek, ExoPlayer ~470 ms on load): a learnt lead per player (separate for loads and seeks) gets the second load within 40 ms at once. A3's exact starts (`setRate(_:time:atHostTime:)` + `preroll`) should remove most of this on Apple.
    - **AVPlayer loses ~30 ms of position on every rate change** (both directions, very consistent); without allowing for it a nudge ends ~30–38 ms off. The spike learns that step and stops the nudge early (then ~9 ms). The A2/A3 sync engine needs this per-player "rate change cost" (or few, larger corrections) for AVPlayer.
    - On the iOS simulator an `AVPlayerItem` attached to a player at rate 0 never became `readyToPlay`; the spike starts it muted at rate 1, seeks when ready and unmutes after the seek. Recheck on devices in A3 (macOS didn't need it).
    - Players with a noisy position (ExoPlayer on the emulator; maybe some Bluetooth paths) need the drift filtered before rate decisions; the web's per-tick decisions chase noise there.
  - **[?] — still needs checking by a person:** the ExoPlayer result on a **real Android phone** (the emulator can't show it, see above): install `:spike:android`, follow `spike/README.md` (USB with `adb reverse`), run the start + skip scenario once without and once with `-e smoothMs 3500`, and run `spike/analyze.mjs` on the `adb logcat -s SPIKE:I` output; the steady drift should be within about 40 ms. Also confirm a video item plays (decoding works on hardware). If it can't, report before A3 builds the Android player on ExoPlayer.
- [x] Gate A0: every app builds and starts on its platform (Android emulator, iOS simulator, macOS, desktop JVM on macOS), and `./gradlew check` passes.
  - Commit d6933a8 (fix found by the gate). Steps: all `[x]` except the sync spike's `[?]` (manual: ExoPlayer on a real phone), which doesn't block the gate.
  - The first `./gradlew check` failed: `:spike:android:lintDebug` (6× `UnsafeOptInUsageError`, Media3 `@UnstableApi` calls in the spike's `SpikeActivity.kt`; the spike step hadn't run `check` with the spike modules in). Fixed with `@OptIn(UnstableApi::class)` on `ExoSpikePlayer` and `onCreate` (a file-level `@file:OptIn` isn't accepted by lint).
  - Full check, all passing: `./gradlew check`; `./gradlew :shared:desktopIntegrationTest --rerun` (`TestServerTest`, 2 tests, test server stopped afterwards); `xcodegen generate`, then `xcodebuild test` on `TogetherTunes-iOS` (iPhone 17 simulator, iOS 27.2) and `TogetherTunes-macOS` (`GreetingTests`, passing on both).
  - Apps started: Android on the emulator (`Medium_Phone_API_37.0`; `assembleDebug`, installed, "TogetherTunes on Android 37", screenshot `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/gate-a0-android.png`); iOS on the iPhone 17 simulator ("TogetherTunes on Version 27.2 …", screenshot `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/gate-a0-ios.png`); macOS app from the test build (window showing "TogetherTunes on Version 27.2.1 …"); desktop JVM via `:desktopApp:run` (window "TogetherTunes", "TogetherTunes on Mac OS X", screenshot `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/gate-a0-desktop.png`). Emulator killed, simulator shut down, apps quit afterwards.

## A1 — Shared core: API and login

- [x] API models in `shared/` (kotlinx.serialization, unknown keys ignored, defaults for optional fields): actor, item (with `you`), library entry, playlist and entries, room (with `you` and settings), room state and its deltas, history entry, error `{error:{code,message}}`, OAuth error, cursor pages. Add tests that parse sample JSON taken from `../plan/docs/api.md` and from a running test server.
  - Commit 09c7783. Tests: `./gradlew :shared:jvmTest :shared:iosSimulatorArm64Test :shared:testAndroidHostTest` (`DocSamplesTest` 12, `ServerSamplesTest` 11, plus `GreetingTest`), `./gradlew :shared:desktopIntegrationTest` (`ApiModelsLiveTest` 2 + `TestServerTest` 2; test server stopped afterwards), `:androidApp:assembleDebug :desktopApp:jar checkUiStrings`, `xcodegen generate` + `xcodebuild build` of `TogetherTunes-iOS` (iPhone 17 simulator) and `TogetherTunes-macOS`.
  - What's there: package `io.siggi.togethertunes.shared.api.model`. `ApiJson` (`ignoreUnknownKeys`, `coerceInputValues` so a `null` for a non-null field takes its default, `explicitNulls = false`); `Actor`; `ItemSummary` (the list form: library, playlists, search, histories) and `ItemDetails` (`GET /api/items/{id}` with `you`, song details, `undo`, `stillImage`, `pinned`, `trim`, `links`); `LibraryEntry`, `SearchResult`; `Playlist`, `PlaylistWithEntries`, `PlaylistEntry`; `Room` (REST, with `RoomYou`, `RoomRestriction`, `adjusted`, `listeners`) and typed `RoomSettings` (every setting of `rooms.md`, nested groups, the server's defaults); `RoomState` (the socket's `state`: `RoomInfo` with its `you`, `Timeline`, `CurrentEntry`, `WaitingEntry`, `RoomHistoryEntry`, `SkipVotes`, `Presence`, `OutputView`); `ServerMessage` (sealed: `State`, the deltas `Timeline` / `Presence` / `Queue` (`upsert`/`removed`/`order`, as built, not the doc's per-op sketch) / `OutputStatus`, plus `Time`, `Identity`, `Ack` (`rid` + the other fields as a `JsonObject`), `Error`, `RequestNew`, `RequestProgress`, `Ingest`, `Kicked`, `Sound`, `SoundReleased`, `Unknown` for types this client doesn't know) with `ServerMessage.parse(text)`; `RoomHistoryPage`/`RoomHistoryRow` (`GET /api/rooms/{id}/history`) and `PlayHistoryEntry` (`GET /api/me/history`); `ApiErrorBody`/`ApiError` (with `needs_classification`'s `itemId`/`suggested`/`uploadId` and `invalid_link`'s `reason`/`index`); `OAuthError` (`error`, `error_description`) and `OAuthErrorCode`; generic `CursorPage<T>`.
  - Decisions: open value sets (media types, statuses, roles, control modes, sections, timeline states, play sources) are **strings with constant objects** (`MediaType`, `ItemStatus`, `TimelineState`, …), like the web's `| string` types, so a value a newer server adds never fails a parse. `voteSkipThreshold` (a number or `"off"`) is `VoteSkipThreshold(fraction: Double?)` with its own serializer. Times are epoch-ms `Long`s. `rid` comes back as text whether the server echoes a number or a string. Applying deltas to a state is left to A2's room state store. `GET /api/me`, `server-info` and the token response aren't in this step's list and come with the steps that use them.
  - Sample JSON: `ServerSamples.kt` (commonTest) was captured from `tools/testserver.sh` (REST as user A; socket messages while queueing, playing and skipping in `testroom`; queue deltas from the same room with over 200 waiting entries, `order` cut to three ids). `ApiModelsLiveTest` (desktopIntegrationTest) parses the same endpoints and the socket messages live (join, `time`, `queue.add` acks, play, next, pause → `timeline` delta, an `error` reply) and fails on any `Unknown` message type.
- [x] HTTP client:
  - A base URL per server and the bearer token from the token store.
  - Errors mapped to typed exceptions: `needs_classification` with `itemId` and `suggested`, `507`, `401`, `403`, `404`, `429`.
  - Cursor paging helpers, and NDJSON streaming for `POST /api/imports/youtube` (check `Content-Type`).
  - Tests with Ktor MockEngine.
  - Commit 19fd197. Tests: `./gradlew :shared:jvmTest :shared:iosSimulatorArm64Test :shared:testAndroidHostTest` (`ApiClientTest` 27, MockEngine, plus the earlier model tests), `./gradlew :shared:desktopIntegrationTest` (new `ApiClientLiveTest` 1 + `ApiModelsLiveTest` 2 + `TestServerTest` 2; test server stopped afterwards), `:androidApp:assembleDebug :desktopApp:jar checkUiStrings`, `xcodegen generate` + `xcodebuild build` of `TogetherTunes-iOS` (iPhone 17 simulator) and `TogetherTunes-macOS`.
  - What's there: package `io.siggi.togethertunes.shared.api`. `ApiClient(baseUrl, tokens: BearerTokenSource, engine?)`, one per server: `baseUrl` is the server's `publicBaseUrl` (trailing `/` dropped, a path prefix works), paths from the root; the token is read from `BearerTokenSource` (a `fun interface`, `suspend fun bearerToken(): String?`, for the token store step to provide) on every request, `authenticated = false` leaves it out (server-info, password token). `request(method, path, deserializer, body?)`, `send`, and reified `get` / `post` / `put` / `delete`; JSON through `ApiJson`. Paging: `page(path, itemSerializer, cursor, limit)`, `pages(...)` (a `Flow` of pages until no `nextCursor`, stops if a cursor repeats) and `items(...)`; `pagePath` adds `cursor`/`limit` to a path that may have its own query. `importYoutube(YoutubeImportRequest): Flow<YoutubeImportEvent>` (`Progress(stage, text)`… then `Result(YoutubeImportResult)`) with `Accept: application/x-ndjson`; the answer's `Content-Type` decides between the stream and the plain answer (a known item, or an error before the lookup); unknown line types are skipped; a stream that ends without `result` is a `NetworkException`. Models `YoutubeImportRequest`, `YoutubeImportResult` (with `entry`), `YoutubeLookupStage` in `api.model`.
  - Errors: `ApiException(status, code, message, error, retryAfterSeconds)` with `NeedsClassificationException` (`itemId`, `suggested`, `uploadId`; for code `needs_classification` with an `itemId`, whatever the status), `NotAuthenticatedException` (401), `ForbiddenException` (403), `NotFoundException` (404), `RateLimitedException` (429), `InsufficientStorageException` (507), `NetworkException` (status 0, `network_error`: unreachable, broken or cut-off stream); other statuses stay a plain `ApiException` (e.g. `422 youtube_failed` with its `retryAfterSeconds`). The stream's `error` line maps the same way using its own `status` and `retryAfter`. A body that isn't an API error gives `http_<status>` with the status text (like the web's `api.ts`); an unreadable success body `invalid_response`. `Retry-After` is read as seconds (an HTTP date is ignored). Public suspend functions carry `@Throws(ApiException::class, CancellationException::class)` for Swift.
  - Decisions: **redirects aren't followed** (the bearer token would go along to wherever one points; the base URL is the server's own `publicBaseUrl`, so a 3xx is an `http_3xx` error). The import flow is a `channelFlow`: on Apple Ktor runs `execute`'s block in another context where a plain `flow` may not emit (found by `iosSimulatorArm64Test`); a failure is sent as the last element and rethrown downstream, so stages sent before it still arrive first, and a collector's own exception passes through unchanged. Nothing in the client logs. Engine: the platform default (`HttpClient()`: OkHttp on Android/desktop, Darwin on Apple) unless one is passed; no timeouts set (an import's lookup can take long), left to the steps that need them.
- [x] Server list: the user types a URL (with or without a scheme or path, or a room link); the app normalises it, calls `GET /api/server-info`, and checks that it's a TogetherTunes server with a compatible `apiVersion`. Use the returned `publicBaseUrl`, and store several servers with name, icon and active account.
  - Commit 5ae5cb5. Tests: `./gradlew :shared:jvmTest :shared:iosSimulatorArm64Test :shared:testAndroidHostTest` (new `ServerAddressTest` 11, `ServerCheckerTest` 15 with MockEngine, `ServerListTest` 8 incl. the file storage, on all three), `./gradlew :shared:desktopIntegrationTest` (new `ServerCheckerLiveTest` 2: the typed forms against the test server, and a stored list through `FileServerListStorage`; plus the earlier live tests; test server stopped afterwards), `:androidApp:assembleDebug :desktopApp:jar checkUiStrings`, `xcodegen generate` + `xcodebuild build` of `TogetherTunes-iOS` (simulator) and `TogetherTunes-macOS`.
  - What's there: `api.model.ServerInfo` (+ `AppLoginInfo`). Package `io.siggi.togethertunes.shared.servers`:
    - `ServerAddress.parse(input)`: trims; no scheme → try `https` then `http`; a typed scheme other than http/https, spaces, no host, or a `user@` → `InvalidServerAddressException`. Host lower-cased (IPv6 bracketed again), port kept unless the scheme's default, query/fragment dropped. The path is cut before the first segment that is one of the site's routes (`rooms`, `r`, `api`, `library`, `link`, `authorize`, … from `router.ts` / `StaticFiles.isAppPath`), or a file-like last segment is dropped; the rest is the likely path prefix (`publicBaseUrl` may have one), and `candidates(scheme)` tries it then shorter prefixes down to the root (at most 4 per scheme). A room link (`/rooms/{ref}[/now-playing|/manage]`, `/r/{slug}`) gives `roomRef` (decoded). `normalizeBaseUrl` is the stored/compared form.
    - `ServerChecker(engine?).check(input)` → `CheckedServer(baseUrl, info, roomRef)`: `GET {candidate}/api/server-info` (no auth, 10 s connect / 20 s request timeout), `name == "TogetherTunes"`, `apiVersion` in `MIN_API_VERSION..MAX_API_VERSION` (1..1; above → `IncompatibleServerException` "This server needs a newer version of the app", below → "This server is too old for this app"). Then it switches to the normalised `publicBaseUrl`, and when that differs from where the server was found it asks it once more there, which must answer with the same `publicBaseUrl` (else `PublicAddressUnreachableException`, naming the address). Errors are a sealed `ServerCheckException` (`code` + the app's own message): `invalid_address`, `unreachable`, `not_togethertunes`, `incompatible`, `public_address_unreachable`.
    - `ServerList(storage)`: `state: StateFlow<ServerListState>` (servers in the order added, `activeServerId`); `load`, `add(checked, name?)` (an already-added `publicBaseUrl` is refreshed, not duplicated; becomes active), `rename` (blank → the default name), `remove` (active falls back to the first remaining), `setActiveServer`, `putAccount` / `removeAccount` / `setActiveAccount`. `SavedServer`: app-side random `id`, `name`, `baseUrl`, `iconUrl`, `version`, `apiVersion`, `appLogin`, `accounts: List<SavedAccount(userId, username, displayName, avatarUrl)>`, `activeAccountId`. Every change is written first and only then shown; an unreadable stored list starts empty. `FileServerListStorage(path)` writes UTF-8 JSON atomically (JVM: temp file + atomic move; Apple: `writeToFile:atomically:`), creating the folder; file name `ServerList.FILE_NAME` (`servers.json`) in the app's data folder, wired in by the app steps.
  - Decisions:
    - **Default server name:** `server-info`'s `name` is always "TogetherTunes" (it names the software), so a server is shown as its address without the scheme (`tunes.example`, `example.com:8443/tunes`) until the user renames it.
    - **Plain HTTP only when HTTPS got no answer at all** (e.g. `localhost:8080`); never after an `https` server answered, even with a 404. Redirects to another `…/api/server-info` are followed (at most 3; no token involved), so an `http.insecureBaseUrl` address that 301s to HTTPS works.
    - A newer `apiVersion` than the app knows is refused (the server raises it only for breaking changes).
    - Tokens aren't in the list: the token storage step keys them by `SavedServer.id` + `userId`. Removing a server here doesn't delete tokens or media; those steps hook in.
    - Kotlin/Native (iosSimulatorArm64) threw a wrong `ClassCastException` for a `try` expression whose `catch` blocks `continue` the loop; `check` is written without that.
- [x] Secure token storage, as an interface in `shared/` with one implementation per platform:
  - Keychain on iOS and macOS.
  - Android Keystore-backed storage.
  - Desktop: macOS Keychain, Windows Credential Manager or libsecret, through JNA, with an encrypted-file fallback that is reported to the user.
  - Tests per platform where possible.
  - Commit 2825627. Tests: `./gradlew :shared:jvmTest :shared:testAndroidHostTest :shared:iosSimulatorArm64Test :shared:macosArm64Test` (new `TokenStoreTest` 8 and `ServerListTokensTest` 2 on every target; `DesktopTokenStoreTest` 5 on the JVM, against the real macOS Keychain through JNA; `KeychainTokenStoreTest` on macOS, the real login keychain), `xcodegen generate` + `xcodebuild test` on `TogetherTunes-iOS` (iPhone 17 simulator) and `TogetherTunes-macOS` (new `KeychainTokenStoreTests` 2, hosted in the app, through SKIE), `:androidApp:assembleDebug :androidApp:lintDebug :desktopApp:jar checkUiStrings`. **Android Keystore on the emulator** (`Medium_Phone_API_37.0`): the debug build's `TokenStoreCheckActivity` (`adb shell am start -W -n io.siggi.togethertunes/io.siggi.togethertunes.android.TokenStoreCheckActivity`, then `adb logcat -d -s TokenStoreCheck`) logged `OK (API 37)`; emulator stopped. **libsecret on Linux** (Docker, `eclipse-temurin:21-jdk` on linux/arm64 with `libsecret-1-0`, `gnome-keyring`, `dbus`; `DesktopTokenStoreTest` run with JUnitCore from the Gradle test classpath): with an unlocked gnome-keyring under `dbus-run-session` all 5 pass against the real Secret Service; with a session bus but no keyring, and with no D-Bus at all, the system store is reported unavailable and `open` falls back to the encrypted file (both pass). No test entries were left in the login keychain.
  - What's there: package `io.siggi.togethertunes.shared.auth`.
    - `TokenStore` (`get` / `put` / `delete` / `deleteServer`, keyed by `SavedServer.id` + user id; suspend, `@Throws(TokenStoreException)`), `kind: TokenStorageKind` (`SYSTEM` or `ENCRYPTED_FILE`); `TokenStoreException` (messages never hold a token). `CachingTokenStore` keeps tokens in memory (the API client asks on every request; a failed change drops the cached entry). `TokenStore.bearerTokenSource(serverId, userId)` is the `ApiClient`'s `BearerTokenSource`. Server and user ids must be non-empty (no `/` in a server id); a token is at most 2560 UTF-8 bytes (Credential Manager's limit).
    - `ServerList(storage, tokens)`: `remove` deletes the server's tokens and `removeAccount` the account's token **before** the list changes (a failure changes nothing).
    - **Apple:** `KeychainTokenStore()` (appleMain, Security framework through cinterop): generic passwords, service `io.siggi.togethertunes.token/<serverId>`, account = user id, label "TogetherTunes". iOS: `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` (background playback while locked; not migrated to other devices). macOS: the login keychain, since the data protection keychain needs a provisioning profile (`keychain-access-groups`) that the ad-hoc signed builds don't have; **revisit with release signing (A11)**. Ad-hoc builds get a new code signature each build, so macOS may ask once for keychain access after a rebuild.
    - **Android:** `AndroidTokenStore.create(context)`: AES-256-GCM, key `io.siggi.togethertunes.tokens` generated in the Android Keystore (non-exportable), ciphertexts (IV + ciphertext + tag, base64, associated data = server + user) in `noBackupFilesDir/tokens.json`. Kind `SYSTEM`. An entry that no longer decrypts (key gone) counts as signed out. Not `androidx.security:security-crypto` (deprecated in 1.1.0).
    - **Desktop:** `DesktopTokenStore.open(dataDir)` → `OpenedTokenStore(store, systemStoreProblem)`: by `os.name`, `MacKeychainTokenStore` (Security + CoreFoundation `SecItem*` via JNA), `WindowsCredentialTokenStore` (`CredWriteW` / `CredReadW` / `CredDeleteW` / `CredEnumerateW`, generic credentials `io.siggi.togethertunes.token/<serverId>/<userId>`, `CRED_PERSIST_LOCAL_MACHINE`), or `LibsecretTokenStore` (`secret_password_*_sync` with JNA varargs, schema `io.siggi.togethertunes.token`, attributes `server`, `user`, default collection). It probes by writing, reading and deleting an entry (a Secret Service can answer lookups with no collection to store into). If the probe fails (or the library is missing), the fallback is `tokens.json` + `tokens.key` (random AES-256 key, owner-only `rw-------`) in the data dir, kind `ENCRYPTED_FILE`; the app shows its notice from `kind` (wired into the UI with the sign-in / settings screens). When the system store works again, tokens in the fallback file move into it and the files are deleted. JNA is now a `desktopMain` dependency of `shared`.
  - **Not run here:** the Windows Credential Manager code is compiled but untested (no Windows machine available to the agent). `DesktopTokenStoreTest.systemStoreContract` exercises it when `:shared:jvmTest` runs on Windows (and libsecret on a Linux desktop); run it there once (Siggi's Windows machine, A11 at the latest). The Android check ran on API 37 only (the only emulator image); API 26–27 Keystore AES-GCM is supported (API 23+).
- [x] App login (authorization code with PKCE), shared part: a verifier and its S256 challenge, `state`, the `/authorize` URL with `device_name`, the redirect check (`state`, `error=access_denied`), and the `POST /api/oauth/token` exchange. A code works once, and using it a second time revokes the token the first exchange gave, so a successful exchange is never retried (a network error after sending isn't retried either; the user starts again). Tests.
  - Commit 19d496f. Tests: `./gradlew :shared:jvmTest :shared:testAndroidHostTest :shared:iosSimulatorArm64Test :shared:macosArm64Test` (new `PkceTest` 5 and `AppLoginTest` 20, MockEngine, on every target), `./gradlew :shared:desktopIntegrationTest --tests '*AppLoginLiveTest'` (new, 1: Allow and Deny played by a cookie session of fixture user A against the live test server; the token works on `GET /api/me` and its session has the device name as `label`; test server stopped afterwards), `:androidApp:assembleDebug :desktopApp:jar checkUiStrings`, `xcodegen generate` + `xcodebuild build` of `TogetherTunes-iOS` (simulator) and `TogetherTunes-macOS`.
  - What's there: package `io.siggi.togethertunes.shared.auth`.
    - `Pkce`: `generate()` → `PkcePair(verifier, challenge)` (32 secure random bytes as base64url without padding, 43 characters; `toString` leaves the verifier out), `challengeOf` (base64url(SHA-256) without padding; RFC 7636 Appendix B's example is a test), `isValidVerifier`, `newState()` (the same 43-character form). SHA-256 is a small common-code implementation (`Sha256`, tested with FIPS 180-4 vectors and the padding edges); secure random bytes are `expect`/`actual` (`SecureRandom` on Android/desktop, `SecRandomCopyBytes` on Apple).
    - `AppLogin(engine?)`: `start(baseUrl, appLogin, redirectUri, deviceName)` → `AppLoginRequest` (`authorizeUrl` with `response_type`, `client_id=togethertunes-app`, `redirect_uri`, `code_challenge`, `code_challenge_method=S256`, `state`, `device_name`; `redirectUri`, `tokenEndpoint`, `deviceName`, `state`); `finish(request, callbackUrl)` = `request.parseCallback(url)` then `exchange(request, code)` (form POST, `Accept: application/json`, no token or cookie, redirects not followed, 15 s connect / 30 s request) → `AppLoginResult(accessToken, expiresInSeconds, user: Me)`. Helpers: `APP_SCHEME_REDIRECT` (`togethertunes://auth/callback`), `loopbackRedirectUri(port, ipv6)`, `isAllowedRedirectUri` (the server's exact list; `start` refuses anything else), `cleanDeviceName` (trim, at most 64 characters without splitting a surrogate pair, blank → none so the server's default applies).
    - `parseCallback`: the URL must be the redirect (scheme, host, port, path), each parameter at most once; `state` must match (constant-time compare), also before looking at `error`, else `AppLoginStateMismatchException`; `error=access_denied` → `AppLoginDeniedException`; another `error` → `AppLoginCallbackException` with it; then a non-empty `code`.
    - **Never retried:** each `AppLoginRequest` claims its exchange (atomic flag) before sending, so a second `exchange`/`finish` throws `AppLoginAlreadyUsedException` without a request, after a success, an OAuth error or a network error alike (`isExchanged` tells). A redirect check that fails sends nothing and leaves the request usable for the right answer.
    - Errors: sealed `AppLoginException(code, message)`: `Denied`, `StateMismatch`, `Callback`, `Token(status, error, description)` (the server's OAuth error; a non-OAuth body gives `http_<status>`), `AlreadyUsed`, `Network`, `InvalidResponse` (unreadable 200, no `access_token`, a `token_type` other than Bearer (any case), or no user id). Messages are the server's `error_description` where there is one, else the app's own generic text (no service names).
    - `api.model.Me`: `GET /api/me` for a user (also the token response's `user`): `kind`, `id`, `username`, `displayName`, `roles`, `mustChangePassword`, `name`, `isGuest`, `hasPassword`, `avatarUrl`, `permissions`, `libraryVersion`; for the session lifecycle step to reuse.
  - Decisions: the `/authorize` and token endpoints come from `server-info`'s `appLogin`, but only when they are the base URL or under it (a look-alike prefix like `https://tunes.example.evil` doesn't count); otherwise the standard paths under the base URL are used, so the code and verifier never go to another site. Nothing logs; `toString` of the request and result leaves out the verifier, state, code and token. Storing the token (token store, server list account) is left to the launcher / session steps that call this.
- [x] App login launchers, one per platform:
  - **Apple:** `ASWebAuthenticationSession` with the callback scheme `togethertunes` (iOS and macOS). The scheme is registered in `project.yml`.
  - **Android:** Custom Tabs (AndroidX Browser), with an intent filter for `togethertunes://auth/callback`. If no browser supports Custom Tabs, fall back to the default browser.
  - **Desktop:** a one-shot loopback listener on `127.0.0.1` with a random port and path `/callback`. It opens the default browser, answers the browser with a small "You can close this window" page, and times out.
  - Commit 80bb621. Tests: `./gradlew :shared:jvmTest :shared:testAndroidHostTest :shared:iosSimulatorArm64Test :shared:macosArm64Test` (new `AppLoginLauncherTest` 4 on every target; `LoopbackLoginLauncherTest` 8 on the JVM: the page and its headers, the listener closing after the answer, stray requests (an idle preconnect, `/favicon.ico`, another path, POST, a wrong or missing `state`) not ending the login, Deny and other errors coming back, timeout, no browser, cancelling), `./gradlew :shared:desktopIntegrationTest --tests '*AppLoginLiveTest'` (new `loopbackLauncher`: the real listener gets the live test server's redirect after Allow and the token works on `/api/me`; test server stopped), `:androidApp:assembleDebug :androidApp:lintDebug :desktopApp:jar checkUiStrings`, `xcodegen generate` + `xcodebuild test` on `TogetherTunes-iOS` (iPhone 17 simulator) and `TogetherTunes-macOS` (new `BrowserLoginTests` 4: the scheme matches the shared redirect and is in the built Info.plist, error mapping, cancelling before the sheet).
  - **Android, end to end on the emulator** (`Medium_Phone_API_37.0`, Chrome, test server through `adb reverse`), with the debug build's `AppLoginCheckActivity` (`adb shell am start -n io.siggi.togethertunes/io.siggi.togethertunes.android.AppLoginCheckActivity --es baseUrl http://127.0.0.1:PORT`, result in `adb logcat -s AppLoginCheck`): the Custom Tab opened the server's login view; closing the tab logged `FAILED cancelled`; signing in as `alice` and Allow on the consent page (it named the device "Emulator sdk_gphone64_arm64") logged `OK user=alice` with the app back in front; a second run went straight to the consent page (the tab's sign-in is reused), Deny logged `FAILED access_denied`; with Chrome disabled, `FAILED no_browser`. Screenshots `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/android-login-2.png` (login view in the tab), `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/android-login-consent.png`. Emulator and server stopped afterwards.
  - **iOS simulator:** the debug build's check (`xcrun simctl launch --console-pty booted io.siggi.togethertunes -appLoginCheck http://127.0.0.1:PORT`, prints `AppLoginCheck: OK user=…` / `FAILED <code>`) started the session: the system's "“TogetherTunes” Wants to Use “127.0.0.1” to Sign In" prompt (screenshot `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/ios-login-prompt.png`). Going further needs taps an agent can't give the simulator without a UI test target; **still worth trying by hand** once (iOS device or simulator, and macOS): Continue, sign in, Allow → `OK user=…`; Cancel → `FAILED cancelled`. Simulator shut down afterwards.
  - What's there:
    - `shared` (`auth`): `AppLoginLauncher` (`suspend fun authorize(start: (redirectUri) -> AppLoginRequest): String`: prepares the redirect, lets the caller build the request for it, opens the browser and returns the callback URL unchecked) and `AppLogin.signIn(launcher, baseUrl, appLogin, deviceName)` (start, browser, `finish`). New `AppLoginException`s: `AppLoginCancelledException` (`cancelled`), `AppLoginTimeoutException` (`timeout`), `AppLoginBrowserException` (`no_browser`, "…Try signing in with a code instead.").
    - **Desktop** (`shared/desktopMain`, so the integration tests use it): `LoopbackLoginLauncher(timeout = 5 min, openBrowser)`. A `ServerSocket` on `127.0.0.1`, port 0, a virtual thread per connection (10 s read timeout, 16 KiB head limit), a minimal HTTP/1.1 reader (no server library). Only `GET /callback` with this login's `state` completes it (others: 404 / 405 / 400, and the listener keeps waiting); the page is small inline HTML (`no-store`, `no-referrer`, a CSP with no scripts; "You can close this window and go back to TogetherTunes.", or a denied / failed text). The socket closes on the answer, the timeout (`AppLoginTimeoutException`) and cancellation. `openInDefaultBrowser`: `java.awt.Desktop.browse`, else `open` / `rundll32 url.dll,FileProtocolHandler` / `xdg-open`; a failure is `AppLoginBrowserException`. Bringing the app window to the front after the answer is left to the sign-in screen.
    - **Android** (`androidApp/…/login/`): `CustomTabsLoginLauncher(context)`, `LoginBrowserActivity` (invisible, `singleTask`, translucent: opens the browser once, gets the redirect in `onNewIntent`, closes; resumed without one = cancelled) and `AuthRedirectActivity` (exported, `Theme.NoDisplay`, the intent filter for `togethertunes://auth/callback`, forwards to `LoginBrowserActivity` with `CLEAR_TOP | SINGLE_TOP`). The browser: `CustomTabsClient.getPackageName(context, null)` (the default browser first if it supports Custom Tabs) in a Custom Tab, else `ACTION_VIEW` in the default browser; none at all → `no_browser`. `<queries>` for https browsers and `CustomTabsService` (package visibility). One login at a time (`PendingAppLogin`, in memory: if Android ends the process while the browser is open, the user starts again). Dependencies `androidx.browser` and `kotlinx-coroutines-android` (both pre-approved).
    - **Apple** (`apple/App/Login/`): `BrowserLogin` (`@MainActor`; `signIn(appLogin:baseUrl:info:deviceName:)` and `authorize(url:)`): `ASWebAuthenticationSession` with callback scheme `togethertunes`, `prefersEphemeralWebBrowserSession = false` (the browser's sign-in is reused), the key window as anchor, task cancellation closes the sheet; `BrowserLoginError.cancelled` / `.noBrowser` with the shared exceptions' codes and messages. The iOS 15-compatible initializer is used (the `Callback` API is iOS 17.4+). `project.yml` registers `CFBundleURLTypes` (`togethertunes`) through XcodeGen's `info:` (`apple/Generated/<target>-Info.plist`, git-ignored, merged with the generated keys; version keys point at the build settings).
  - Decisions / deviations:
    - **Android `INTERNET` permission** added to the main manifest (nothing had needed the network on a device before). **Plain HTTP:** only the debug manifest sets `usesCleartextTraffic` (for the test server); whether release builds allow `http://` servers (ServerChecker's fallback, e.g. a LAN server) is decided with the sign-in screen. iOS needed no ATS exception for `http://127.0.0.1`.
    - The not-Custom-Tabs fallback path (a default browser without Custom Tabs) isn't exercised on the emulator (its only browser is Chrome); the code path is a plain `ACTION_VIEW`.
    - Debug-only checks (`AppLoginCheckActivity`, `AppLoginCheck.swift` behind `#if DEBUG`) are scaffolding like `TokenStoreCheckActivity`; they store no token and log no secret.
- [x] Device code login (RFC 8628) in `shared/`:
  - Request the code with `POST /api/oauth/device` (`client_id`, `device_name`), using the URL from `server-info`'s `appLogin.deviceAuthorization`.
  - Poll `POST /api/oauth/token` every `interval` seconds, waiting one interval before the first poll as well:
    - `authorization_pending`: keep polling.
    - `slow_down`: add 5 s to the interval for the rest of this login.
    - `access_denied`: stop.
    - `expired_token`: offer to start again.
    - `invalid_grant`: stop, and show the error.
  - A device code gives only one token, so a successful poll is never repeated.
  - A view model with the user code, the link, and `verification_uri_complete` for a QR code (drawn natively, no QR library: ask the server to send the QR's modules if needed).
  - It is offered as "Sign in with a code" on every platform.
  - **Headsets and TVs (Android) lead with it:**
    - Detect devices where typing a password is awkward:
      - Meta Quest: `Build.MANUFACTURER` is `Oculus`, plus Meta's VR system features.
      - Other standalone headsets: Pico, HTC Vive Focus by manufacturer and model; Android XR by `android.software.xr.*` features.
      - TVs: `FEATURE_LEANBACK`.
    - Check the exact values against each vendor's current documentation when implementing, and keep them in one table in the Android app, with tests.
    - On those devices the sign-in screen leads with **Sign in with a code**:
      - The user code is shown large, with the link and a QR code of `verification_uri_complete`.
      - The user approves on their phone or computer, where they're already signed in.
      - "Sign in with the browser on this device" stays available as a smaller option.
    - Everywhere else the browser login leads and the code is the smaller option.
    - The device name sent with the code request says what the device is (e.g. "Meta Quest 3"), so it is recognisable in Settings → Sessions.
  - Commit 84f9abf. Tests: `./gradlew :shared:jvmTest :shared:testAndroidHostTest :shared:iosSimulatorArm64Test :shared:macosArm64Test` (new `DeviceLoginTest` 11, `DeviceLoginViewModelTest` 9, `QrCodeTest` 6; `AppLoginTest` 20 still passing after the refactor), `./gradlew :shared:desktopIntegrationTest --tests '*DeviceLoginLiveTest' --tests '*AppLoginLiveTest'` (new: code request, Allow from a cookie session of fixture user A via `/api/oauth/device/lookup` + `approve` with the code typed in lower case without the dash, the token works on `/api/me` and the session's label is the device name; Deny → `access_denied`), `:ui-compose:desktopTest` (new `DeviceCodeLoginTest` 6: texts, every QR module's colour, the expired / denied states, the sign-in options' order), `:androidApp:testDebugUnitTest` (new `DeviceProfileTest` 6), `:androidApp:assembleDebug :androidApp:lintDebug :desktopApp:jar checkUiStrings`, `xcodegen generate` + `xcodebuild test` on `TogetherTunes-iOS` (iPhone 17) and `TogetherTunes-macOS` (new `DeviceCodeLoginTests` 4).
  - **End to end:** Android emulator (`Medium_Phone_API_37.0`, debug `DeviceLoginCheckActivity --es baseUrl … --ez leadWithCode true`): the headset order of the buttons (screenshot `/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/android-signin-headset.png`), the code screen (`/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/android-device-code.png`), Allow by curl as alice → logcat `OK user=alice`. iOS simulator (debug launch arguments `-deviceLoginCheck <baseUrl> -deviceLoginCode`): the code screen (`/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/ios-device-code.png`), Allow → `DeviceLoginCheck: OK user=alice`. The QR codes in both screenshots and in the Compose desktop render (`/private/tmp/claude-501/-Users-siggi-Desktop-java-TogetherTunes-TTApp/19ff5943-9f04-4a0b-b813-50aea4bfddfe/scratchpad/device-code-login.png`) decode with ZXing to the `verification_uri_complete`. Emulator, simulator and test servers stopped.
  - What's there:
    - `shared` `auth`: `DeviceLogin(engine?)`: `requestCode(baseUrl, appLogin, deviceName, timeSource)` → `DeviceCode` (`userCode`, `verificationUri`, `verificationUriComplete` (falls back to the plain link), `expiresIn`, `interval` (+5 s per `slow_down`, for the rest of the login), `remaining`, `isFinished`; the device code is internal and never in `toString`); `poll(code)` → `DevicePoll.Pending | SlowDown | Token`; `awaitToken(code, onProgress)`: waits one interval before every poll, `access_denied` → `AppLoginDeniedException`, `expired_token` (or the lifetime running out locally, without polling past it) → new `AppLoginExpiredException`, `invalid_grant` and other OAuth errors → `AppLoginTokenException` with the server's description. After a token or a final answer the code is finished and further polls throw `AppLoginAlreadyUsedException` without sending. Endpoints only under the base URL (else the standard paths), as `AppLogin`. The token endpoint helpers (`oauthHttpClient`, `postOAuthForm`, `oauthError`, `parseTokenResponse`) are now shared with `AppLogin`.
    - `shared` `viewmodel`: `DeviceLoginViewModel` (`state: StateFlow<DeviceLoginState>`: `Idle`, `RequestingCode`, `ShowingCode(userCode, link, linkText, qrLink, qr, connectionProblem)`, `SignedIn(result)`, `Failed(code, message, startAgainLabel)`; `start` / `cancel` / `close`; a Swift constructor with its own main scope). Expired offers "Get a new code", a failed code request "Try again", Deny and `invalid_grant` only Cancel. `SignInChoices(leadWithCode)` / `SignInMethod`: the primary and smaller option and their labels ("Sign in" + "Sign in with a code", or "Sign in with a code" + "Sign in with the browser on this device").
    - `shared` `qr`: `QrCode.encode(text, ecc = M, minVersion, mask?)`: our own encoder (byte mode / UTF-8, versions 1–40, L/M/Q/H, ZXing's mask penalty), so no QR library and no server change was needed. `QrCodeTest` compares every version × level, with a forced and the automatic mask, against vectors made with ZXing 3.5.3 (the server's QR library), and one full link matrix.
    - Compose (`ui-compose/…/ui/login/DeviceCodeLogin.kt`): `SignInOptions`, `DeviceCodeLogin`, `QrCodeImage` (Canvas, whole-pixel modules, white with the quiet zone also in dark mode). SwiftUI (`apple/App/Login/DeviceCodeLoginView.swift`): `SignInOptionsView`, `DeviceCodeLoginModel` (ObservableObject over the shared state flow), `DeviceCodeLoginView`, `QrCodeView` (Canvas, iOS 15). The real sign-in screen (add server + sign in, A3's debug screen and A4) uses these; the debug checks are scaffolding like `AppLoginCheckActivity`.
    - Android (`androidApp/…/device/DeviceProfile.kt`): `DeviceProfile.detect(DeviceTraits(manufacturer, model, features))` with one rule table `RULES`, in order: `meta-quest` (manufacturer `Oculus`, or `Meta`; name "Meta Quest 3" from `Build.MODEL` "Quest 3"), `pico` (manufacturer `Pico`; "PICO <model>"), `htc-vive` (manufacturer `HTC` and a model containing `VIVE`), `android-xr` (any `android.software.xr.*` feature, e.g. `android.software.xr.api.spatial` / `openxr`), `vr-headtracking` (`android.hardware.vr.headtracking`, the feature Meta's manifest docs require of Quest apps), `tv` (`FEATURE_LEANBACK` or `android.software.leanback_only`; "… TV"); anything else is `OTHER` ("Manufacturer Model"). `signInChoices` leads with the code for headsets and TVs; `name` is the `device_name`.
  - **Vendor values:** Meta documents `android.hardware.vr.headtracking` and the product names; PICO's SDK FAQ identifies PICO devices by `Build.MANUFACTURER`; Android XR's `android.software.xr.api.*` features are in the androidx.xr reference; `FEATURE_LEANBACK` is the platform constant. No vendor publishes exact `Build.MODEL` strings for Quest, PICO or VIVE, so those rules match on the manufacturer (and "VIVE" for HTC) and the names fall back sensibly. **Worth checking on a real headset** when one is at hand (logcat of `DeviceLoginCheckActivity` prints `device kind=… rule=… name=…`); the plan's headset sideloading (A11) is the natural point.
- [x] Session lifecycle in `shared/`:
  - Load `GET /api/me` after login.
  - Track the expiry from `expires_in` / `tokenIdleSeconds`, sliding on every successful request.
  - A `401` puts the account in a signed-out state (the "Sign in again" flow).
  - Sign-out calls `POST /api/auth/logout` and then deletes the token.
  - An integration test against the test server.
  - Commit fd4c41b. Tests: `./gradlew :shared:desktopTest :shared:testAndroidHostTest :shared:iosSimulatorArm64Test :shared:macosArm64Test` (new `SessionManagerTest` 14, MockEngine, on every target; `ApiClientTest` 27 and `ServerListTest` / `ServerListTokensTest` still passing), `./gradlew :shared:desktopIntegrationTest --tests '*SessionLiveTest'` (new, 1: app login as fixture user A, `GET /api/me`, our expiry next to the server's `expiresAt` in `/api/me/sessions`, revoke from a cookie session → `401` → signed out, sign in again, sign out → the old token gets `401`; test server stopped afterwards), `:androidApp:assembleDebug :desktopApp:jar checkUiStrings`, `xcodegen generate` + `xcodebuild build` of `TogetherTunes-iOS` (iPhone 17 simulator) and `TogetherTunes-macOS`.
  - What's there: package `io.siggi.togethertunes.shared.session`.
    - `SessionManager(serverList, tokens, clock, engine?)` (Swift constructor without clock/engine), one `AccountSession` per account: `signedIn(serverId, AppLoginResult)` stores the token, puts the account in the server list as the active one (details from the token's `user`, `tokenExpiresAt`, `signedOut = null`), then loads `GET /api/me` (a network error keeps the token response's `user`; a `401` is thrown, signed out). `session(serverId, userId)` opens a stored account without contacting the server: signed out at once when it is marked, has no token (`NO_TOKEN`), or its token certainly expired (`EXPIRED`; the token is deleted and the account marked). `activeSession()`.
    - `AccountSession`: `api` (an `ApiClient` whose token source returns nothing while signed out), `state: StateFlow<SessionState>` (`SignedIn(me?, expiresAt?)` / `SignedOut(reason)`, `SignedOutReason` `SIGNED_OUT`, `REJECTED`, `EXPIRED`, `NO_TOKEN`), `refreshMe()` (also refreshes the account's username, display name and avatar in the list), `signOut()` → `SignOutResult(revokedOnServer)`, `expiresWithin(seconds)` (for the offline warning).
    - `ApiClient` got an optional `ApiAnswerObserver` (`onAnswer(status, sentToken)`, every answer, not network failures, also the import stream's). `SavedAccount` got `tokenExpiresAt` and `signedOut` (the reason's name); `ServerList.updateAccount(serverId, userId, transform)`.
  - Decisions:
    - **Sliding:** every server answer to a request that carried the token, except `401`, slides the expiry (the server's `ActorResolver` touches the session whenever the token resolves, also for a `403`/`404`); network failures and requests without the token don't. The idle lifetime is the login's `expires_in`, else `server-info`'s `tokenIdleSeconds`, else 30 days. The estimate is `last use + lifetime − 60 s` (the server writes a token's last use at most once a minute, so ours is never later than the server's); a token counts as **certainly expired** only from `expiresAt + 60 s`, and then it isn't sent any more (signed out locally, `EXPIRED`). The expiry is saved in the server list when it moved by a minute or more (not on every request).
    - **`401`** (any code, with the token sent; the server answers `401 invalid_token` for every revoked or expired bearer) deletes the token and marks the account `signedOut = REJECTED`, but keeps it in the list for "Sign in again"; a sign-in of the same user clears the mark and the same `AccountSession` is signed in again. A `401` for a token that is no longer the stored one (a new sign-in stored another meanwhile) changes nothing.
    - **Sign-out** removes the account from the list (deleting the token through `ServerList.removeAccount`) even when `POST /api/auth/logout` fails (`revokedOnServer = false`, so the UI can point to Settings → Sessions); a `401` on logout counts as revoked. An account already signed out is removed without a request. Deleting the account's media and offline data hooks in here with A10.
    - No user-visible text in this step; the "Sign in again" wording comes with the sign-in screen (A3/A4/A8).
- [x] Gate A1.
  - No code change (commit on `plan` only). Steps: all A1 steps `[x]`.
  - Full check, all passing: `./gradlew check`; `./gradlew :shared:desktopIntegrationTest --rerun` (7 classes, 11 tests: `ApiClientLiveTest`, `ApiModelsLiveTest`, `AppLoginLiveTest`, `DeviceLoginLiveTest`, `ServerCheckerLiveTest`, `SessionLiveTest`, `TestServerTest`; test server stopped afterwards); `xcodegen generate`, then `xcodebuild test` on `TogetherTunes-iOS` (iPhone 17 simulator, 11 tests) and `TogetherTunes-macOS` (11 tests). Simulator shut down afterwards.

## A2 — Shared core: room client and sync engine

Every step here ports a DOM-free web module (`../web/src/*.ts`) so the app behaves exactly like the web. The web's `node:test` cases are in `../src/test/resources/web-tests/`, and the compiled modules in `../target/classes/web/js/` after a server build. Instead of porting each test by hand, the tests replay **traces recorded from the web modules** (first step below); hand-written Kotlin tests cover what the traces don't.

- [x] Web trace recorder (`tools/webtraces/`):
  - A Node script, run with the server's downloaded Node (`../web/node/node`), that imports the compiled web modules from `../target/classes/web/js/` (building the server with `mvn package -DskipTests` in `../` first if they're missing or older than `../web/src/`).
  - It drives each module (`clocksync`, `roomclient`'s state handling, `listensync` with a scripted fake media element, `remote`, `soundwindow`, and later `interactions`, `listsort`, `searchdrop`, …) through scripted scenarios, and writes their inputs and outputs as JSON traces into `shared/src/commonTest/resources/webtraces/`.
  - A Kotlin test helper replays a trace against the ported code and reports the first difference.
  - A Gradle task `:shared:recordWebTraces` reruns the recorder; the committed traces record which server commit (`git -C .. rev-parse --short=7 HEAD`) they came from.
  - Never edits anything in `../`.
  - Commit a2f1607. Tests: `:shared:desktopTest`, `:shared:testAndroidHostTest`, `:shared:iosSimulatorArm64Test` and `:shared:macosArm64Test`, each `--tests 'io.siggi.togethertunes.shared.webtraces.*'` (`WebTraceTest`, 13 tests); `checkUiStrings`; `./gradlew :shared:recordWebTraces` run twice with byte-identical traces (server commit 8dfa0e8).
  - Layout: `tools/webtraces/record.mjs` (main; `[module …]` records only those), `record.sh` (what the Gradle task runs: picks JDK 21 and builds the server once when `../web/node/node` doesn't exist yet), `lib/trace.mjs` (virtual clock, seeded PRNG, trace builder, JSON writer), `lib/globals.mjs` (fake `performance`, `Date.now`, `window`, `document`, `location`, `WebSocket`, all on the scenario's virtual clock), `modules/<module>.mjs` (one recorder per web module; add new ones to `MODULES` in `record.mjs`).
  - Trace format: `{module, source, serverCommit, serverDirty, recordedWith, description, scenarios: [{name, setup, steps: [{op, in, out}]}]}`, one step per line. `description` says exactly how the module was driven (constructor, fakes, op semantics) so a replay can do the same to the port. `undefined` members are left out (missing = null), NaN/±Infinity are the strings "NaN"/"Infinity"/"-Infinity". `index.json` lists the traces and the server commit; `serverDirty` is true when `../web/src` had uncommitted changes.
  - Traces recorded: `clocksync` (sample; rounds on a simulated network whose replies are recorded as explicit `reply` steps, so the replay needs no network model: outliers, drops and 2 s timeouts, a late reply, a clock step, EMA drift, a slower network for good, not connected, syncNow/stop, rounds slower than the interval, custom options), `roomclient` (positionAt, soundWindowId; RoomConnection on a fake WebSocket: join and windowId, full state and timeline/presence/queue deltas, version gap → `sync`, stale versions, output.status, ingest, time, request.new, unknown and malformed messages, requests with rid/ack/error/progress and lost connections, reconnect delays 0.5/1/2/5/10/10 s and rejoin, join refused 404/403/other, kicked room_closed/session_ended, sound claim/release races, `reconnect()`), `listensync` (all constants and pure functions; DriftController, SeekLanding, SeekLead, SeekGuard and SwitchGate scenarios incl. seeded random walks in both modes), `listenplayer` (listen.ts's ListenPlayer without Web Audio and scripted fake media elements with load/seek latency, WebKit-like freeze and clock skew: start, joining mid-song with lead learning, rate nudges both ways, seek mode, someone seeks, pause/resume, preload and the next entry, the audio-only crossfade both ways, a delayed start, sound held elsewhere, an original given up for audio.m4a, volume/mute, idle), `remote` (constants, every pure function, DelayedTimeline incl. pruning) and `soundwindow` (every function, exhaustively).
  - Kotlin helper (`shared/src/commonTest/kotlin/…/webtraces/`): `WebTrace.load(name)` / `index()`, `trace.replay(scenarios, steps, options) { scenario -> StepRunner }` (and `replaySuspending` for suspending ports) runs each accepted scenario with a fresh runner, compares every accepted step and throws an `AssertionError` naming trace, scenario, step, input and the path of the first difference (`at out.debug.rate: expected 1, got 0.97`); returns the number of steps compared. `CompareOptions`: tolerances (abs 1e-6, rel 1e-9 by default), `ignore` paths (`elements.hidden`), `allowExtraKeys`. Input helpers `num`/`requireNum`/`str`/`bool`/`obj`. The traces are read from the source tree through `WEB_TRACES_DIR`, an absolute path generated by `:shared:generateWebTraceLocation` (works on the JVM, the Android host tests and the Apple simulator/macOS tests alike; no resource copying per target).
  - Decisions: the listenplayer trace records what the web player does to its elements tick by tick (ops, element states, a subset of `debug()`, floats rounded to 0.001); the app's player and two-player crossfade differ from the web's decks, so the sync engine steps choose which of these outputs they compare (e.g. drift, rate and seeks per tick). Guest identity (`identity_required` → `POST /api/me/guest`) isn't traced, since the app is signed in only. `WebTraceTest` checks every trace loads and replays two one-line references (`sample`, `positionAt`) end to end; the ports replace them in the following steps.

- [x] Monotonic clock and clock sync (`clocksync.ts`):
  - A per-platform monotonic clock (`expect`/`actual`).
  - 8 exchanges per round, keeping the lowest RTT, with a 2 s timeout.
  - A round every 30 s, on every connect, and when the app comes to the foreground.
  - Outlier rejection against the last 10 rounds, an EMA with α 0.3, and a step on jumps over 1 s.
  - Port the tests.
  - Commit e13f31b. Tests: `:shared:desktopTest`, `:shared:testAndroidHostTest`, `:shared:iosSimulatorArm64Test` and `:shared:macosArm64Test`, each `--tests` `…shared.sync.*`, `…shared.time.*` and `…shared.webtraces.*` (`ClockSyncTest` 12, `ClockSyncTraceTest` 2, `MonotonicClockTest` 4, `WebTraceTest`); `:androidApp:assembleDebug :desktopApp:jar checkUiStrings`; `xcodebuild build` for `TogetherTunes-iOS` (simulator) and `TogetherTunes-macOS`.
  - What it is: `shared/…/time/`: `monotonicNanos()` (expect/actual: Android `SystemClock.elapsedRealtimeNanos()`, falling back to `System.nanoTime()` in the host tests' stubbed android.jar; Darwin `clock_gettime_nsec_np(CLOCK_MONOTONIC)`; JVM `System.nanoTime()`), `MonotonicClock.nowMs()` (the web's `clientNow()`: epoch ms from the wall clock read once, then only monotonic), `wallClockMs()`, and `Scheduler`/`Cancellable` (the web's `setTimeout`/`clearTimeout`) with `CoroutineScheduler(scope)`. `shared/…/sync/ClockSync.kt`: `clockSample`, `ClockSyncOptions` (the web's defaults), `ClockSync(send, scheduler, options, now, wallClock)` with `start`/`stop`/`syncNow`/`reply`/`serverNow`/`state()`, `offsetMs`/`rttMs` (volatile), `estimate: StateFlow<ClockEstimate?>` and `onUpdate`; `syncOnForeground(flow)` calls `syncNow()` on each background → foreground change.
  - Tests: `ClockSyncTraceTest` replays every scenario of the `clocksync` trace (all steps compared exactly); `ClockSyncTest` is the web's `clocksync.test.mjs` ported, plus the foreground trigger; `commonTest/…/time/VirtualClock` (the recorder's virtual clock as a `Scheduler`) is there for the later ports. `WebTraceTest`'s one-line `sample` reference is gone (the port replaces it).
  - Decisions: like the web, `ClockSync` isn't thread-safe: it and its scheduler's actions run on one serial dispatcher (the room connection's); the estimate can be read from anywhere. Who calls `start()` (each connect), `stop()` and `syncOnForeground` with the platform's foreground signal is wired by the room connection and the listen controller (A3), which own the socket and the app lifecycle.
- [x] Room connection (`roomclient.ts`):
  - `wss://…/ws`, `{type:"auth"}` first, then `join {room, mode, windowId}`.
  - `identity`, full `state` and the versioned deltas (`timeline`, `presence`, `queue`); `sync` on a version gap.
  - Requests with `rid` and their `ack` / `error`.
  - The outbox cap, reconnect delays 0.5 / 1 / 2 / 5 / 10 s with rejoin, and `kicked` handling (`room_closed` → join again, `session_ended` → signed out).
  - Unknown messages are ignored.
  - Port the tests, plus an integration test against the test server: join the fixture room, see its state, add an entry.
  - Commit 963cb33. Tests: `:shared:desktopTest` (`…shared.room.*`, `…session.*`, `…webtraces.*`, `…api.*`), `:shared:testAndroidHostTest`, `:shared:iosSimulatorArm64Test` and `:shared:macosArm64Test` (`…shared.room.*`: `RoomConnectionTraceTest` 1, `RoomConnectionTest` 14); `:shared:desktopIntegrationTest --tests '…shared.room.*'` (`RoomClientLiveTest` 3); `:androidApp:assembleDebug :desktopApp:jar checkUiStrings`; `xcodebuild build` for `TogetherTunes-iOS` (simulator) and `TogetherTunes-macOS`.
  - What it is (`shared/…/room/`): `RoomConnection` (the web's class, single-threaded like `ClockSync`: `connect`/`reconnect`/`stop`, `send`, `sendTime`, `request(msg, progress) { Result }`, `claimSound`, `state`/`ingest`/`actor`/`joined`, `RoomEvents` callbacks) on a `RoomSocket`/`RoomSocketFactory` abstraction and a `Scheduler`; `applyOutputStatus` + `OUTPUT_KINDS` (from `outputs.ts`); `roomSocketUrl(baseUrl)` (`https` → `wss://…/ws`); `KtorRoomSocketFactory` (Ktor WebSockets, the token read just before each socket connects, a 20 s client ping, a `RoomSocketOutbox` of 1024 frames like the server's: a socket that overflows it is closed and reopened); `RoomClient` (what the apps use: the connection on its own serial dispatcher, `StateFlow`s `state`/`connected`/`actor`/`ingest`/`sound`/`kicked`, `requests` flow, suspending `request(msg)` returning the `ack` or throwing the `ApiException` of the `error`, and its `ClockSync` started on every join and stopped on loss; `syncClockNow()` for the foreground trigger). `AccountSession.roomClient(room, mode, windowId)` wires the token and signs the account out (`REJECTED`) when the socket's session ends.
  - Auth: on open the socket sends `{type:"auth", token, rid}` and joins after its `ack`. `401` (or no token) → `kicked` `session_ended` (final, stopped, no reconnect) → signed out; any other auth error closes the socket and retries like a failed join. A `kicked` `room_closed` rejoins on the same (already authenticated) socket.
  - Tests: `RoomConnectionTraceTest` replays every connection scenario of the `roomclient` trace (all steps compared; the app's models add default fields, so extra keys are allowed; the web's `state.type` and the recorder's made-up ingest fields `stage`/`percent` are ignored). `RoomConnectionTest`: auth before join (and again after a reconnect), refused/missing token, other auth errors retried, a socket that can't be opened, stop with requests waiting, errors as `ApiException` subclasses and number-only `rid`s, an unreadable delta → `sync`, kicks, URLs, the outbox cap, and `outputs.test.mjs`'s `applyOutputStatus` cases. `RoomClientLiveTest`: user B joins `testroom` with a token, sees its state, identity and sound, adds an entry (ack + state), gets a server error as `ApiException`, clock sync converges, `reconnect()` rejoins; a bad token → `session_ended` + `onSessionEnded`; an unknown room → `room_not_found`.
  - Decisions / deviations from the web: no guest identity (`identity_required` → `POST /api/me/guest`): the app is signed in only, so it's an ordinary error. `stop()` fails the requests still waiting (`network_error`; the web leaves its promises pending, but the app's suspending requests must end). A delta that can't be decoded asks for `sync`; a `state`, `identity` or `request.new` that can't be decoded is ignored like an unknown message. `IngestStatus.state` now defaults to `""` so an ingest entry missing it still parses. `positionAt` stays for the room state store step (`WebTraceTest` keeps its one-line reference); `soundWindowId` (the window id) for the sound step.
- [x] Timeline and room state store: `positionAt` and `msUntilStart` (anchors up to 4 s in the future, gaps and transition cards), the current entry, the queue sections (manual/autoplay), suggestions, history, skip votes, presence, outputs and `you.*` rights. All of it is exposed as a `StateFlow` for the view models. Port the tests.
  - Commit 3031907. Tests: `:shared:desktopTest`, `:shared:testAndroidHostTest`, `:shared:iosSimulatorArm64Test` and `:shared:macosArm64Test`, each `--tests` `…shared.room.*` and `…shared.webtraces.*` (new `RoomStoreTest` 9, `TimelineTraceTest` 3; `RoomConnectionTest`, `RoomConnectionTraceTest`, `WebTraceTest` still passing); `:shared:desktopIntegrationTest --tests '…shared.room.*'` (`RoomClientLiveTest` 3, now also checking the store; test server stopped afterwards); `:androidApp:assembleDebug :desktopApp:jar checkUiStrings`; `xcodegen generate` + `xcodebuild build` for `TogetherTunes-iOS` (simulator) and `TogetherTunes-macOS`.
  - What it is (`shared/…/room/`): `Timelines.kt`: `positionAt(timeline, serverNowMs)` (roomclient.ts) and `msUntilStart(timeline, serverNowMs)` (listensync.ts), on a `Timeline` or its parts, in `Double` ms like the web. `RoomStore.kt`: `QueueSections` (`requests`, `fromPlaylist`, `all` in play order; `panels.ts queueSections`: anything not `autoplay` is a request), `RoomView` (the `RoomState` with the queue split; `you`, `settings`, `autoplayStopped`; `position(serverNowMs)`), `RoomPosition` (`entryId`, `state`, `positionMs` = `positionAt` exactly for the sync engine, `msUntilStart`, `durationMs`; `playing`, `idle`, `starting` = playing with the start still ahead (delayed start after a skip, or the gap / transition card), `shownMs` clamped to 0…duration for a progress bar like `room.ts`), and `RoomStore(serverNow)`: `view` plus one `StateFlow` per part (`room`, `you`, `timeline`, `current`, `queue`, `suggestions`, `history`, `skipVotes`, `presence`, `outputs`; each changes only when its part does), `update(state?)`, `position()`, `serverNowMs()`, and `positions(periodMs = 250)`: a flow for progress bars that emits on every state change, ticks while playing (one tick lands exactly on a delayed start), emits once for paused/idle. `RoomClient.store` is fed from the connection's `state` events (null on a kick) and uses `clock.serverNow()`.
  - Tests: `TimelineTraceTest` replays the `roomclient` trace's `positionAt` scenario (20 steps) and the `listensync` trace's `msUntilStart` scenario (28), also through the `Timeline` overloads; `WebTraceTest`'s one-line `positionAt` reference is gone (the port replaces it). `RoomStoreTest`: `panels.test.mjs`'s queue split, `listensync.test.mjs`'s delayed-start case, a skip anchored 4 s ahead, a gap expressed as a negative position, paused/unknown/idle, clamping to the duration, every part flow set and cleared, unchanged parts keep their value, and `positions()` ticks on virtual time.
  - Decisions: deltas were already applied by `RoomConnection` (A2 room connection step), so the store only derives views from the full state. `positionAt` stays exactly the web's (a paused timeline with a negative anchor returns it unclamped); clamping is `RoomPosition.shownMs`'s job. The requests-only delay (`remote.ts`) isn't in the store: callers pass `serverNow − delay` to `position()` (A2 requests-only step). The rules built on top (`panels.ts` `suggestionsPlace`, `voteSkip`, `entryButtons`, …) come with the frame view model (A4); no user-visible text in this step.
- [x] Player interface in `shared/`: load a URL or local file (with headers), prepare and preroll, a precise seek with a completion callback, play and pause, rate with pitch kept, gain (for crossfades and `originalGainDb`), mute, position, buffered ranges, ready/ended/error events, output latency, and a second instance for preloading. Add a fake player with a controllable clock for tests.
  - Commit 054f2d5. Tests: `:shared:desktopTest` and `:shared:macosArm64Test` `--tests '…shared.player.*'` (`FakePlayerTest` 23, `MediaSourceTest` 4); `:shared:testAndroidHostTest` and `:shared:iosSimulatorArm64Test` (the whole shared suite on both, all passing); `:androidApp:assembleDebug :desktopApp:jar checkUiStrings`; `xcodegen generate` + `xcodebuild build` for `TogetherTunes-iOS` (simulator) and `TogetherTunes-macOS`.
  - What it is (`shared/…/player/`): `PlatformPlayer` (the web's media element for the sync engine): `load(source, startMs)` (also how a signed URL is swapped at the same position), `unload()` (stops downloads), `preroll { ok }`, `seek(ms) { landed }` (exact, a newer seek / load / unload completes the older with `false`), `play`/`pause`/`paused`, `rate` (pitch always kept), `gain` (linear, clamped to `maxGain`: 1 where the platform can't amplify) and `muted`, and the polled state `positionMs`, `durationMs` (NaN until known), `readyState` (`NONE` < `METADATA` < `READY`, the web's `HAVE_FUTURE_DATA`), `seeking`, `ended`, `error` (`PlayerError` kind + `httpStatus`, for the 403 → new signed URLs rule), `buffered` (`TimeRange`s), `outputLatencyMs` (heard = position − latency). Events via `listener`: `ReadyStateChanged`, `PausedChanged` (also system interruptions), `Ended`, `Error`, `OutputLatencyChanged`. `PlatformPlayerFactory.create()` gives independent instances (playing + preloading / crossfade). `MediaSource.Url(url, headers, hasVideo)` / `MediaSource.File(path, hasVideo)`, whose `toString()` redacts `sig`/`token` values (`redactMediaUrl`) and shows only header names. `isBuffered(ranges, ms)` like `listen.ts` (0.5 s ahead).
  - Contract: one thread per player (main on Apple/Android; the desktop implementation hands calls to libmpv itself), calls never block, events and callbacks come later on that thread, never from inside the call; `load` keeps rate, gain and mute and leaves the player paused.
  - Fake (`commonTest/…/player/FakePlayer.kt`): `FakePlayer` / `FakePlayerFactory(VirtualClock, model, library)` (players named `player1`, `player2`, … like the recorder's elements, a shared `opLog`). The position is computed from the clock when read, so it's exact at any virtual time. `FakePlayerModel`: the trace recorder's element model with the same defaults (`loadMs` 100, `seekMs` 40 (∞ = stuck seek), `freezeMs`, `skewPpm`) so the sync engine step can replay the `listenplayer` trace on it, plus the spike's native quirks: `startLatencyMs` (an un-prerolled play starts late), `rateChangeLossMs` (AVPlayer's ~30 ms per rate change), `positionNoise` (the emulator's ExoPlayer sawtooth; reported position only), `outputLatencyMs`, `maxGain`. `FakeMediaLibrary`: durations and scripted load failures by URL/path. Test controls: `setBuffering`, `fail(error)`, `outputLatencyMs =`, `bufferedRanges`, `model =`; reads `truePositionMs`, `heardPositionMs`, `ops`.
  - Decisions: no scheduled start (`setRate(_:time:atHostTime:)`) in the interface yet: the web-constant sync engine only needs seek + play with a learnt lead; the Apple player step adds it if exact starts need the engine's help. Gain ramps for the crossfade are stepped from shared code (the source-choice step), not by each platform. `dbToGain` stays with the `listensync` port (next step). No user-visible text.
- [ ] Sync engine (`listensync.ts`, `listen.ts`), in rate mode, using the web's constants:
  - Corrections: a hard seek over 750 ms; rate nudges of 3 % and 5 % (over 300 ms) above 40 ms of drift, back to rate 1 within 10 ms; a 250 ms tick.
  - Seeks: `SeekLead` learning, no corrections while a seek settles, `END_GUARD_MS`, reload after a 5 s stuck seek.
  - Paused timelines; preloading the next entry 10 s before the end.
  - Output-latency compensation (the native players report it).
  - Seek mode stays available behind a flag.
  - Port the tests and run them against the fake player.
- [ ] Source choice and audio-only switching (`chooseSource`; `rooms.md#audio-only-switching`):
  - Choose `mezz.mp4`, `audio.m4a`, `audio-only.m4a` or the original with `originalGainDb` (falling back to `audio.m4a` on errors or repeated hard seeks).
  - The two-player crossfade (the incoming player must hold 40 ms for 3 ticks, or play for 3 s; then a 150 ms fade, and the outgoing player is emptied).
  - Audio-only rooms hide the toggle.
  - Tests.
- [ ] Requests-only mode and one player with sound per person (both decide whether media is loaded at all):
  - Requests-only mode (`remote.ts`): no media loaded, only covers; the progress bar delayed by the active output's `estimatedDelayMs` (RTMP > ts > HLS > MP3, with the defaults), with the ±0.5 s nudge (0–120 s); forced by `room.settings.requestsOnly`. Port the tests.
  - One player with sound per person (`soundwindow.ts`): a `windowId` per app instance and window; the states `here`, `elsewhere` and `unknown` (no media requests until known); `sound.claim` re-sent after a reconnect; "Move player here". Port the tests.
- [ ] Local alone mode and room switching (Siggi, 2026-11-29: **alone mode doesn't use the server**; design in CLAUDE.md "Alone mode"):
  - A local player state on the device (current song, position, playing or paused, the queue's manually added and From Playlist sections, the local play history), saved locally so it survives restarts. It drives the same player bar, queue, Recents and Now Playing as a room.
  - **Local autoplay:** the user picks playlists for alone autoplay on the device (the sidebar's dots while alone). It follows the server's autoplay rules: always shuffled, the upcoming count, and recently played songs weighted 0 and ramping up to full over X % of the available songs. Port them from the server's autoplay code (`../src/main/java/…/rooms/`), with traces or tests from it.
  - Double-tap plays now or queues by `doubleClickAlone`; Add to Queue; Add All In Order / Shuffled; previous, next, seek, pause.
  - Media come from local copies, otherwise streamed (signed URLs or bearer). The player follows the local timeline; the room sync engine isn't involved.
  - Alone plays are reported to the server for history and play counts: `POST /api/me/plays` with `source: "app"` (`"offline"` for plays made offline). Each play has its own UUIDv7 `id`, so a batch can be resent safely. Plays are sent in batches of at most 500, and a `200` clears what was sent. **Room plays are never reported**: the server records them itself for everyone present.
  - **Joining a room** sets the local alone state aside (saved) and joins with the socket's `join {room, mode, windowId}` only. **Never call `/api/me/play-session*`**: that would pause and save the user's server alone room and move their web tabs. The `windowId` is stable per install, so "one window with sound per person" includes the app (server answer, 2026-11-29; `../plan/docs/apps.md` "Rooms in the app").
  - **Leaving** is a socket `leave` or closing the socket; there's no other server state to clean up.
  - **Leaving a room** asks, as on the web, but locally: **fork** (the room's current song, position and queue become the local alone state) or **restore** (the saved local alone state).
  - **New Room** moves the local current song and queue into the new room through the normal `queue.add`, `next` and `seek` messages (instead of `moveAloneSession`).
  - Tests with the fake player and a fake clock, plus an integration test (join, leave with fork and with restore, New Room).
- [ ] Gate A2.

## A3 — Players and first synced playback

- [ ] Shared listen controller: ties together the room connection, the clock sync, the sync engine, source choice and the platform player. It exposes a debug state (offset, RTT, drift, rate, seek lead, source) for a debug overlay. Tests with the fake player.
- [ ] Apple player (`AVPlayer`, iOS and macOS):
  - Exact starts with `setRate(_:time:atHostTime:)` and `preroll(atRate:)`; zero-tolerance seeks.
  - `audioTimePitchAlgorithm` set to keep pitch, and `AVAudioSession.outputLatency` compensation (iOS).
  - The `.playback` audio session category, with background audio enabled.
  - Two `AVPlayer`s for the crossfade, video through `AVPlayerLayer` in a SwiftUI view.
  - Media URLs without headers: signed media URLs (`POST /api/items/{id}/media-urls`, `{ttlSeconds}` 60–86400, default 6 h).
    - Prefix the relative `files` URLs with the base URL.
    - Fetch them once per item play, and refresh before `expiresAt` by swapping the player item's URL at the same position.
    - On a `403`, fetch new URLs once; if that fails too, handle it like a `401`.
    - `409 item_not_ready` means the item isn't playable.
    - Never log the `sig` parameter.
    - The shared part (fetch, cache per item version, refresh timing) lives in `shared/` with tests.
    - Offline downloads keep the bearer header.
- [ ] Android player (Media3 ExoPlayer):
  - Exact seeks (`SeekParameters.EXACT`) and `PlaybackParameters` speed with pitch kept.
  - The audio output latency from `AudioTrack` / ExoPlayer's audio timestamp.
  - An `OkHttpDataSource` with the bearer header.
  - Two players for the crossfade, video in a `PlayerSurface` / `SurfaceView` inside Compose.
  - A `MediaSessionService` for background playback.
- [ ] Desktop player (libmpv):
  - `hr-seek=yes`, `speed` with pitch correction, `audio-delay` / latency through `audio-device` properties.
  - `http-header-fields` for the bearer header, and a crossfade through two mpv instances' `volume`.
  - Video rendered into Compose (from the A0 proof).
  - Runs on macOS for development; Windows and Linux are checked in A11.
- [ ] A minimal debug screen on each platform (Compose for Android and desktop, SwiftUI for iOS and macOS): add a server, sign in, pick a room from `GET /api/rooms`, listen with the debug overlay, and use play/pause/next where allowed. It's temporary scaffolding: A4 replaces it (keep it reachable from a debug menu). Delete the A0 sync spike (`spike/`) in this step.
- [ ] *(manual)* Sync check: each app next to a Chrome web client in the same room. Steady drift should stay within about 40 ms by ear and by the debug overlay. Check skips, seeks, pause, the audio-only switch, Bluetooth headphones (iOS and Android), and the iPhone X / iPod touch 7 on iOS 15. Write the test instructions under this step.
- [ ] Gate A3.

## A4 — App frame (wide and narrow layouts)

- [ ] Compose, wide layout, with the shared navigation and frame state it uses (in `shared/`, UI-free, with tests, so the SwiftUI steps use the same):
  - Routes that mirror the web router's paths (`/songs`, `/movies`, `/shows`, `/videos`, `/uncategorized`, `/liked`, `/playlists/{id}`, `/search?q=`, `/rooms/`, `/rooms/{ref}`, `/rooms/{ref}/now-playing`, `/rooms/{ref}/manage`, `/items/{id}`, `/account/`), so links copied from the web open the matching screen. Include a back stack per narrow-layout tab and the web's `mobileBack` rules. Tests.
  - The frame view model (`frame.ts`, `panels.ts`):
    - Who is signed in, the sidebar's Library entries (with the Uncategorized count) and playlists, and the right panel's tabs (with "On your own" while in local alone mode).
    - Player bar state: title, artist, cover, the buttons the rights allow (without control: mute and heart), seek, volume (squared), mute and "Mute only until end of song", and the ⋯ menu items (Audio Only, Requests-only mode, Now Playing View, Fullscreen, Show QR code).
    - Tests.
  - The Compose wide layout (desktop, and Android tablets at 800 dp or more):
  - Header: logo, search field, account button with a menu.
  - Left sidebar with Library | Rooms tabs; the middle content scrolls on its own.
  - Right panel against the right edge with Queue | Recents | Room tabs, and the video pane fixed at its bottom.
  - The window-filling layout from `ui.md`.
  - **The player bar** at the bottom: the controls by rights; the seek bar with times; volume and mute (with the mute's context menu); the heart; the ⋯ menu as a native menu.
- [ ] Compose, narrow layout (Android phones, small desktop windows):
  - A top bar with back and a title that fades in once the screen's large title scrolls away.
  - Bottom navigation: Library, Now Playing, Room, Search, Account.
  - A mini player above the tabs, with the ⋯ menu as a bottom sheet.
  - Switching between wide and narrow moves the player surface without interrupting playback.
- [ ] SwiftUI, wide layout (macOS, iPad in landscape, large iPad windows):
  - A split view: sidebar (Library | Rooms), content, and the right panel (Queue | Recents | Room, as an inspector-style column) with the video pane at its bottom.
  - A toolbar with the search field and the account menu.
  - **The player bar** at the bottom: the controls by rights; the seek bar with times; volume and mute (with the mute's context menu); the heart; the ⋯ menu as a native `Menu`.
  - Use `NavigationSplitView` and `.inspector` where available, with an iOS 15 fallback.
  - On macOS: a native window, toolbar and sidebar, and menu-bar commands for playback (Space, ⌘→, …).
- [ ] SwiftUI, narrow layout (iPhone, narrow iPad windows):
  - A `TabView` with Library, Now Playing, Room, Search and Account, with a `NavigationStack` per tab (`NavigationView` on iOS 15).
  - Large titles collapsing into the bar, the native equivalent of the web's title fade.
  - A mini player above the tab bar (the system bottom accessory where available), with the ⋯ menu as a sheet or confirmation dialog.
  - Switching size classes keeps playback going.
- [ ] *(manual)* Layout review on real devices: an iPhone, an iPad (landscape and portrait, split view), a Mac, an Android phone and tablet, and a desktop window resized across 800 pt. Compare against the web UI at the same widths.
- [ ] Gate A4.

## A5 — Library

- [ ] Compose library lists, with the shared library view models:
  - The lists: All My Songs, Movies, Shows (overview and a show's seasons and episodes), Videos, Uncategorized Items, Liked Songs, a playlist, and another person's autoplay playlist with `?room=`.
  - Column sorting (`listsort.ts`; not for a show's episodes), paging, and the "Loading…" / empty text / failed + **Try again** states with the web's texts.
  - Tests.
  - Compose screens. Wide: tables with #, cover, title/artist, album, date added and time, with sortable headings. Narrow: number, cover, title, artist. The Shows views. Covers loaded through Coil from `cover.jpg`.
- [ ] Compose song interactions, with the shared interaction rules (`interactions.ts`, `songmenu.ts`):
  - Double-click / double-tap requests a song in the room, or alone plays or queues it by `doubleClickAlone`; a single click opens the item after 300 ms.
  - Multi-select with "Add to Queue" in list order, and "Add All: In Order / Shuffled".
  - The song menu's actions by context (Add to Queue / Play now, Open, Copy link, Remove from playlist / Liked Songs / library, …), and likes.
  - Tests.
  - Compose: context menus (right-click on desktop, long press and ⋯ on Android) and multi-select (Shift/Ctrl on desktop, a Select mode with checkboxes on touch).
- [ ] Compose playlist sidebar and playlist screen, with the shared playlist management: create, rename, delete, sidebar order (`PUT /api/playlists/order`), entries moved (`entries/move`), and autoplay selection per room (dot; double-click = only this one, Ctrl/Cmd-click toggles, long press toggles on touch; other people's autoplay playlists at the bottom of the Library tab). Tests.
  - Compose: the header (cover, name, song count, total time, **+ Add from link**, Add All), drag to reorder entries and playlists (desktop: pointer drag; Android: long-press drag), and the autoplay dots and gestures.
- [ ] SwiftUI library screens:
  - Wide: a `Table` on macOS and iPad (sortable columns). Narrow: `List` rows.
  - `contextMenu` and ⋯ menus, selection with `EditButton` / multi-select, swipe actions where they match a menu action, and the Shows views.
- [ ] SwiftUI playlist sidebar and playlist screen: the header, Add All, reordering (`onMove`, drag on macOS and iPad), the autoplay dots and gestures, and the rename/delete menus.
- [ ] Add from link, Compose, with its shared view model: the dialog with the generic hint "A link to a song or video." (never naming services; CLAUDE.md), the NDJSON progress, the classify dialog (media type, show, "leave uncategorized") for `needs_classification` and for new videos, adding to a playlist at a position, and the "already on the server" case.
- [ ] Add from link, SwiftUI: the same dialogs, on the shared view model.
- [ ] Item page, Compose, with its shared view model: cover, details with Edit details (open by default), media type and show, the Processing status (polling `GET /api/items/{id}/job`) with Retry, pin, purge and delete as allowed by `you.*`, and the playlists it's in. Trim, Find a music video, the details lookup and the custom cover link to the web UI for now (open question 2).
- [ ] Item page, SwiftUI: the same page, on the shared view model.
- [ ] Gate A5.

## A6 — Rooms

- [ ] Compose rooms list and switching, with the shared rooms view models: the room list (`GET /api/rooms?q`, the exact-slug match first, listener counts), New Room (moving the local alone state in, A2), join and leave with the local fork / restore choice, and "Leave" while in a room. Tests.
  - Compose: the sidebar's Rooms tab (wide) and the Room tab's Rooms sub-tab (narrow), with search, New Room and the fork / restore dialog.
- [ ] Compose right panel (wide) and This Room (narrow), with the shared queue, recents and people view models:
  - Queue: Now Playing, Requests with votes and ↑, From Playlist with ↑ and ×.
  - Suggestions: above the queue with Accept / Reject for editors, below it for everyone else.
  - Pin to top, vote to skip, Next episode, and not-ready entries (status line, **Failed** + Retry).
  - "Autoplay stopped…" with Resume autoplay, and queue moves by control mode.
  - Recents: room history in a room. While alone (Siggi, 2026-11-29): the server's history (`GET /api/me/history`: rooms, web, this and other devices, with "in <room>" for room plays) when online, and the device's own play history when offline.
  - The people list with avatars or letter avatars, and the moderation menu (`panels.ts personActions`: moderator, Timeout with `parseDurationInput`, Ban, Ban from server).
  - Read-only state for banned and timed-out users.
  - Tests.
  - Compose: the Queue, Recents and Room tabs, double-click a tab heading to open the room view, the moderation menus, and drag to reorder the queue where allowed.
- [ ] SwiftUI rooms list, right panel (wide) and Room tab (narrow, sub-tabs Rooms | This Room): the same as the two Compose steps, on their shared view models.
- [ ] Room view, Compose (`ui.md#room-view-desktop`):
  - The video area with the title line and vote to skip (the cover card for audio items).
  - Now Playing / Requests / From Playlist, the **Request Link** box (with the generic hint "A link to a song or video."), and the quick output buttons (Turn on / Copy link).
  - People with Manage Room, and Earlier.
  - One, two or three columns by width; the video stays in place on tall wide windows. Narrow: everything scrolls under the video.
- [ ] Room view, SwiftUI: the same as the Compose step, on iPhone, iPad and macOS.
- [ ] Now Playing, Compose:
  - Wide: the **Now Playing View**, filling the window, video letterboxed or the card for audio; the player bar auto-hides after 5 s; Exit Now Playing View; Fullscreen.
  - Narrow: the **Now Playing tab** as the full-screen player (artwork or video above; title, artist, heart and ⋯; the seek bar with times; previous / play-pause / next at the bottom; the ⋯ menu as a sheet).
  - **Show QR code** in the wide view: drawn natively from `GET /api/rooms/{id}/overlay/layout`, exactly where the stream shows it.
- [ ] Now Playing, SwiftUI: the same as the Compose step (Fullscreen through the window on macOS, the full-screen player in the iPhone's Now Playing tab).
- [ ] Manage Room, shared view models (with tests) and Compose:
  - **Settings**: control mode, visibility, link name, requests, autoplay, requests-only room, audio-only, guests and more, as the web groups them, with `adjusted` shown.
  - **Members**: roles, adding by username, hand over, remove.
  - **Bans**: list and Unban.
  - **Outputs**: URLs with Copy and Share, rotating the private token, the plain-HTTP warning, and an RTMP target.
  - Deleting the room.
- [ ] Manage Room, SwiftUI: the same screens, on the shared view models from the Compose step.
- [ ] *(manual)* Room party test: three or more devices (apps and web) in one room, covering requests, votes, vote mode, skips, moderation, a ban taking effect live, the requests-only room, and Move player here between two of the user's devices.
- [ ] Gate A6.

## A7 — Search, online search and uploads

- [ ] Compose search, with the shared search view models (`searchdrop.ts`, `ytsearch.ts`):
  - The search waits 1 s after typing stops (2 or more characters) and shows only the newest answer.
  - `GET /api/search?q&limit=8` for the dropdown; the full results with an **Online results** section (from `GET /api/youtube/search`).
  - **Search online** for users who may use it, and the online rows' actions (Add to Queue, Add to library…, **Open in browser**). The app's own strings name no services and show no logos (CLAUDE.md); the server's error messages (e.g. the hourly limit) are shown as they come.
  - The hourly limit message.
  - Tests.
  - Compose: wide, the header field with a results dropdown (↑/↓/Enter/Escape on desktop, double-click adds to the room) and the full results screen. Narrow, the Search tab.
- [ ] SwiftUI search: `.searchable` (the toolbar field on macOS and iPad with suggestions, the Search tab on iPhone) and the results screen with its Online results section. "Open in browser" opens the watch page in the system browser.
- [ ] Shared chunked uploader (`uploads.ts`, `contentid.ts`):
  - The `sha256c8m` content id pre-check (https servers only), 8 MiB chunks (the server's `chunkSize` wins), retries after 1 / 2 / 5 / 10 / 30 s, resume with `GET /api/uploads/{id}`, and the upload ids kept for 7 days in local storage.
  - `complete` with the type.
  - Room uploads (`roomId`, `addToLibrary:false`, then `queue.add {uploadId}`).
  - Tests and an integration test.
- [ ] Uploading on each platform:
  - File pickers: `fileImporter` / the document picker on Apple, the Storage Access Framework on Android, the native file dialog on desktop.
  - The type dialog for videos (one, or one type for several).
  - Progress in the UI, and the upload keeps going while the app is in the background where the platform allows it (iOS background `URLSession` upload of chunks, an Android foreground worker).
- [ ] Drag and drop, Compose, with the shared rules (`dragdrop.ts`), on desktop and on Android tablets where supported:
  - Files and links dropped onto playlists, the library views and the queue.
  - Rows dragged to playlists, the queue and other apps (as links).
  - Multi-select drags, and dragging out of Recents and the queue without queue rights.
- [ ] Drag and drop, SwiftUI, on macOS and iPad (`onDrag` / `onDrop`, `Transferable` where available): the same as the Compose step, on the shared rules.
- [ ] Gate A7.

## A8 — Account and settings

- [ ] Compose settings, with the shared settings view models (`account.ts`, `prefsclient.ts`, `accountdelete.ts`, `invites.ts`):
  - Preferences: the double-tap/double-click action, Appearance (Match System / Light / Dark, applied in the app), and debug mode with Send diagnostics.
  - Account: display name, the profile picture (upload a square crop, remove), change password, linked logins, delete account.
  - Sessions: the list (this device marked), Revoke, Log out everywhere else.
  - Invites: create (Valid for, note), the link shown once with Copy / Share, the list, Revoke.
  - Tests.
  - Compose screens (Account menu when wide, Account tab when narrow), including a square crop for the profile picture with a circle preview, and profile pictures everywhere they show (below).
- [ ] SwiftUI settings screens (a Settings scene on macOS as well), including the square crop with a circle preview, and profile pictures everywhere they show (below).
  - **Profile pictures everywhere** (both settings steps): the account button, the people lists and the Account tab, as a circle with the letter-avatar fallback (`avatar.ts avatarPlaceholder`), following light and dark mode.
- [ ] Encodes, Compose, with its shared view model (`jobs.ts`, `jobtext.ts`; Siggi, 2026-11-29): **Encodes** in the account menu (wide) or the Account tab (narrow).
  - Lists the encode jobs of the user's library items (`GET /api/jobs?state&cursor&limit`), newest first, with the web's state filter and texts.
  - Each job shows its progress, links to its item, and offers Retry where the item allows it.
  - Refreshes while jobs are running.
  - Tests.
- [ ] Encodes, SwiftUI: the same screen, on the shared view model.
- [ ] Servers and accounts: add, switch and remove servers, see who is signed in on each, and switch without restarting the app. Administration in the account menu opens the web UI in the system browser (open question 2).
- [ ] Gate A8.

## A9 — Platform integration

- [ ] System media controls (`mediasession.ts` rules: title, artist, album or the room's name, and artwork; play/pause is the listener's own mute; next only with `canSkip`; no previous or seek in rooms; only the player that has the sound fills them):
  - Apple: `MPNowPlayingInfoCenter` and `MPRemoteCommandCenter`, plus the AirPlay route picker.
  - Android: the Media3 `MediaSession` notification and lock screen.
- [ ] Desktop media controls (open question 6), following the same `mediasession.ts` rules as the step above:
  - **Linux:** MPRIS over D-Bus with `dbus-java` (title, artist, album, artwork, play/pause = mute in rooms, next only with `canSkip`).
  - **Windows:** a small native helper in `desktopApp/native/windows-smtc/` (C++/WinRT, CMake), a minimal C API (set metadata and artwork, set state, and a button callback), called through JNA.
    - Built on Siggi's Windows machine, or by a GitHub Actions Windows job if Siggi approves CI.
    - Never a committed binary: the DLL is a build output that packaging picks up.
    - The agent writes the code, the build script and the test instructions; building and checking on Windows is *(manual)*.
  - A tray menu (Windows, Linux) with play/pause and next.
- [ ] Lifecycle:
  - Background playback on iOS and Android (audio continues, the socket stays connected or reconnects, and sync is redone when the app returns).
  - Network changes (Wi-Fi ↔ mobile data), sleep and wake on desktop, and audio route changes (Bluetooth connect and disconnect, with the latency compensation updated).
  - Tests where the platform allows; manual instructions otherwise.
- [ ] Links into the app: `togethertunes://` links for rooms and items (and the `/rooms/{ref}` paths of a known server), "Open link" in the Rooms tab to paste a room or item URL, and Share / Copy link everywhere the web has Copy link.
- [ ] Accessibility: VoiceOver and TalkBack labels for every icon button, Dynamic Type and font scaling, keyboard navigation on desktop, macOS and iPad (the web's keyboard shortcuts where they make sense), and reduced motion.
- [ ] *(manual)* Platform integration check on real devices: the lock screen and notification controls, background playback for an hour, switching to Bluetooth mid-song, AirPlay, network changes, and a desktop sleep/wake cycle.
- [ ] Gate A9.

## A10 — Offline use and media cache

Siggi, 2026-11-29: the app keeps working without a connection to the server. Playlists can be made **available offline**, and **alone mode** (always local, A2) plays from what is on the device. Tracks are **cached** as they play, and upcoming queue entries are **pre-cached**. There are two stores:

- **Pinned:** items made available offline. The OS never deletes them, and the app deletes them only when the user unpins them or signs out.
- **Cache:** everything else. The OS may delete it when the device runs low on space, wherever the OS can do that.

The design:

- **Two stores per server and account.** A file is in exactly one of them, never duplicated:
  - **iOS / iPadOS:** pinned in `Application Support/Media/` (excluded from backup); cache in `Library/Caches/Media/`, which iOS clears when space runs low.
  - **macOS:** the same folders. macOS doesn't reliably clear `Caches` by itself, so the app enforces the cache limit and a free-space floor.
  - **Android:** pinned in `noBackupFilesDir/media/`; cache in `cacheDir/media/`, which the system clears when storage runs low. The app also keeps the cache under `StorageManager.getCacheQuotaBytes`.
  - **Windows / Linux:** pinned in the app's data folder (`%APPDATA%` / `$XDG_DATA_HOME`); cache in the OS cache folder (`%LOCALAPPDATA%\…\Cache` / `$XDG_CACHE_HOME`). Nothing clears these by itself, so the app enforces the cache limit and a free-space floor.
- **Moving files between the stores:**
  - Pinning an item that is already cached moves the file into the pinned store (a rename on the same volume, falling back to a copy). Nothing is downloaded again.
  - Unpinning moves the file back into the cache, so it becomes purgeable instead of being deleted.
- **The file system is the truth.** The database is only an index.
  - Before using a file, check that it exists and has the right size. A cache file the OS deleted just counts as not cached: stream it, and cache it again.
  - Files are named by item, `mediaVersion` and file name.
  - Downloads go to a partial file in the cache store and are renamed into place only when complete, so a half-written file is never used.
- **Which files:**
  - Offline playlists store `audio.m4a`, plus `mezz.mp4` when the playlist's video option is on (open question 5).
  - The cache and pre-cache store whatever the player will play: the video in video mode, the audio in Audio Only and for audio items, `audio-only.m4a` in audio-only rooms, the original with its gain for audio uploads.
  - Covers go in the cache, or are pinned along with their items.
- **Playing:** a complete local copy of any version plays from the device, in rooms too, since all versions share one timeline. Otherwise the player streams (signed URL or bearer) while a background download fills the cache. The two downloads are never doubled up on the same file.
- **Pre-caching:** the next entries of the queue (room or alone), as many as the setting says.
  - **Two settings** (Siggi, 2026-11-29): how many on unmetered networks (default 3) and how many on metered ones (default 1); 0 turns it off.
  - The current entry is cached as it plays.
  - The cache settings are the maximum size and the free-space floor; when the cache is over its limit, the least recently played files are deleted first.
- **Losing the connection in a room** (Siggi, 2026-11-29): the app stays in the room and goes back to it by itself when the connection returns, without asking. Only an explicit exit by the user leaves the room.
  - While the connection is lost, the app plays a **read-only fork** of the room: the current entry continues on the last known timeline, then the queue entries follow in the order last received (Requests, then From Playlist, with the room's gap between items), from local copies.
  - Entries without a local copy are skipped. The fork doesn't autoplay: a local pick wouldn't match what the server will choose.
  - Nothing can be changed in the fork: no queue edits, votes, skips or likes into the room. The room screens show the last known state, marked as reconnecting.
  - The fork ends in one of three ways:
    - **The connection comes back:** the app rejoins the room silently and follows the server's timeline again, jumping to whatever the room plays now. The usual sync seek is enough; nothing is asked.
    - **The user chooses "Switch to alone mode"**, the explicit exit: the app leaves the room and plays local alone mode, starting with the fork's current song and the rest of its queue. Back online, it just doesn't rejoin the room.
    - **The fork's queue runs out:** playback stops with "Waiting for the connection…" and the "Switch to alone mode" button. It goes on waiting for the room.
  - Pre-caching the next entries (above) is what keeps a fork playing.
  - Songs the fork plays are queued as offline plays (`source: "offline"`). The server records room plays only for sockets present, so these aren't counted twice.
  - **Alone mode never needs the server** (Siggi, 2026-11-29): it's local (A2), so losing the connection there changes nothing but what can play. Songs without a local copy are skipped, and autoplay picks only local songs.
- **Signed in only** (Siggi, 2026-11-29: the app can't be used signed out):
  - Offline use needs an account that has signed in on this device. The token isn't checked while offline, but the app warns when its 30-day idle expiry gets close ("Connect to the server to stay signed in").
  - A `401` once back online ends offline use until the user signs in again. The same account on the same server keeps its pinned and cached files.
  - **Signing out** (or removing the server) deletes that account's pinned files, cached files and offline data.

Steps:

- [ ] Check the server's offline pieces (requested on 2026-11-29 with exact shapes, see the notes log; the server builds them during A1–A9): what's live, and any differences from the request. Adjust the steps below to what the server built, and record it here:
  - **Incremental sync** for the library and playlists: a version per playlist, or a "changed since" query (`apps.md` "What the server must keep providing").
  - **Reporting plays made offline** later, with the time they happened (like `POST /api/items/{id}/view`, but batched and with a time), so that history and play counts stay right.
  - Any answers to open question 5 that need the server.
- [ ] Shared offline database (SQLDelight), one per server and account:
  - The library and **every** playlist with its entries (not only the offline ones), items with `mediaVersion`, and settings, so the app can be browsed offline.
  - The media index: item, version, file, store, size, last played, pinned by which playlist.
  - The cache settings, and the queue of offline plays to report.
  - Kept up to date whenever the app is online, through the server's offline sync (live since server `fc0a6b5`; the "Offline sync" section of `../plan/docs/apps.md`):
    - Library: `GET /api/library/changes?since=<libraryVersion>` (first sync `since=0`), paged by `cursor` (limit up to 1000), applying `upserted` and `removed` (`removed` is on the first page only). Store the `libraryVersion` only after the last page. On `full: true`, refetch `GET /api/library` and store the version from that answer.
    - Playlists: `GET /api/playlists` (ETag), then `GET /api/playlists/{id}` and `GET /api/me/likes` only for playlists whose `version` changed (`If-None-Match: "p<version>"` → `304`).
    - An outdated local copy shows from the entry's `item.mediaVersion`, with no extra request.
    - Upserts are idempotent "replace this entry" (the server may resend an unchanged entry), and removing an unknown item does nothing.
    - `libraryVersion`, playlist `version` and `nextCursor` are opaque: compare versions for equality only, with no arithmetic or ordering. A version may change with nothing new to fetch.
    - No periodic full refetch is needed (server `2b4f7d3`); pull-to-refresh runs a normal sync.
  - Includes migrations and tests (MockEngine for the paging, `full`, `304` and the cursor errors `invalid_since` / `invalid_cursor` / `invalid_limit`).
- [ ] Shared media store, with `expect`/`actual` folder locations per platform as listed above:
  - The two stores, moving between them, partial files and the atomic rename, and the size and existence checks.
  - Cache eviction (LRU, size limit, free-space floor, Android's cache quota).
  - **Sign-in-only rules:** there is no way into the app without an account (the first screen is add server + sign in). Signing out or removing a server deletes that account's stores and offline database. A `401` blocks offline use until the user signs in again (the same account keeps its data; a different account starts empty).
  - Tests with a fake file system, including files deleted behind the app's back, and the sign-out deletion.
- [ ] Shared download manager:
  - Downloads from `/media/{id}/v/{N}/…` with the bearer header, resuming with Range; a few downloads at a time.
  - A metered/unmetered network check per platform, with a "Download on mobile data" setting for offline playlists.
  - Survives app restarts; background downloads where the platform allows it (iOS background `URLSession`, Android WorkManager, desktop while running).
  - Never logs URLs with `sig`.
  - Tests.
- [ ] Available offline:
  - The "Available offline" toggle per playlist (and Liked Songs), with the video option.
  - Pins the playlist's items, downloads what's missing, follows changes to the playlist when online (new entries downloaded; removed entries unpinned unless another offline playlist holds them), and replaces outdated versions by the policy in open question 5.
  - Tests.
- [ ] Cache and pre-cache during playback: cache the playing entry, and pre-cache the next entries of the room or alone queue (the unmetered or metered count). The player uses a complete local copy whenever there is one; the debug overlay shows "local" or "stream" per entry. Tests with the fake player and the fake file system.
- [ ] Offline detection and the room fork while the connection is lost, in `shared/`:
  - **Detection:** the app is offline when the server can't be reached (the socket can't connect and requests fail), and online again on the first successful request.
    - Shows a banner ("You're offline. Playing what's on this device.").
    - In a room, losing the connection starts the room fork (below). In alone mode it only changes what can play.
    - Short blips don't flicker the banner: it shows after a few seconds without a connection. The fork itself starts at once, since playback just continues.
  - **The room fork** (the design above):
    - A read-only local timeline continuing the last room state (current entry, then the queue in the last received order with the room's gap), playing local copies and skipping entries without one. No autoplay.
    - The room's view models show the last state, marked as reconnecting, with every action disabled.
    - The fork ends on reconnect (rejoin silently and sync to the server's timeline), on "Switch to alone mode" (the explicit exit: becomes local alone mode, and the room is left on the server once back online), or when it runs out ("Waiting for the connection…").
    - Tests with the fake player, a fake clock and a fake socket: drop and restore the connection at points mid-song, between songs, and after the fork has run out; also the user switching to alone mode and later coming online.
- [ ] Alone mode offline, in `shared/` (the local alone mode from A2, on the offline database):
  - Browse the library and playlists from the offline database; items without a local copy are greyed out and can't be played or queued; queued ones without a copy are skipped.
  - Autoplay picks only local items.
  - **No edits offline** (Siggi, 2026-11-29; queued edits may come later): likes, playlist edits and adding media are disabled with "You're offline".
  - Plays are queued for reporting.
  - Tests.
- [ ] Back online: report the queued plays (`POST /api/me/plays`, `source: "offline"`, in pages of 500, retried safely by their ids), and resync the offline database. A room left while offline is just not rejoined. Nothing is asked. Tests and an integration test against the test server.
- [ ] Offline UI, Compose:
  - The "Available offline" toggle and video option, download progress per playlist and item, and offline / cached badges on rows.
  - Settings → **Storage**: pinned and cached sizes, the cache limit, the two pre-cache counts (unmetered and metered), "Download on mobile data", and **Clear cache** (never touches pinned items).
  - The offline banner and greyed-out rows.
- [ ] Offline UI, SwiftUI: the same as the Compose step.
- [ ] *(manual)* Offline check on real devices:
  - Make a playlist available offline, switch to airplane mode, restart the app, and play and shuffle it.
  - Come back online and check that the plays made offline show in Recents and on the web.
  - In a room, cut the connection mid-song: the room's queue keeps playing from pre-cached songs; restore it and the app rejoins the room without asking. Repeat with "Switch to alone mode", and with the fork running out.
  - Join a room whose next songs are pre-cached (check the data used).
  - Fill the device's storage (or the simulator's) and see the cache cleared while pinned items stay.
  - Sign out and check that the files are gone.
- [ ] Gate A10.

## A11 — Packaging and release

- [ ] App identity: the icon (from the web logo), names, bundle/application IDs (open question 3), version numbers in one place (Gradle, passed to Xcode), and an About screen with the server and app versions.
- [ ] Desktop packaging: `jpackage` installers (MSI or EXE for Windows; DEB and RPM, or AppImage, for Linux) with a trimmed runtime (`jlink`) and **libmpv bundled** for each OS, plus the `togethertunes://` scheme registered on each OS. Windows installers are built on Siggi's Windows machine (or a Windows CI job if approved), together with the SMTC helper; Linux packages on Linux or in CI.
- [ ] *(manual)* Desktop check on real Windows and Linux machines: install, sign in (loopback login), play in sync next to a web client, video, the media controls and the credential store.
- [ ] Mobile release builds (open question 4):
  - **Apple** (Siggi's Apple Developer account): signing with the team, the iOS/iPadOS archive uploaded to TestFlight, and a notarized macOS build (DMG). App Store submission only when Siggi decides.
  - **Android** (no Play developer account: a signed **APK**):
    - A release signing key, kept outside the repository (Siggi keeps it; losing it means users can't update in place).
    - A universal or per-ABI APK, R8 rules checked with kotlinx.serialization and JNA.
    - `versionCode` rising with every release, and install notes for phones and for headsets in developer mode.
- [ ] Gate A11. Once it is ticked, tell Siggi and the `TogetherTunes` session that the app is ready for iOS users, so the web client's iOS 15 baseline can be dropped (`apps.md` "When the app ships"). The server session does that work, not this repository.

---

## Notes / decisions log

Each step's notes go under the step (indented): `Commit abc1234.`, the tests run, decisions and deviations. Decisions that affect later steps are also listed here, with the date.

- 2026-11-28 (Siggi): the stack is a shared KMP module + SwiftUI (iOS, iPadOS, macOS) + Jetpack Compose (Android) + Compose Desktop with libmpv (Windows, Linux). No Chromium or web views.
- 2026-11-29 (Siggi): the apps look native but are laid out like the web UI. Where they differ, follow the web UI as implemented over the drawings.
- 2026-11-29: the server's app login (PKCE, device code), signed media URLs and `/api/server-info` are designed in `../plan/docs/auth.md#app-login` and `apps.md`. The `TogetherTunes` session reports when each one goes live.
- 2026-11-29: **live on the server** (server main `bbcefd0`): `GET /api/server-info`, `/authorize` and `POST /api/oauth/token` (authorization code + PKCE). The token response is `{access_token, token_type, expires_in: 2592000, user}`, where `user` is the same as `GET /api/me`. Exact requests: the "Logging in" section of `../plan/docs/apps.md`. 
- 2026-11-29: **live on the server** (server main `95f238f`): the device code flow, `POST /api/oauth/device` → `{device_code, user_code, verification_uri, verification_uri_complete, expires_in: 600, interval: 5}`, polled at `POST /api/oauth/token`. Exact requests: the end of the "Logging in" section of `../plan/docs/apps.md`.
- 2026-11-29: **live on the server** (server main `ada75ca`): signed media URLs. `POST /api/items/{id}/media-urls` → `{expiresAt, mediaVersion, files: {name: relative URL with ?sig=}}`, which covers every file of that item version. Docs: the "Signed media URLs" section of `../plan/docs/apps.md`.
- 2026-11-29: all three app pieces (PKCE login, device code, signed media URLs) also run on Siggi's test server **https://mbp.siggi.io** (`server-info`: `apiVersion: 1`, `scheme: "togethertunes"`, `tokenIdleSeconds: 2592000`). Use it for manual checks on real devices; automated tests use the local test server (A0). Details that matter for the app: a request with `sig` is decided by the signature alone (headers and cookies are ignored); using a signed URL **doesn't extend the session**, so the token only slides with API and socket use; guests get `401` from `media-urls`; wrong device codes are limited to 10 per user and per IP in a sliding 10 minutes.
- 2026-11-29 (Siggi): **offline use** is in. Playlists can be made available offline; the app plays in alone mode without a connection, caches what plays and pre-caches upcoming queue entries. There are two stores: **pinned** (never deleted by the OS) and **cache** (the OS may delete it when space runs low, where the OS supports that). Design and steps in A10.
- 2026-11-29 (Siggi): **the app can't be used signed out**. There are no guests or anonymous use in the app; offline use needs an account that signed in on the device; signing out deletes that account's downloads.
- 2026-11-29 (Siggi): **losing the connection in a room** never leaves the room. The app plays a read-only fork of the room's queue from local copies (no local autoplay) and rejoins the room without asking when the connection returns. Only the user's explicit "Switch to alone mode" leaves it. Design and step in A10.
- 2026-11-29 (Siggi): the Android app may be sideloaded onto VR headsets (Meta Quest in developer mode). On headsets and TVs the sign-in screen leads with the device code flow, so no credentials are typed on the device. Step in A1.
- 2026-11-29 (Siggi): steps combined where a small step belonged with a neighbour (A0 setup and the Compose skeletons, the login launchers, the code login with headsets, requests-only with one player with sound, navigation with frame state, the player bar into the layouts, profile pictures into settings, offline detection into the room fork, the sign-in rules into the media store, the release builds). Room view, Now Playing and Manage Room were split into Compose and SwiftUI steps.
- 2026-11-29 (Siggi): the app's UI names **no online services** (YouTube, Spotify, TIDAL, …): generic terms such as "Search online", "Online results", "Open in browser", "A link to a song or video." The rule covers the app's own strings that may reach the UI; text from the server isn't filtered, and code that never reaches the UI isn't affected. This is stricter than the web UI. Rule in CLAUDE.md.
- 2026-11-29 (Siggi): plan made more efficient.
  - *(manual)* steps no longer block gates; Siggi checks them in batches.
  - The offline server pieces were requested now instead of at A10.
  - A sync spike in A0 proves the native players early.
  - The A2 ports replay traces recorded from the web modules.
  - The shared view model steps were folded into their Compose steps.
  - iOS stays at 15 (Siggi keeps the iPhone X on iOS 15).
- 2026-11-29: requested from the `TogetherTunes` session (exact shapes sent):
  - Incremental sync: `libraryVersion` in `GET /api/me`; `version` per playlist in `GET /api/playlists`; an ETag on `GET /api/playlists/{id}` (`304`); `GET /api/library/changes?since=` → `{libraryVersion, full, upserted, removed}`.
  - Offline plays: `POST /api/me/plays {plays: [{id, itemId, playedAt, playedMs, source: "offline"}]}` → `{accepted, ignored}`, idempotent by `id`, at most 500 per request, shown in `/api/me/history`.
  - The server may change names; A10's first step records what was built.
- 2026-11-29: the server planned both offline pieces as its own steps (server plan `aece3c5`) and is building them, keeping the requested shapes with these additions:
  - **Sync:**
    - Removals are kept about 90 days. A `since` that is older, unknown or in the future gets `full: true`.
    - `upserted` is paged (cursor; default 200, max 1000). Every page carries the `libraryVersion` the first page was computed at, so the app stores it only after the last page.
    - Each playlist object also carries `version`.
  - **Plays:**
    - `playedAt` may be up to about 5 minutes in the future (clock skew). Plays older than 90 days are ignored.
    - Plays show in history with `offline: true`.
    - They count as views, but only move `last_viewed_at` forward.
    - The alone room's weighting may stay as it is (it counts songs, not time).
  - The server session messages TTApp with the final names once each step is done.
- 2026-11-29 (Siggi):
  - **Pre-caching** has two settings (unmetered, default 3; metered, default 1).
  - **No edits offline** (maybe later).
  - **Alone mode doesn't use the server**: it is local on each device, with local autoplay, and plays are reported for history. Joining and leaving rooms is checked with the server session (A2).
  - The web UI keeps its service names (only the app is stricter).
  - A **UI strings check** is added in A0.
  - Add from link, Item page, Drag and drop and Offline UI are split into Compose and SwiftUI steps.
  - The plan was committed before the first run.
- 2026-11-29: **live on the server** (server main `fc0a6b5`): offline library and playlist sync.
  - `libraryVersion` in `GET /api/me`, and `GET /api/library/changes?since=&cursor=&limit=`.
  - A `version` on every playlist (Liked Songs too), and ETags on `GET /api/playlists`, `/api/playlists/{id}` and `/api/me/likes`.
  - **New:** `item.mediaVersion` in every library and playlist entry.
  - Caveat: PostgreSQL can miss a change made in the same millisecond as a sync, so a weekly or pull-to-refresh full refetch is needed.
  - A10's offline database step uses it. `POST /api/me/plays` is the server's next step.
- 2026-11-29: **server answer on rooms in the app** (server plan `10147a5`; `../plan/docs/apps.md` "Alone mode is local to each device" and "Rooms in the app"):
  - The app joins rooms with the socket's `join` only and never calls `/api/me/play-session*`. Leaving is a socket `leave` or close.
  - Room plays are recorded by the server, so the app reports only its own alone plays (`source: "app"`) and offline plays (`source: "offline"`). History rows carry `source`.
  - A stable per-install `windowId` makes the app part of "one window with sound per person".
- 2026-11-29 (Siggi):
  - **Encodes are in the app** (A8); the admin pages and the item page's advanced tools stay in the web UI.
  - **IDs** `io.siggi.togethertunes` confirmed.
  - **Distribution:** Apple Developer account (TestFlight, notarized macOS); Android as a signed APK (no Play account).
  - The **offline rules'** defaults are confirmed.
  - **Recents while alone** shows the server's history online and the device's own history offline.
  - **Alone autoplay playlists** stay per device.
- 2026-11-29: **live on the server** (server main `418e51f`): `POST /api/me/plays`.
  - Body `{plays: [{id (UUIDv7), itemId, playedAt, playedMs, source: "offline" | "app"}]}` → `{accepted, ignored}`.
  - At most 500 per request (`413 too_many_plays`). A malformed play gets `400 invalid_plays` and nothing in the batch is recorded.
  - Duplicates, unknown items and out-of-range times are ignored.
  - `GET /api/me/history` items carry `source: room | alone | offline | app`.
- 2026-11-29 (Siggi):
  - **Desktop media controls:** Linux through `dbus-java` (MPRIS; added to the pre-approved libraries) and Windows through a small C++/WinRT helper called through JNA.
  - Siggi has a Windows machine for building and testing the Windows parts.
- 2026-11-29: **server `2b4f7d3`** fixed missed changes on PostgreSQL, so no periodic full refetch is needed.
  - Changes may resend unchanged entries (apply upserts idempotently).
  - Versions are opaque 64-bit values compared for equality only (transaction-id based on PostgreSQL), and `nextCursor` stays opaque.
  - Creating, updating or moving a playlist returns the version a later GET gives.
  - A `since` newer than the server's answers `full: true`.
