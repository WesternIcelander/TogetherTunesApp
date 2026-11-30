import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Compose Multiplatform screens shared by the Android app and the desktop app (Windows / Linux).
// Platform differences go behind small expect/actual or injected pieces.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(21)

    android {
        namespace = "io.siggi.togethertunes.ui"
        compileSdk = 37
        minSdk = 26
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }

    jvm("desktop")

    sourceSets {
        commonMain.dependencies {
            api(project(":shared"))
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.ui)
            api(libs.compose.material3)
            // Covers (`cover.jpg`, with the account's bearer header) through Coil on the Ktor client.
            implementation(libs.coil.compose)
            implementation(libs.coil.network.ktor3)
        }
        named("desktopTest").dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.compose.ui.test)
            // Fake rooms answer with JSON acks.
            implementation(libs.kotlinx.serialization.json)
            implementation(compose.desktop.currentOs)
        }
    }
}
