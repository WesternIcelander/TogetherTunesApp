// Sync spike (throwaway, removed at the end of A3): the room follower and sync loop shared by the
// Android and desktop spike players. Plain JVM (bytecode 11) so the Android app can use it as is.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget = JvmTarget.JVM_11 }
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.websockets)
    implementation(libs.kotlinx.serialization.json)

    // JUnit 4 (kotlin-test-junit): JUnit 6 needs Java 17, and this module targets 11.
    testImplementation(libs.kotlin.test.junit)
}
