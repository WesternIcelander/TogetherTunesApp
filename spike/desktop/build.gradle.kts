// Sync spike, desktop player (throwaway, removed at the end of A3): libmpv through the A0 bindings in :desktopApp.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    application
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":spike:core"))
    implementation(project(":desktopApp"))
    implementation(project(":ui-compose"))
    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.jna)
}

application {
    mainClass = "io.siggi.togethertunes.spike.desktop.SpikeDesktopKt"
}
