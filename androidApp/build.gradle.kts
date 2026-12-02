// The Android app: Jetpack Compose with Material 3 (screens from `ui-compose/`), Media3 / ExoPlayer for playback.
// AGP 9 has Kotlin built in, so there is no kotlin-android plugin.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    // The baseline profile (`:baselineprofile` generates it; `tools/android-baselineprofile.sh`), shipped in
    // the release and profile builds from src/main/generated/baselineProfiles/.
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "io.siggi.togethertunes.android"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.siggi.togethertunes"
        minSdk = 26
        targetSdk = 37
        // gradle.properties `app.version` / `app.build` (one place for every app; the root build checks them).
        versionCode = rootProject.extra["appBuild"] as Int
        versionName = rootProject.extra["appVersion"] as String
        // Instrumented checks on an emulator (`:androidApp:connectedDebugAndroidTest`), e.g. the media session's mirror.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
        // A release-like build to measure performance with (`tools/install-device.sh android --profile`):
        // not debuggable, R8 and resource shrinking on, signed with the debug key. For local use only; the
        // real release signing comes with A11. Debug builds of Compose are much slower (debuggable ART,
        // no R8), so frame rates are measured only on this one.
        create("profile") {
            initWith(getByName("release"))
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }
}

kotlin {
    jvmToolchain(21)
}

baselineProfile {
    // One profile for every build type, kept in src/main/generated/baselineProfiles/ (committed).
    mergeIntoMain = true
    // Generated only on request (tools/android-baselineprofile.sh), never by an ordinary release build.
    automaticGenerationDuringBuild = false
}

dependencies {
    implementation(project(":ui-compose"))
    // Installs the baseline profile on devices that don't get it from a store (sideloaded APKs).
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))
    implementation(libs.androidx.activity.compose)
    // Custom Tabs for the app login (system browser, never a web view).
    implementation(libs.androidx.browser)
    implementation(libs.kotlinx.coroutines.android)
    // The player (player/ExoPlatformPlayer): ExoPlayer, OkHttp for the bearer header, the video surface in
    // Compose, and the media session service for background playback.
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.media3.ui.compose)
    implementation(libs.androidx.media3.session)

    // Unit tests on the JVM (`:androidApp:testDebugUnitTest`), e.g. the device table.
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlin.test.junit)
    // Instrumented tests on an emulator (AndroidX Test, approved 2026-12-01).
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlin.test)
    androidTestImplementation(libs.kotlin.test.junit)
}
