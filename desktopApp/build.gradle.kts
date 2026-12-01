import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// The Windows / Linux desktop app: Compose Desktop with Material 3 (screens from `ui-compose/`), libmpv (JNA bindings in `mpv/`).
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
    implementation(libs.jna)
    // MPRIS (the Linux media controls) over the session bus; the native transport uses Java's own Unix sockets.
    implementation(libs.dbus.java.core)
    implementation(libs.dbus.java.transport.native.unixsocket)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

// For tools/linux-mpris-check.sh: the compiled tests and their classpath, run in a Linux container with its own bus.
val linuxMprisCheckClasspath by tasks.registering {
    dependsOn("testClasses")
    val cp = sourceSets.test.get().runtimeClasspath
    val out = layout.buildDirectory.file("linux-mpris-check/classpath.txt")
    inputs.files(cp)
    outputs.file(out)
    doLast { out.get().asFile.writeText(cp.files.joinToString(":") { it.absolutePath }) }
}

// The Windows media-controls helper (`native/windows-smtc/`, built on Windows by its `build.ps1` into `out/`; never
// committed) goes into the packaged app's resources (`windows-x64/`), where `SmtcLibrary` finds it through
// `compose.application.resources.dir`. Where it isn't built (any other machine), the app has no Windows controls.
val collectNativeHelpers by tasks.registering(Sync::class) {
    from(layout.projectDirectory.file("native/windows-smtc/out/tt_smtc.dll")) { into("windows-x64") }
    into(layout.buildDirectory.dir("app-resources"))
}
tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(collectNativeHelpers) }

compose.desktop {
    application {
        mainClass = "io.siggi.togethertunes.desktop.MainKt"

        nativeDistributions {
            appResourcesRootDir.set(layout.buildDirectory.dir("app-resources"))
            targetFormats(TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Dmg)
            packageName = "TogetherTunes"
            packageVersion = "1.0.0"
        }
    }
}
