import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// The Windows / Linux desktop app: Compose Desktop with Material 3 (screens from `ui-compose/`), libmpv later.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":ui-compose"))
    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.swing)
}

compose.desktop {
    application {
        mainClass = "io.siggi.togethertunes.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Dmg)
            packageName = "TogetherTunes"
            packageVersion = "1.0.0"
        }
    }
}
