import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Compose Multiplatform screens shared by the Android app and the desktop app (Windows / Linux).
// Platform differences go behind small expect/actual or injected pieces.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
}

// The store build (PLAN.md A12, "Store builds with no trace of the link features"; shared/build.gradle.kts): with
// `-Ptogethertunes.storeBuild=true` the screens of the link features (src/linkFeatures/full/) are left out and
// src/linkFeatures/store/'s empty stand-ins are compiled instead. The link features' UI tests are in
// src/linkFeatures/fullTest/.
val storeBuild: Boolean = providers.gradleProperty("togethertunes.storeBuild").orNull?.trim() == "true"

kotlin {
    jvmToolchain(21)

    android {
        namespace = "io.siggi.togethertunes.ui"
        compileSdk = 37
        minSdk = 26
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
        // Siggi's icons and missing-cover pictures (Compose resources, from tools/sync-graphics.sh).
        androidResources {
            enable = true
        }
    }

    jvm("desktop")

    sourceSets {
        commonMain {
            kotlin.srcDir(if (storeBuild) "src/linkFeatures/store/kotlin" else "src/linkFeatures/full/kotlin")
        }
        named("desktopTest") {
            if (!storeBuild) kotlin.srcDir("src/linkFeatures/fullTest/kotlin")
        }
        commonMain.dependencies {
            api(project(":shared"))
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.ui)
            api(libs.compose.material3)
            // Covers (`cover.jpg`, with the account's bearer header) through Coil on the Ktor client.
            implementation(libs.coil.compose)
            implementation(libs.coil.network.ktor3)
            // Siggi's icons (vector drawables) and missing-cover pictures, copied by tools/sync-graphics.sh.
            implementation(libs.compose.components.resources)
        }
        named("desktopTest").dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.compose.ui.test)
            // Fake rooms answer with JSON acks.
            implementation(libs.kotlinx.serialization.json)
            // Fake upload servers (UploadsUiTest) answer the shared uploader's requests.
            implementation(libs.ktor.client.mock)
            implementation(compose.desktop.currentOs)
        }
    }
}

compose.resources {
    packageOfResClass = "io.siggi.togethertunes.ui.resources"
    publicResClass = false
    generateResClass = always
}
