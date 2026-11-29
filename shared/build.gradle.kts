import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The shared Kotlin Multiplatform module: all app logic (API client, auth, room client, sync engine,
// offline storage, view models). No UI code. Apple apps use it as the `Shared` framework through SKIE.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.skie)
}

kotlin {
    jvmToolchain(21)

    // Android target (AGP 9's KMP library plugin; this replaces `androidTarget()`).
    android {
        namespace = "io.siggi.togethertunes.shared"
        compileSdk = 37
        minSdk = 26
        // commonTest also runs on the JVM against the Android code (`:shared:testAndroidHostTest`).
        withHostTest {}
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }

    // Windows / Linux desktop app (and the fast `jvmTest`).
    jvm("desktop")

    // Apple: one `Shared` framework per target, consumed by the Xcode project (A0 Apple skeleton).
    // macosX64 is deprecated by Kotlin (tier 3) but kept for Intel Macs while it still builds.
    listOf(
        iosArm64(),
        iosSimulatorArm64(),
        macosArm64(),
        macosX64(),
    ).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
            binaryOption("bundleId", "io.siggi.togethertunes.shared")
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.websockets)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.ktor.client.okhttp)
        }
        named("desktopMain").dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        appleMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
    }
}

// `:shared:jvmTest` (the name CLAUDE.md and PLAN.md use) runs the JVM tests, which live in the `desktop` target.
tasks.register("jvmTest") {
    group = "verification"
    description = "Runs the shared module's tests on the JVM (the desktop target)."
    dependsOn("desktopTest")
}
