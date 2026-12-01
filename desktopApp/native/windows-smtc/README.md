# Windows media-controls helper (`tt_smtc.dll`)

A small C++/WinRT library that gives the desktop app Windows' **System Media Transport Controls** (the media flyout
by the volume, the media keys, the lock screen) for its window. The app calls its C API (`src/tt_smtc.h`) through
JNA (`desktopApp/src/main/kotlin/io/siggi/togethertunes/desktop/media/SmtcMediaControls.kt`), on the same plans as
every other platform's controls (`MediaSessionRules`, the web's `mediasession.ts`): title, artist, album (else the
room's name), artwork and the progress bar while this device's player is heard; Play / Pause are the listener's own
mute, Next skips only for people who may skip, no previous or seeking.

The DLL is a build output and is **never committed** (`*.dll` and `out/` are git-ignored).

## Building (on Windows)

Needs CMake 3.20+ and Visual Studio 2022 (or its Build Tools) with "Desktop development with C++", which brings a
Windows 10/11 SDK with the C++/WinRT headers.

```
powershell -ExecutionPolicy Bypass -File desktopApp\native\windows-smtc\build.ps1
```

This builds `out\tt_smtc.dll` (Release, x64, static C runtime). From there:

- `gradlew :desktopApp:run` finds it (`SmtcLibrary.candidates`: `-Dtogethertunes.smtc` / `TOGETHERTUNES_SMTC`, the
  packaged app's resources, then `native/windows-smtc/out/`).
- Packaging (`gradlew :desktopApp:packageDistributionForCurrentOS`) copies it into the app's resources
  (`:desktopApp:collectNativeHelpers` → `build/app-resources/windows-x64/`).

Without the DLL the app runs without Windows media controls and logs `tt_smtc.dll not found` (the tray menu still
works).

## Checking it (manual)

1. Build the DLL, then start the app with `gradlew :desktopApp:run` and sign in to a test server
   (`tools/testserver.sh` on another machine, or any server with a room that has music).
2. Open a room and listen (the sound here). Open the media flyout (the volume icon in the taskbar, or a media key):
   it shows TogetherTunes with the title, artist, album (or the room's name), the cover and the progress bar.
3. Pause in the flyout (or the Play/Pause media key): the app mutes, the flyout shows paused, the room goes on
   (another client still hears it). Play unmutes.
4. Next in the flyout skips the song for an account that may skip (e.g. `alice`). For a member without skip rights
   (e.g. `bob` in a room where only owners skip) Next is greyed out. Previous is always greyed out and there's no
   seeking.
5. Move the sound to another device (or switch to requests-only mode): the flyout's TogetherTunes entry disappears.
6. The tray icon (bottom right, maybe in the overflow): its menu has Play / Pause and Next with the same rules.
7. Quit the app: the flyout entry and the tray icon go away.
