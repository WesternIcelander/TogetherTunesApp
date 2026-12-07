package io.siggi.togethertunes.android.testbuild

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Every build but a test build (PLAN.md A12, "Test builds tell when a newer test build is uploaded"): nothing.
 * `-Ptogethertunes.testBuild=true` compiles src/testBuild/'s instead (androidApp/build.gradle.kts).
 */
@Suppress("UNUSED_PARAMETER")
internal class TestBuildNotice(activity: ComponentActivity) {
    fun onForeground() = Unit

    fun close() = Unit

    @Composable
    fun Banner(modifier: Modifier) = Unit
}
