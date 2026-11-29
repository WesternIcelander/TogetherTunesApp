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
| `build-logic/` | Gradle build logic (the UI strings check). |

Requires **JDK 21**. Versions of every dependency are in `gradle/libs.versions.toml`.

## Commands

All from the repository root:

- **Shared module tests:** `./gradlew :shared:jvmTest` (fast), `./gradlew :shared:allTests` (every target, including the iOS simulator).
- **Android:** `./gradlew :androidApp:assembleDebug`, install with `./gradlew :androidApp:installDebug` on a running emulator.
- **Desktop:** `./gradlew :desktopApp:run`; installers with `./gradlew :desktopApp:packageDistributionForCurrentOS`.
- **Apple:** `cd apple && xcodegen generate`, then `xcodebuild -project apple/TogetherTunes.xcodeproj -scheme TogetherTunes-iOS …` / `-scheme TogetherTunes-macOS …`. The Xcode build runs the Gradle task that builds the `shared` framework.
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
