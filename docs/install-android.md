# Installing TogetherTunes on Android

TogetherTunes for Android isn't in an app store. It comes as one file, `TogetherTunes-<version>-<build>.apk`, that
works on every Android phone, tablet and headset with **Android 8.0 or newer**.

Check the download if you like: its SHA-256 is in the `.sha256` file next to it.

## Phones and tablets

1. Download the APK on the phone (or copy it there).
2. Open it from the browser's downloads or the Files app.
3. Android asks to allow installing apps from that source the first time: tap **Settings**, turn on
   **Allow from this source**, go back and tap **Install**. (On Android 8 to 12 the switch is under Settings → Apps
   → Special app access → Install unknown apps.) You can turn the permission off again afterwards.
4. Play Protect may say it doesn't know the developer: tap **More details → Install anyway**.
5. Open TogetherTunes, add your server and sign in.

**Updates:** install the newer APK the same way. It replaces the app and keeps your sign-in and downloads. Android
refuses an older build over a newer one, and refuses an APK that wasn't signed by the same key (if that happens,
you have a file that wasn't made by your server's admin).

## Headsets (e.g. Meta Quest) in developer mode

Standalone headsets don't open APK files themselves; install from a computer with `adb` (Android's platform tools:
developer.android.com/tools/releases/platform-tools).

1. **Developer mode, once:** the headset's account must belong to a developer organization (free, made on the
   headset maker's developer site). Then turn on Developer Mode for the headset in the phone app that manages it
   (Menu → Devices → the headset → Headset settings → Developer Mode) and restart the headset.
2. Connect the headset to the computer by USB and put it on: allow **USB debugging** for this computer (tick
   "Always allow").
3. On the computer: `adb devices` lists the headset. Then

   ```
   adb install -r TogetherTunes-<version>-<build>.apk
   ```

   (`-r` replaces an installed version and keeps its data.)
4. In the headset the app is under the app library's **Unknown sources** filter. Open it and add your server.
   Signing in on a headset shows a **code**: enter it in a browser on your phone or computer, signed in to the
   server, and no password is typed in the headset.

**Updates:** run the same `adb install -r` with the new APK.

## Removing it

Uninstall it like any app (on a headset: `adb uninstall io.siggi.togethertunes`, or in the app library). That deletes
its downloads and sign-in.
