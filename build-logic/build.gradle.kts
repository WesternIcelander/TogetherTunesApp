plugins {
    `kotlin-dsl`
}

dependencies {
    testImplementation(gradleTestKit())
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

gradlePlugin {
    plugins {
        create("uiStrings") {
            id = "togethertunes.ui-strings"
            implementationClass = "io.siggi.togethertunes.buildlogic.uistrings.UiStringsPlugin"
        }
    }
}

tasks.test {
    useJUnitPlatform()
}
