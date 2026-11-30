// The Android app: Jetpack Compose with Material 3 (screens from `ui-compose/`), Media3 / ExoPlayer for playback.
// AGP 9 has Kotlin built in, so there is no kotlin-android plugin.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "io.siggi.togethertunes.android"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.siggi.togethertunes"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

dependencies {
    implementation(project(":ui-compose"))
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
}
