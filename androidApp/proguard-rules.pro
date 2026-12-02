# R8 keep rules for the minified builds (release and profile).
# The libraries bring their own consumer rules (kotlinx.serialization, Ktor, Coil, Media3, Compose, SQLDelight); what
# is listed here is what they don't cover. Checked (PLAN.md A11) with the minified release APK on an emulator:
# signing in with a code, the library, a long playlist, the room list and playing (tools/android-scrollperf.py
# --apk), with no serialization or missing-class errors. JNA is only in the desktop app (the OS credential
# stores, libmpv), never in the Android app, so it needs no rules here; the desktop app isn't minified.

# Line numbers in stack traces (the mapping file retraces them; tools/release.sh keeps it with each release).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
