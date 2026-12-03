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
        create("thirdPartyNotices") {
            id = "togethertunes.third-party-notices"
            implementationClass = "io.siggi.togethertunes.buildlogic.notices.ThirdPartyNoticesPlugin"
        }
        create("testServer") {
            id = "togethertunes.test-server"
            implementationClass = "io.siggi.togethertunes.buildlogic.testserver.TestServerPlugin"
        }
    }
}

tasks.test {
    useJUnitPlatform()
}
