import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The shared Kotlin Multiplatform module: all app logic (API client, auth, room client, sync engine,
// offline storage, view models). No UI code. Apple apps use it as the `Shared` framework through SKIE.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.skie)
    // testServer.useIn(task): a throwaway TogetherTunes server for the integration tests (tools/testserver.sh).
    id("togethertunes.test-server")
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
    jvm("desktop") {
        // Integration tests against a real server (`:shared:desktopIntegrationTest`, source set
        // `desktopIntegrationTest`), kept out of `jvmTest` / `desktopTest`.
        val main = compilations.getByName("main")
        compilations.create("integrationTest") {
            associateWith(main)
        }
    }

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
            implementation(libs.ktor.client.mock)
        }
        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.ktor.client.okhttp)
        }
        named("desktopMain").dependencies {
            implementation(libs.ktor.client.okhttp)
            // The OS credential stores (macOS Keychain, Windows Credential Manager, libsecret) for tokens.
            implementation(libs.jna)
        }
        named("desktopIntegrationTest").dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlin.test.junit)
            implementation(libs.kotlinx.coroutines.test)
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

// `:shared:desktopIntegrationTest`: needs the server next to this repository (../), Maven, ffmpeg and JDK 21;
// it builds the server jar and its test fixture when needed and runs a throwaway server (tools/testserver.sh).
// A plain Test task (not a Kotlin test run), so it stays out of `allTests` and `check`; the gate runs it separately.
tasks.register<Test>("desktopIntegrationTest") {
    group = "verification"
    description = "Runs the shared module's integration tests against a throwaway TogetherTunes server."
    val integrationTest = kotlin.jvm("desktop").compilations.getByName("integrationTest")
    testClassesDirs = integrationTest.output.classesDirs
    classpath = files(integrationTest.output.allOutputs, integrationTest.runtimeDependencyFiles)
    useJUnit()
    testServer.useIn(this)
}
