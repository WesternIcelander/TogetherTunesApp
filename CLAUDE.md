# CLAUDE.md

Native desktop and mobile apps for **TogetherTunes**, Siggi's self-hosted media server built around shared listening rooms. The server lives in the parent directory (`../`, its own repository and its own Claude session, `TogetherTunes`); its design is in `../plan/docs/` (start with `README.md`, then `apps.md`, `ui.md`, `api.md`, `rooms.md`, `auth.md`). This repository holds only the apps.

## Ground rules

- **Implement milestone by milestone**, following `PLAN.md`. Don't start the next milestone until the current milestone's gate step is ticked.
- **Stack** (Siggi, 2026-11-28; recorded in `../plan/docs/apps.md`):
  - **`shared/`**: one Kotlin Multiplatform module with all logic: API client, auth and token storage interface, WebSocket room client, clock sync and the sync engine, offline storage, and the **view models** (screen state + actions). No UI code.
  - **iOS / iPadOS / macOS:** SwiftUI + AVFoundation (`AVPlayer`), one Xcode project with an iOS and a macOS target, using `shared` as a framework (SKIE for Swift-friendly flows, enums and suspend functions).
  - **Android:** Jetpack Compose with Material 3 + Media3 / ExoPlayer.
  - **Windows / Linux:** Compose Multiplatform Desktop + libmpv.
  - Android and desktop share their Compose screens in **`ui-compose/`** (Compose Multiplatform, Android + JVM targets); platform differences go behind small expect/actual or injected pieces.
  - **No Chromium, Electron, Tauri or web views** anywhere, also not for login (the system browser is used, [auth.md#app-login](../plan/docs/auth.md#app-login)).
- **Look native, lay out like the web UI** (Siggi, 2026-11-29). Each app uses its platform's own controls, navigation, typography, menus and sheets (Liquid Glass comes from the system on iOS/macOS 26). **Icons are Siggi's own** wherever one exists (Siggi, 2026-11-30): the 20 icons in `../web/static/img/icons/` (play, pause, stop, prev, next, heart_empty, heart_full, speaker, speaker_mute, upvote, delete, skip, more, edit, autoplayon, autoplayoff, library, nowplaying, room, search) replace the system symbols everywhere, used as `../web/src/icons.ts` maps them, drawn as template images in the current tint colour. The play / pause / stop icon is drawn 2.56 times the size of the icons beside it (its shape is 100 of 256 tall; Siggi). SF Symbols (Apple) and Material Symbols (Android/desktop) are only for things Siggi has no icon for (e.g. share, settings, add, back). The missing-cover pictures (`../web/static/img/cover/<music|musicvideo|video>-<light|dark>.png`, picked by `coverKind`) are shown wherever an item or playlist has no cover, but the **screens are arranged like the web UI**: the wide layout (header with search and account button, left sidebar Library | Rooms, the middle view, right panel Queue | Recents | Room, player bar, room view, Now Playing View) and the narrow layout (top bar with back button, bottom tabs Library / Now Playing / Room / Search / Account, mini player, full-screen Now Playing). **Follow the web UI as implemented** (`../plan/docs/ui.md`, its "As built" notes, and the running web app) **over Siggi's drawings** in `../plan/drawings/` where they differ (Siggi, 2026-11-29). Use the platform's equivalent of a web control (a native context menu for right-click / ⋯ menus, a sheet or alert for modals, the system share and copy) rather than imitating the web's look. Don't redesign beyond that unless Siggi asks.
- **Wide or narrow layout** follows the web's rule by window width: wide from about 800 pt / dp (Mac, Windows, Linux, iPad and Android tablets in landscape, large windows), narrow below (phones; iPad split view or slide over when narrow). The switch must not interrupt playback.
- **Same rules as the web, enforced by the server.** The apps reflect permissions the server sends (`you.*`, roles) and show the server's error messages; never rely on the app to enforce anything. Behaviour that the web client gets from a DOM-free module (`../web/src/*.ts` with `node:test` tests, e.g. `listensync.ts`, `clocksync.ts`, `roomclient.ts`, `interactions.ts`, `panels.ts`, `alone.ts`, `soundwindow.ts`) is ported into `shared/` with the same behaviour, and its test cases are ported too, so the apps stay in sync with the web.
- **Synchronised playback is the core.** The sync engine (clock sync, timeline anchor, drift correction) lives in `shared/` behind one player interface ("play this item at this media position at this server time", seek, rate, volume, mute, audio-only, report position); each platform implements only the player. A change to sync behaviour is tested against the shared tests and checked against a web client playing the same room.
- **Supported platforms and minimums:**
  - **iOS / iPadOS 15** and newer, so Siggi's iPhone X and iPod touch 7 (iOS 15.1) work. Use newer SwiftUI APIs (e.g. `NavigationStack`, `NavigationSplitView`) behind `if #available` with an iOS 15 fallback. Test devices: iPad Pro M1 (iPadOS 26.1), iPhone X (iOS 15.1), iPod touch 7 (iOS 15.1), plus the simulators.
  - **macOS 13** and newer.
  - **Android 8.0 (API 26)** and newer.
  - **Windows 10/11 x64** and **Linux x64** (a current Ubuntu/Fedora with PipeWire or PulseAudio).
- **Kotlin and Swift versions:** current stable Kotlin, Gradle with a version catalog (`gradle/libs.versions.toml`) and the Gradle wrapper; the Xcode project is generated from `apple/project.yml` with **XcodeGen** (the `.xcodeproj` is not committed). JDK 21 for Gradle and the desktop app.
- **Keep dependencies minimal.** Pre-approved:
  - Kotlin: kotlinx.coroutines, kotlinx.serialization (JSON), kotlinx-datetime, Ktor client (OkHttp engine on Android and desktop, Darwin on Apple, WebSockets plugin), SQLDelight (offline database), SKIE, Compose Multiplatform + Material 3, AndroidX (Activity, Lifecycle, Navigation, Media3 ExoPlayer and session, Browser for Custom Tabs, Security/DataStore), Coil 3 (images), JNA (libmpv on desktop, the Windows media-controls helper), dbus-java (MPRIS on Linux; Siggi, 2026-11-29), kotlin.test / JUnit, Turbine, Ktor MockEngine.
  - Apple: only Apple frameworks (SwiftUI, AVFoundation, MediaPlayer, AuthenticationServices, Security/Keychain, UniformTypeIdentifiers).
  - Native: libmpv (desktop player, bundled with the desktop app), and our own small C++/WinRT helper for the Windows media controls (`desktopApp/native/windows-smtc/`, built on Windows; never a committed binary).
  - Tools: XcodeGen, jpackage (desktop installers).
  - Ask Siggi before adding anything else.
- **Signed in only** (Siggi, 2026-11-29): the app can't be used signed out. It has no guest or anonymous mode (the web's guest features, Join as guest and guest names, aren't in the app). The first screen is add server + sign in. Signing out (or removing a server) deletes that account's downloaded and cached media and its offline data.
- **Alone mode is local** (Siggi, 2026-11-29): the app's alone mode never uses the server's alone room or play session. Its state (current song, position, queue, history, the playlists picked for autoplay) lives on the device, and autoplay runs in the app by the server's rules. Media are streamed or played from local copies, and plays are reported to the server for history and play counts. So the app's alone state doesn't follow the user to the web or to other devices. Rooms are joined and left from it, with the fork / restore choice made locally.
- **Offline use** (Siggi, 2026-11-29; PLAN.md A10): playlists can be made available offline, alone mode works without a connection to the server, and what plays is cached and upcoming queue entries are pre-cached. Media live in two stores per server and account: **pinned** (offline items; the OS never deletes them) and **cache** (purgeable; in the OS's cache location where the OS clears it on low storage, plus the app's own size limit). The file system is the truth; the database is only an index, and a missing cache file just means "not cached". **Losing the connection in a room never leaves the room:** the app plays a read-only fork of the room's queue from local copies (no local autoplay) and rejoins without asking when the connection returns; only the user's explicit "Switch to alone mode" leaves the room.
- **Secrets:** bearer tokens live only in the platform's secure store (Keychain on Apple, Android Keystore-backed storage, the OS credential store on desktop: macOS Keychain / Windows Credential Manager / libsecret, with an encrypted-file fallback that is noted to the user). Never log tokens, codes, PKCE verifiers, `sig=` media URL parameters, stream URL tokens or RTMP keys, not even in debug logs.
- **No third-party product or service names in the apps** (Siggi, 2026-11-29; stricter than the web UI): user-visible text never names an online service or product. That covers YouTube, Spotify, TIDAL and other music or video services, as well as VRChat, VRCDN, ETS2/ATS and other games and services the outputs happen to work with.
  - Use generic terms. Where a link from another service can be pasted: "Add from link", "Request Link", with the hint "A link to a song or video." YouTube search is **"Search online"**, its results are **"Online results"**, and the watch page opens with **"Open in browser"**. An item's source is "From a link" rather than the service.
  - Where the web UI names a service, the app's wording deviates from the web's.
  - **The rule applies to the app's own strings**: every string in the app (labels, messages, hints, error texts, accessibility labels, notifications) that may end up in the UI. Text that comes from the server (error messages, item data, room names) is shown as it comes and isn't filtered.
  - Icons and logos of services are never shown either.
  - **One exception, Discord** (Siggi, 2026-11-29): the Discord status setting and its first-time prompt (PLAN.md A9) may say "Discord", only in string literals marked `// ui-allow: Discord`. Discord's logo still isn't shown.
  - Enforced by `./gradlew checkUiStrings` (part of `check`; PLAN.md A0). It scans string resources and the string literals of `ui-compose/`, `androidApp/`, `desktopApp/`, `apple/` and `shared/`'s view models, which therefore go in a `viewmodel` package (or a file named `*ViewModel.kt`). A literal that never reaches the UI is exempted with `// not-ui` on its line. The name list is `build-logic/src/main/kotlin/io/siggi/togethertunes/buildlogic/uistrings/ServiceNames.kt`.
  - Code that never reaches the UI isn't affected: identifiers (`youtubeUrl`, `/api/imports/youtube`), log messages, code comments, `PLAN.md` and design docs may name them.
- **User-visible wording** comes from the web UI: same labels, messages and empty-state texts ("Add from link", "Requests-only mode", "Nothing is playing", …), adapted only where a platform convention needs it.

## The server (upstream)

The TogetherTunes server is an upstream project for this repository, like SiggiHTTP is for the server: it has its own Claude session, **`TogetherTunes`** (find it with `ListAgents`).

- **Never modify anything outside this repository**: not `../` (server code, its `plan/` docs, its tests or tools), not copies or patches of it here, and no workarounds that reimplement server behaviour in the app. Reading it is fine and expected: the web client in `../web/src/` is the reference implementation of every client behaviour.
- **Server changes** (API, data, endpoints, bugs) are requested from the `TogetherTunes` session with `SendMessage`: what the app needs and why, with an example request. It builds them as its own PLAN.md steps and reports back when they are live, documented in `../plan/docs/apps.md` / `api.md`.
- **While waiting for a server change**, leave the affected step unchecked with an indented note saying what was requested and from whom, and stop (in a `run-plan` run, return ok=false). Steps that only depend on parts that are already live can go ahead; PLAN.md marks steps that need an unbuilt server feature with *(needs server: …)*.
- **Running the server for tests:** build it from `../` (`mvn package -DskipTests` in `../`) and run the jar against a throwaway data dir, ideally the server's test environment (`../tools/testenv/`: `../web/node/node ../tools/testenv/fixture.mjs` builds `../.testenv/` with users `alice` (admin) and `bob`, a room, playlists, likes and media of every type; ids in `../.testenv/manifest.json`). Copy the fixture's data dir into a temp dir before starting a server on it, never run against `../.testenv/` itself, and never against Siggi's own `../config.json` / `../data/`. Building the server only produces ignored build output in `../`; nothing in `../` may be edited or committed.

## PLAN.md conventions

- Every `- [ ]` line in `PLAN.md` is one step. Do only the step you were given.
- `[x]`: done, the tests for what changed pass, committed and pushed (see the git workflow below; the step's note records the commit).
- **Tests while iterating:** run the tests that cover what changed, not everything: `./gradlew :shared:jvmTest` (fast; the shared module's tests run on the JVM), plus `:shared:iosSimulatorArm64Test` when the change touches Apple-specific shared code, `:ui-compose:…`, `:androidApp:testDebugUnitTest`, `:desktopApp:test`, or the Xcode scheme's tests (`xcodebuild test -scheme TogetherTunes-iOS -destination 'platform=iOS Simulator,name=…'`) for the platform touched. Name the tests you ran in the step's notes. The full check (`./gradlew check` plus both Xcode test schemes and the server integration tests) runs at the milestone gate.
- **Builds the step touches must succeed:** a step that changes `shared/` builds every app that uses the changed part (`./gradlew :androidApp:assembleDebug :desktopApp:jar` and the iOS/macOS framework + `xcodebuild build` for both Apple targets).
- **UI checks:** use the simulators/emulators an agent can drive: the iOS simulator (`xcrun simctl`, XCUITest, screenshots), the Android emulator (`adb`, Compose UI tests, screenshots) and the desktop app (Compose UI tests, screenshots). Screenshots for review go in the step's notes as paths under the session's scratchpad, never into the repository.
- `[?]`: **implemented, awaiting manual verification.** Used for steps marked *(manual)* (real devices, real sync tests next to a web client, Windows/Linux machines, store/notarization accounts). Do everything an agent can (simulators, test pages, scripts, written test instructions under the step), then mark it `[?]`; this counts as success for the run. Siggi flips it to `[x]` after checking.
- If a step can't be finished, leave it `[ ]`, add an indented note explaining why, and stop.
- **Gates:** each milestone ends with a gate step. It first checks the milestone's steps: if any isn't `[x]`, it lists what's left and stops **without running the tests**. **Exceptions:** *(manual)* steps marked `[?]` don't block a gate (Siggi checks them in batches whenever convenient; a failed check gets a fix step added where it belongs), and neither do steps PLAN.md explicitly says don't block it. Only when all are done does it run the full check, and it ticks itself only if that passes (a failure is noted under the gate and stops the run). A ticked gate doesn't stop the run: it continues with the next milestone. A gate that can't be ticked stops the run for review.
- **When a run stops** (a gate can't be ticked yet, the run hit its step limit, a step failed, or it is waiting on the server), the session that started the run sends Siggi a push notification (`PushNotification`) saying which milestone or step it stopped at and why.
- **Stop what you start.** Servers, emulators and simulators started for a test are stopped before the step ends, also when it fails (note PIDs and `kill` them; `xcrun simctl shutdown`, `adb emu kill`).

## Repository layout and git workflow

Two branches, each checked out in its own worktree:

- **`main`**: the code. Checked out at the repository root (`TTApp/`).
- **`plan`**: this `CLAUDE.md`, `PLAN.md` and the apps' own design notes (`docs/`, when there are any). Checked out at `plan/` inside the root (a git worktree). The root's `CLAUDE.md` and `PLAN.md` are symlinks into it. `plan/`, `CLAUDE.md` and `PLAN.md` are listed in `.git/info/exclude`, so never add them to `main`.

Remote: `origin` (`ssh://git@github.com/WesternIcelander/TogetherTunesApp.git`). The SSH agent provides the GitHub key. On the first push of each branch, set its upstream: `git push -u origin main` / `git push -u origin plan`.

**After each step is done:**

1. **Commit the code on `main`** (from the repository root) and **push `main`**.
2. **Record the commit:** take the new `main` commit's hash, abbreviated to its first **7 hex digits** (`git rev-parse --short=7 HEAD`), and write it into the step's notes in `PLAN.md` together with the rest of the notes (e.g. `Commit 1a2b3c4. Tests: …. Decisions: …`). A step that needed several commits lists each of them.
3. **Update the notes:** tick the step in `PLAN.md`, add any decisions or deviations to its notes, and update `CLAUDE.md` or `docs/` if the design changed.
4. **Commit on `plan`** (run git from `plan/`) and **push `plan`**.

Push after every commit, on both branches. A step with no code change (e.g. a gate or a manual check) commits only on `plan` and says so in its note instead of a hash.

## Commands

All from the repository root (filled in by the setup milestone as they come to exist):

- **Shared module tests:** `./gradlew :shared:jvmTest` (fast), `./gradlew :shared:allTests` (every target, including the iOS simulator).
- **Android:** `./gradlew :androidApp:assembleDebug`, install with `./gradlew :androidApp:installDebug` on a running emulator.
- **Desktop:** `./gradlew :desktopApp:run`; installers with `./gradlew :desktopApp:packageDistributionForCurrentOS`.
- **Apple:** `cd apple && xcodegen generate`, then `xcodebuild -project apple/TogetherTunes.xcodeproj -scheme TogetherTunes-iOS …` / `-scheme TogetherTunes-macOS …`. The Xcode build runs the Gradle task that builds the `shared` framework.
- **Test server:** `tools/testserver.sh` (builds the server jar and its fixture when needed, runs a server on a temp copy, prints the base URL and the manifest path; `-- <command>` runs a command against it; `--help`). **Integration tests:** `./gradlew :shared:desktopIntegrationTest` (source set `shared/src/desktopIntegrationTest/`, one test server per build, read through `TestServer`; not part of `jvmTest` or `check`).
- **Web traces:** `./gradlew :shared:recordWebTraces` (`tools/webtraces/`) rerecords the JSON traces of the server's web modules into `shared/src/commonTest/resources/webtraces/`; tests replay them with `WebTrace.load(name).replay { … }` (`shared/src/commonTest/kotlin/…/webtraces/`). Rerecord after the server's web modules change and commit the traces with the port.
- **Everything (gate):** `./gradlew check` plus `xcodebuild test` for both Apple schemes and `./gradlew :shared:desktopIntegrationTest`.
