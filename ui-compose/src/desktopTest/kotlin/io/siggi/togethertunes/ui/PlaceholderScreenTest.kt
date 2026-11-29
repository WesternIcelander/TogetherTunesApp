package io.siggi.togethertunes.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import io.siggi.togethertunes.shared.Greeting
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class PlaceholderScreenTest {
    @Test
    fun showsTheGreetingFromShared() = runComposeUiTest {
        setContent { TogetherTunesTheme { PlaceholderScreen() } }
        onNodeWithTag("greeting").assertIsDisplayed().assertTextEquals(Greeting().greet())
    }
}
