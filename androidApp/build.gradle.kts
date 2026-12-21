// The Android app: Jetpack Compose with Material 3 (screens from `ui-compose/`), Media3 / ExoPlayer for playback.
// AGP 9 has Kotlin built in, so there is no kotlin-android plugin.
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    // The baseline profile (`:baselineprofile` generates it; `tools/android-baselineprofile.sh`), shipped in
    // the release and profile builds from src/main/generated/baselineProfiles/.
    alias(libs.plugins.androidx.baselineprofile)
    id("togethertunes.third-party-notices")
}

// The release signing key (PLAN.md A11) lives outside the repository: a properties file (storeFile, storePassword,
// keyAlias, keyPassword; `tools/release.sh android-key` makes both) at ~/.togethertunes/android-signing.properties,
// or wherever the Gradle property `togethertunes.androidSigning` or the environment variable
// TOGETHERTUNES_ANDROID_SIGNING points. Without it the release build is left unsigned (and `tools/release.sh android`
// refuses to run). A relative storeFile is relative to the properties file.
val releaseSigningFile: File = file(
    providers.gradleProperty("togethertunes.androidSigning")
        .orElse(providers.environmentVariable("TOGETHERTUNES_ANDROID_SIGNING"))
        .orElse(providers.systemProperty("user.home").map { "$it/.togethertunes/android-signing.properties" })
        .get(),
)
val releaseSigning: Properties? = providers.fileContents(objects.fileProperty().fileValue(releaseSigningFile))
    .asText.orNull
    ?.let { text -> Properties().apply { load(text.reader()) } }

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

    signingConfigs {
        if (releaseSigning != null) {
            create("release") {
                fun prop(name: String): String = releaseSigning.getProperty(name)?.takeIf { it.isNotBlank() }
                    ?: throw GradleException("$releaseSigningFile has no $name")
                storeFile = releaseSigningFile.parentFile.resolve(prop("storeFile"))
                storePassword = prop("storePassword")
                keyAlias = prop("keyAlias")
                keyPassword = prop("keyPassword")
            }
        }
    }

    buildTypes {
        // The APK handed out on GitHub, the full build (`tools/release.sh android`). R8 and resource shrinking on; the
        // libraries' own consumer rules plus proguard-rules.pro (checked with the minified app signing in, browsing, playing).
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        // A release-like build to measure performance with (`tools/install-device.sh android --profile`):
        // not debuggable, R8 and resource shrinking on like the release, but signed with the debug key so it
        // replaces a debug build in place. For local use only. Debug builds of Compose are much slower (debuggable ART,
        // no R8), so frame rates are measured only on this one.
        create("profile") {
            initWith(getByName("release"))
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
        // The Google Play build (PLAN.md A12, "Store builds with no trace of the link features"; `tools/release.sh
        // android-store` makes the bundle): the release, built with `-Ptogethertunes.storeBuild=true`, so shared and
        // ui-compose compile their store source sets and nothing of the features that make the server fetch media from
        // another service is in the app (`tools/store-scan.py` checks). Building it without that property fails
        // (below). The release APK handed out keeps everything.
        create("store") {
            initWith(getByName("release"))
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

// THIRD-PARTY-NOTICES.txt (PLAN.md A12, "Third-party licences and notices") as an asset of every variant, shown by
// Settings → About → Third-party notices: the libraries the release ships (releaseRuntimeClasspath; debug and profile
// builds have the same libraries) with their licences, plus Kotlin's runtime.
// A test build (PLAN.md A12, "Test builds tell when a newer test build is uploaded"; for testing only), the APK the
// session uploads to siggi.io/togethertunes: `-Ptogethertunes.testBuild=true` compiles src/testBuild/ (the notice that
// a newer test build is uploaded, on shared's TestBuildUpdates, which the same property compiles in) and a generated
// TestBuildInfo with this build's number (`git rev-list --count HEAD`) and commit (`git rev-parse --short=7 HEAD`);
// `-Ptogethertunes.testBuildNumber=N -Ptogethertunes.testBuildCommit=abc1234` give them for a build outside a git
// checkout (a `git archive` copy). Every other build compiles src/plainBuild/'s empty stand-in. Never a store build.
val testBuild: Boolean = providers.gradleProperty("togethertunes.testBuild").orNull?.trim() == "true"

abstract class GenerateTestBuildInfo : DefaultTask() {
    @get:Input abstract val buildNumber: Property<Int>
    @get:Input abstract val commit: Property<String>
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val file = outputDirectory.get().file("io/siggi/togethertunes/android/testbuild/TestBuildInfo.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            "// Generated by :androidApp:generateTestBuildInfo (test builds only). Do not edit.\n" +
                "package io.siggi.togethertunes.android.testbuild\n\n" +
                "/** This test build: `git rev-list --count HEAD` and the short commit it was built from. */\n" +
                "internal object TestBuildInfo {\n" +
                "    const val BUILD: Int = ${buildNumber.get()}\n" +
                "    const val COMMIT: String = \"${commit.get()}\"\n" +
                "}\n",
        )
    }
}

fun gitOutput(vararg args: String): Provider<String> =
    providers.exec { commandLine("git", *args); workingDir = rootDir }.standardOutput.asText.map { it.trim() }

val generateTestBuildInfo = tasks.register<GenerateTestBuildInfo>("generateTestBuildInfo") {
    description = "Generates TestBuildInfo (this test build's number and commit)."
    buildNumber.set(
        providers.gradleProperty("togethertunes.testBuildNumber").orElse(gitOutput("rev-list", "--count", "HEAD"))
            .map { it.trim().toIntOrNull() ?: throw GradleException("Bad test build number: $it") },
    )
    commit.set(
        providers.gradleProperty("togethertunes.testBuildCommit").orElse(gitOutput("rev-parse", "--short=7", "HEAD"))
            .map { it.trim().also { c -> if (!Regex("[0-9a-f]{7,40}").matches(c)) throw GradleException("Bad test build commit: $c") } },
    )
    outputDirectory.set(layout.buildDirectory.dir("generated/testbuild/kotlin"))
}
if (testBuild && providers.gradleProperty("togethertunes.storeBuild").orNull?.trim() == "true") {
    throw GradleException("togethertunes.testBuild and togethertunes.storeBuild can't be combined.")
}

val androidNotices = thirdPartyNotices.register("generateThirdPartyNotices", "releaseRuntimeClasspath", artifactType = "android-classes-jar") {
    title.set("TogetherTunes for Android: third-party notices")
    sectionFiles.from(rootProject.layout.projectDirectory.file("notices/kotlin.txt"))
    sectionLicenses.set(listOf("Apache-2.0", "BSL-1.0"))
    // Guava's failureaccess and the empty listenablefuture have POMs without licences (Guava is Apache-2.0).
    overrides.put("com.google.guava:*", "Apache-2.0")
}
androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(androidNotices, io.siggi.togethertunes.buildlogic.notices.ThirdPartyNoticesTask::outputDirectory)
        // The test build's update notice (below), or its empty stand-in.
        if (testBuild) {
            variant.sources.kotlin?.addStaticSourceDirectory("src/testBuild/kotlin")
            variant.sources.kotlin?.addGeneratedSourceDirectory(generateTestBuildInfo, GenerateTestBuildInfo::outputDirectory)
            variant.hostTests.values.forEach { it.sources.kotlin?.addStaticSourceDirectory("src/testBuildTest/kotlin") }
        } else {
            variant.sources.kotlin?.addStaticSourceDirectory("src/plainBuild/kotlin")
        }
    }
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
    // Compose UI tests on the emulator (the narrow layout's predictive back), hosted by the debug manifest's
    // ComponentActivity.
    androidTestImplementation(libs.compose.ui.test)
    // Its Espresso (3.5) can't idle on current Android (InputManager.getInstance is gone): AndroidX Test's own, newer.
    androidTestImplementation(libs.androidx.test.espresso.core)
}

// The store build type's outputs only with the store source sets (PLAN.md A12): a `store` variant task without
// `-Ptogethertunes.storeBuild=true` would package the full features under the store's name.
if (providers.gradleProperty("togethertunes.storeBuild").orNull?.trim() != "true") {
    tasks.matching { it.name == "bundleStore" || it.name == "assembleStore" }.configureEach {
        doFirst { throw GradleException("The store build needs -Ptogethertunes.storeBuild=true (tools/release.sh android-store).") }
    }
}
