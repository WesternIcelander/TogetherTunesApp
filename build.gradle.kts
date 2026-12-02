plugins {
    base
    // checkUiStrings (part of `check`): no online service names in the app's UI strings.
    id("togethertunes.ui-strings")

    // Declared once here so every module uses the same plugin versions.
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
    alias(libs.plugins.sqldelight) apply false
    alias(libs.plugins.skie) apply false
}

// The build logic's own tests (including the planted-name tests of checkUiStrings) run with `check`.
tasks.named("check") {
    dependsOn(gradle.includedBuild("build-logic").task(":check"))
}

// The app's version, in one place (gradle.properties `app.version` / `app.build`; PLAN.md A11), checked here once and
// read by the modules as `rootProject.extra["appVersion"]` / `["appBuild"]`: Android's versionName / versionCode, the
// desktop packages, shared's AppVersion (the About screen) and the Apple apps' Info.plist (version.env).
run {
    val version = providers.gradleProperty("app.version").orNull?.trim().orEmpty()
    val build = providers.gradleProperty("app.build").orNull?.trim().orEmpty()
    val parts = version.split(".").map { it.toIntOrNull() }
    require(parts.size == 3 && parts.all { it != null } && parts[0]!! in 1..255 && parts[1]!! in 0..255 && parts[2]!! in 0..65535) {
        "app.version must be MAJOR.MINOR.PATCH (MAJOR 1 to 255, MINOR 0 to 255, PATCH 0 to 65535), not \"$version\""
    }
    val code = build.toIntOrNull()
    require(code != null && code in 1..2_100_000_000) { "app.build must be a whole number from 1, not \"$build\"" }
    extra["appVersion"] = version
    extra["appBuild"] = code
}
