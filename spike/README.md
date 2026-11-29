# Sync spike (throwaway)

PLAN.md A0 "Sync spike": proves early that each native player can follow a room's timeline. **Removed at the end of
A3** (the debug screen step deletes `spike/`); nothing here is product code, and nothing outside `spike/` depends on it.

- `driver.mjs` (Node, `../web/node/node`): uploads a 150 s click-track audio item and a 90 s 720p30 video item to the
  test server (once per server), clears the fixture room, queues audio, video, audio and plays; `next` skips.
- `core/` (`:spike:core`, plain JVM): sign-in with a password (`POST /api/auth/token`), a bare WebSocket join, a clock
  sync (8 sequential `time` exchanges, lowest RTT, every 15 s), signed media URLs, and the sync loop: load at the
  timeline position, measure where loads and seeks settle (separate learnt leads for loads and seeks, up to two
  re-seeks when a landing is more than 150 ms off), then the web's rate nudges (±3 %, ±5 % above 300 ms, stop at
  10 ms) with the rate change's own position step learnt and allowed for. Logs one `DRIFT` line per 250 ms tick.
- `desktop/` (`:spike:desktop`): libmpv through the A0 bindings in `:desktopApp`, video in a Compose window.
- `android/` (`:spike:android`): Media3 ExoPlayer, `PlayerSurface` in Compose. Extras `baseUrl`, `user`, `password`,
  `room`, `correct=false` (measure only), `smoothMs=3500` (decide on the mean drift; for the emulator).
- `apple/` (XcodeGen, `SyncSpike-iOS` / `SyncSpike-macOS`): the same loop in Swift with AVPlayer, video through an
  `AVPlayerLayer`. Launch arguments `-baseUrl … -user … -password … [-room …] [-correct NO]`.
- `analyze.mjs`: per load (start or skip), time to within 40 ms and the drift then held.

## Running

```sh
tools/testserver.sh --port 18080 --info-file /tmp/ts.info &      # keep it running
M=$(grep manifest= /tmp/ts.info | cut -d= -f2); B=http://127.0.0.1:18080
../web/node/node spike/driver.mjs $B $M setup                    # plays the long audio item
# start one player (below), wait ~40 s, then:
../web/node/node spike/driver.mjs $B $M next                     # skip to the video
../web/node/node spike/analyze.mjs <player log>
```

- Desktop: `./gradlew :spike:desktop:installDist`, then
  `spike/desktop/build/install/desktop/bin/desktop $B alice alice-test-password testroom --seconds 80 --log desktop.log`.
- Android: `./gradlew :spike:android:assembleDebug`, `adb install -r spike/android/build/outputs/apk/debug/android-debug.apk`,
  `adb reverse tcp:18080 tcp:18080`, `adb shell am start -n io.siggi.togethertunes.spike/io.siggi.togethertunes.spike.android.SpikeActivity -e baseUrl $B`,
  log with `adb logcat -s SPIKE:I`. On a real phone over Wi-Fi, give the Mac's LAN URL instead (the test server binds
  127.0.0.1, so keep `adb reverse` over USB).
- macOS: `cd spike/apple && xcodegen generate && xcodebuild -project SyncSpike.xcodeproj -scheme SyncSpike-macOS -derivedDataPath build/dd build`,
  then `build/dd/Build/Products/Debug/SyncSpike.app/Contents/MacOS/SyncSpike -baseUrl $B > macos.log`.
- iOS simulator: build `SyncSpike-iOS` for `generic/platform=iOS Simulator`, `xcrun simctl install booted …/Debug-iphonesimulator/SyncSpike.app`,
  `xcrun simctl launch --console-pty booted io.siggi.togethertunes.spike -baseUrl $B > ios.log`.
