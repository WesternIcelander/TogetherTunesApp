package io.siggi.togethertunes.ui.frame

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.HistoryButtons
import io.siggi.togethertunes.shared.viewmodel.HistoryMenuEntry
import io.siggi.togethertunes.shared.viewmodel.LIBRARY_LINKS
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.SidebarEntry
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.shared.viewmodel.screenTitle
import io.siggi.togethertunes.ui.TogetherTunesTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

/** The wide header's Back and Forward: the buttons, their menus, Alt+← / Alt+→ and the mouse's back and forward buttons. */
@OptIn(ExperimentalTestApi::class)
class HistoryButtonsUiTest {
    /** The frame's actions on a real [Navigator], as the app's view model drives it. */
    private class NavActions(val nav: Navigator) : FrameActions by WideFrameTest.Recorder() {
        override fun navigate(route: Route) = nav.navigate(route)
        override fun historyBack(): Boolean = nav.back()
        override fun historyForward(): Boolean = nav.forward()
        override fun historyGo(steps: Int) {
            nav.go(steps)
        }
        override fun historyMenu(forward: Boolean): List<HistoryMenuEntry> {
            val s = nav.state.value
            return (if (forward) s.forward else s.backList).mapIndexed { i, r -> HistoryMenuEntry(screenTitle(r), if (forward) i + 1 else -(i + 1)) }
        }
        override fun title(route: Route): String = screenTitle(route)
    }

    private fun state(nav: Navigator) = FrameState(
        user = FrameUser("u1", "Alice", "alice"),
        accountMenu = accountMenu(null),
        sidebar = SidebarState(library = LIBRARY_LINKS.map { SidebarEntry(it.route, it.label, null, false) }),
        panel = null,
        player = PlayerBarState("Nothing", Route.Rooms, ""),
        history = nav.state.value.let { HistoryButtons(it.canGoBack, it.canGoForward) },
    )

    private val progress = PlayerProgress(0.0, 0.0, "0:00", "0:00")

    private fun DesktopComposeUiTest.content(nav: Navigator, actions: FrameActions, narrow: () -> Boolean = { false }) {
        setContent {
            TogetherTunesTheme {
                val n by nav.state.collectAsState()
                Frame(state(nav).copy(history = HistoryButtons(n.canGoBack, n.canGoForward)), { progress }, n, actions, video = {},
                    onNarrow = { nav.setNarrow(it) })
            }
        }
    }

    @Test
    fun theButtonsGoBackAndForwardAndAreDisabledWithNowhereToGo() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val nav = Navigator(Route.Songs)
        content(nav, NavActions(nav))
        onNodeWithTag("frame.back").assertIsNotEnabled()
        onNodeWithTag("frame.forward").assertIsNotEnabled()
        onNodeWithTag("frame.back").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Back")))
        onNodeWithTag("frame.forward").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Forward")))
        // the buttons sit before the search field, at the header's left
        val back = onNodeWithTag("frame.back").fetchSemanticsNode().boundsInRoot
        val search = onNodeWithTag("frame.search").fetchSemanticsNode().boundsInRoot
        assertEquals(true, back.right < search.left, "Back before the search field: $back, $search")
        nav.navigate(Route.Movies)
        nav.navigate(Route.Liked)
        waitForIdle()
        onNodeWithTag("frame.back").assertIsEnabled()
        onNodeWithTag("frame.forward").assertIsNotEnabled()
        screenshot("wide-history-buttons.png")
        onNodeWithTag("frame.back").performClick()
        waitForIdle()
        assertEquals(Route.Movies, nav.state.value.route)
        onNodeWithTag("frame.forward").assertIsEnabled()
        onNodeWithTag("frame.forward").performClick()
        waitForIdle()
        assertEquals(Route.Liked, nav.state.value.route)
        onNodeWithTag("frame.forward").assertIsNotEnabled()
        // a disabled button does nothing
        onNodeWithTag("frame.forward").performClick()
        assertEquals(Route.Liked, nav.state.value.route)
    }

    @Test
    fun rightClickOpensTheMenuOfScreens() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val nav = Navigator(Route.Songs)
        nav.navigate(Route.Movies)
        nav.navigate(Route.Shows)
        nav.navigate(Route.Liked)
        content(nav, NavActions(nav))
        onNodeWithTag("frame.back").performMouseInput { rightClick() }
        waitForIdle()
        onNodeWithTag("frame.history.-1").assertIsEnabled()
        screenshot("wide-history-menu.png")
        onNodeWithTag("frame.history.-3").performClick()
        waitForIdle()
        assertEquals(Route.Songs, nav.state.value.route)
        assertEquals(listOf(Route.Movies, Route.Shows, Route.Liked), nav.state.value.forward)
        onNodeWithTag("frame.forward").performMouseInput { rightClick() }
        waitForIdle()
        onNodeWithTag("frame.history.2").performClick()
        waitForIdle()
        assertEquals(Route.Shows, nav.state.value.route)
        // a disabled button's right-click opens nothing
        nav.go(1)
        waitForIdle()
        onNodeWithTag("frame.forward").performMouseInput { rightClick() }
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("frame.history.1").fetchSemanticsNodes().size)
    }

    @Test
    fun altArrowsAndTheMouseButtonsGoBackAndForward() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val nav = Navigator(Route.Songs)
        nav.navigate(Route.Movies)
        nav.navigate(Route.Liked)
        content(nav, NavActions(nav))
        waitForIdle()
        onRoot().performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionLeft) } }
        waitForIdle()
        assertEquals(Route.Movies, nav.state.value.route)
        onRoot().performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionLeft) } }
        waitForIdle()
        assertEquals(Route.Songs, nav.state.value.route)
        onRoot().performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionRight) } }
        waitForIdle()
        assertEquals(Route.Movies, nav.state.value.route)
        // also while the search field is being typed in (it has no use for Alt+arrows)
        onNodeWithTag("frame.search").performTextInput("x")
        onNodeWithTag("frame.search").performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionRight) } }
        waitForIdle()
        assertEquals(Route.Liked, nav.state.value.route)
        // the mouse's back (4) and forward (5) buttons, anywhere in the frame
        onNodeWithTag("frame.middle").performMouseInput { press(MouseButton(3)); release(MouseButton(3)) }
        waitForIdle()
        assertEquals(Route.Movies, nav.state.value.route)
        onNodeWithTag("frame.header").performMouseInput { press(MouseButton(4)); release(MouseButton(4)) }
        waitForIdle()
        assertEquals(Route.Liked, nav.state.value.route)
    }

    @Test
    fun theNarrowLayoutLeavesTheKeysAlone() = runDesktopComposeUiTest(width = 400, height = 800) {
        val nav = Navigator(Route.Songs)
        nav.navigate(Route.Movies)
        content(nav, NavActions(nav))
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("frame.back").fetchSemanticsNodes().size, "no header buttons on the narrow layout")
        onRoot().performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionLeft) } }
        waitForIdle()
        assertEquals(Route.Movies, nav.state.value.route)
    }

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}
