// Generates the Android app's baseline profile (Siggi approved the tooling, 2026-12-01): a macrobenchmark
// test module that drives the app on an emulator with UiAutomator (startup, flinging the main lists,
// opening Now Playing) and records what runs. Run it through `tools/android-baselineprofile.sh`, which
// starts a test server and passes its address and the fixture user to the test.
plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "io.siggi.togethertunes.baselineprofile"
    compileSdk = 37

    defaultConfig {
        // Baseline profiles are collected on API 28 and newer (33+ without root, like the emulator).
        minSdk = 28
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    targetProjectPath = ":androidApp"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    jvmToolchain(21)
}

baselineProfile {
    // The emulator that is running (`adb devices`), not a Gradle managed device.
    useConnectedDevices = true
}

dependencies {
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}
